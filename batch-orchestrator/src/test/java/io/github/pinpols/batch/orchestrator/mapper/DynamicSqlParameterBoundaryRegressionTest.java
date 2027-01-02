package io.github.pinpols.batch.orchestrator.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.pinpols.batch.orchestrator.domain.query.JobMonitoringRecheckQuery;

/**
 * MAP-06: Orchestrator MyBatis 动态 SQL 参数边界回归测试。
 *
 * <p>使用真实 MyBatis {@link XMLMapperBuilder} 加载 {@code CommonFragments} 与高风险 Mapper XML，
 * 持续守护 M02（扫描上限有界）、M04（监控复核分支防断句与防退化）与 M05（已移除高风险语句防回流）。
 */
@DisplayName("MAP-06 Orchestrator MyBatis 动态 SQL 参数边界回归守卫")
class DynamicSqlParameterBoundaryRegressionTest {

    private static final String COMMON_FRAGMENTS = "io.github.pinpols.batch.common.mapper.CommonFragments";
    private static final Pattern DANGLING_IN_PATTERN =
            Pattern.compile("(?is)\\bin\\s*(order\\s+by|limit|group\\s+by|\\))");

    private static Configuration configuration;

    @BeforeAll
    static void loadMappers() throws Exception {
        configuration = new Configuration();
        List<String> resources = List.of(
                "mapper/CommonFragments.xml",
                "mapper/JobPartitionMapper.xml",
                "mapper/OutboxEventMapper.xml",
                "mapper/RetryScheduleMapper.xml",
                "mapper/JobMonitoringMapper.xml",
                "mapper/WorkflowRunMapper.xml");
        for (String resource : resources) {
            try (InputStream input =
                    Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
                assertThat(input).as("classpath resource %s", resource).isNotNull();
                new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
    }

    @Test
    @DisplayName("CommonFragments 共享 SQL 片段均成功加载")
    void shouldLoadAllCommonSqlFragments() {
        assertThat(configuration.getSqlFragments())
                .containsKeys(
                        COMMON_FRAGMENTS + ".offsetPageClause",
                        COMMON_FRAGMENTS + ".tenantPredicate",
                        COMMON_FRAGMENTS + ".activePredicate",
                        COMMON_FRAGMENTS + ".orderByUpdatedDesc",
                        COMMON_FRAGMENTS + ".orderByCreatedDesc");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {-1, 0, 1, 17})
    @DisplayName("M02: 后台扫描语句在非正/空/正数 batchSize 下始终生成有界 LIMIT")
    void shouldAlwaysRenderBoundedLimit_forM02ScanStatements(Integer batchSize) {
        Map<String, Object> leaseParams = new HashMap<>();
        leaseParams.put("readyStatus", "READY");
        leaseParams.put("runningStatus", "RUNNING");
        leaseParams.put("batchSize", batchSize);
        String leaseSql = renderSql(JobPartitionMapper.class.getName() + ".selectExpiredLeasesGlobal", leaseParams);
        assertValidSelectWithBoundedLimit(leaseSql, batchSize, 500);

        Map<String, Object> outboxParams = new HashMap<>();
        outboxParams.put("pendingStatus1", "NEW");
        outboxParams.put("pendingStatus2", "FAILED");
        outboxParams.put("batchSize", batchSize);
        String outboxSql = renderSql(OutboxEventMapper.class.getName() + ".selectPending", outboxParams);
        assertValidSelectWithBoundedLimit(outboxSql, batchSize, 100);

        Map<String, Object> retryParams = new HashMap<>();
        retryParams.put("tenantId", "tenant-a");
        retryParams.put("retryStatus", "WAITING");
        retryParams.put("dueBefore", Instant.now());
        retryParams.put("batchSize", batchSize);
        String retryDueSql = renderSql(RetryScheduleMapper.class.getName() + ".selectByQuery", retryParams);
        assertValidSelectWithBoundedLimit(retryDueSql, batchSize, 100);

        String retryNotPausedSql = renderSql(RetryScheduleMapper.class.getName() + ".selectDueNotPaused", retryParams);
        assertValidSelectWithBoundedLimit(retryNotPausedSql, batchSize, 100);
    }

    @Test
    @DisplayName("M04: JobMonitoringMapper.selectCandidateForRecheck 合法组合完整，非法组合安全零行")
    void shouldGuardJobMonitoringRecheckSql_forM04ValidAndInvalidCombinations() {
        String stmtId = JobMonitoringMapper.class.getName() + ".selectCandidateForRecheck";

        List<JobMonitoringRecheckQuery> validQueries = List.of(
                new JobMonitoringRecheckQuery("tenant-a", 42L, null, "NOT_STARTED", 3600),
                new JobMonitoringRecheckQuery("tenant-a", 42L, 101L, "NOT_STARTED", 3600),
                new JobMonitoringRecheckQuery("tenant-a", 42L, null, "RUNNING_TOO_LONG", 3600),
                new JobMonitoringRecheckQuery("tenant-a", 42L, null, "NOT_COMPLETED_BY_DEADLINE", 3600),
                new JobMonitoringRecheckQuery("tenant-a", 42L, null, "FAILED_PARTITION", 3600),
                new JobMonitoringRecheckQuery("tenant-a", null, 101L, "NOT_STARTED", 3600),
                new JobMonitoringRecheckQuery("tenant-a", null, 101L, "NOT_COMPLETED_BY_DEADLINE", 3600));
        for (JobMonitoringRecheckQuery query : validQueries) {
            String normalized = normalize(renderSql(stmtId, query));
            assertWellFormedSelect(normalized, "M04 valid " + query);
            assertThat(normalized).doesNotContain("where 1 = 0").endsWith("limit 1");
        }

        List<JobMonitoringRecheckQuery> invalidQueries = List.of(
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .violationType("NOT_STARTED")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .triggerRequestId(101L)
                        .violationType("RUNNING_TOO_LONG")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .triggerRequestId(101L)
                        .violationType("FAILED_PARTITION")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .jobInstanceId(42L)
                        .violationType("UNKNOWN")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .jobInstanceId(42L)
                        .lookbackSeconds(3600)
                        .build());
        for (JobMonitoringRecheckQuery query : invalidQueries) {
            String normalized = normalize(renderSql(stmtId, query));
            assertWellFormedSelect(normalized, "M04 invalid " + query);
            assertThat(normalized)
                    .contains("where 1 = 0")
                    .doesNotContain("from batch.")
                    .endsWith("limit 1");
        }
    }

    @Test
    @DisplayName("M05: F136 必选活跃状态空集合安全短路，且分片锁/快照更新语句在限定参数下渲染合法 SQL")
    void shouldGuardM05StatementsAndF136ActiveStatusBoundary() {
        String f136Stmt = WorkflowRunMapper.class.getName() + ".selectActiveByTenantWorkflowBizDate";
        assertThat(configuration.hasStatement(f136Stmt)).isTrue();

        Map<String, Object> emptyParams = new HashMap<>();
        emptyParams.put("tenantId", "tenant-a");
        emptyParams.put("workflowDefinitionId", 10L);
        emptyParams.put("bizDate", LocalDate.parse("2027-01-02"));
        emptyParams.put("dryRun", Boolean.FALSE);
        emptyParams.put("activeStatuses", List.of());
        String emptySql = normalize(renderSql(f136Stmt, emptyParams));
        assertWellFormedSelect(emptySql, "F136 empty activeStatuses");
        assertThat(emptySql).contains("and false").endsWith("order by id limit 1");

        Map<String, Object> nullParams = new HashMap<>(emptyParams);
        nullParams.put("activeStatuses", null);
        String nullSql = normalize(renderSql(f136Stmt, nullParams));
        assertWellFormedSelect(nullSql, "F136 null activeStatuses");
        assertThat(nullSql).contains("and false").endsWith("order by id limit 1");

        Map<String, Object> validParams = new HashMap<>(emptyParams);
        validParams.put("activeStatuses", List.of("CREATED", "RUNNING"));
        String validSql = normalize(renderSql(f136Stmt, validParams));
        assertWellFormedSelect(validSql, "F136 valid activeStatuses");
        assertThat(validSql).contains("and run_status in ( ? , ? )").endsWith("order by id limit 1");

        String lockStmt = JobPartitionMapper.class.getName() + ".selectByQueryForUpdate";
        if (configuration.hasStatement(lockStmt)) {
            Map<String, Object> lockParams = new HashMap<>();
            lockParams.put("tenantId", "tenant-a");
            lockParams.put("jobInstanceId", 42L);
            lockParams.put("partitionStatus", "RUNNING");
            String lockSql = normalize(renderSql(lockStmt, lockParams));
            assertWellFormedSelect(lockSql, "M05 selectByQueryForUpdate");
            assertThat(lockSql)
                    .contains("where tenant_id = ?")
                    .contains("and job_instance_id = ?")
                    .endsWith("for update");
        }
    }

    private static String renderSql(String statementId, Object parameterObject) {
        BoundSql boundSql = configuration.getMappedStatement(statementId).getBoundSql(parameterObject);
        return boundSql.getSql();
    }

    private static void assertValidSelectWithBoundedLimit(String sql, Integer batchSize, int fallbackLimit) {
        String normalized = normalize(sql);
        assertWellFormedSelect(normalized, "batchSize=" + batchSize);
        if (batchSize != null && batchSize > 0) {
            assertThat(normalized).endsWith("limit ?");
        } else {
            assertThat(normalized).endsWith("limit " + fallbackLimit);
        }
    }

    private static void assertWellFormedSelect(String normalizedSql, String label) {
        assertThat(normalizedSql)
                .as(label)
                .startsWith("select ")
                .doesNotStartWith("and ")
                .doesNotStartWith("or ");
        assertThat(DANGLING_IN_PATTERN.matcher(normalizedSql).find())
                .as("dangling IN clause in %s: %s", label, normalizedSql)
                .isFalse();
    }

    private static String normalize(String sql) {
        return sql.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
