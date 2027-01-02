package io.github.pinpols.batch.orchestrator.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.pinpols.batch.orchestrator.domain.query.JobMonitoringRecheckQuery;

/** M04: 覆盖 {@code JobMonitoringMapper.selectCandidateForRecheck} 全部合法与非法参数组合的 SQL 渲染边界。 */
@DisplayName("作业监控复核 SQL 边界渲染测试 (M04)")
class JobMonitoringMapperXmlTest {

    private static final String MAPPER_RESOURCE = "mapper/JobMonitoringMapper.xml";
    private static final String STATEMENT_ID = JobMonitoringMapper.class.getName() + ".selectCandidateForRecheck";

    private static Configuration configuration;

    @BeforeAll
    static void parseMapper() throws Exception {
        configuration = new Configuration();
        try (InputStream input = Thread.currentThread().getContextClassLoader().getResourceAsStream(MAPPER_RESOURCE)) {
            assertThat(input).as(MAPPER_RESOURCE).isNotNull();
            new XMLMapperBuilder(input, configuration, MAPPER_RESOURCE, configuration.getSqlFragments()).parse();
        }
    }

    @Test
    @DisplayName("实例维度 NOT_STARTED 保留两种未启动来源（UNION ALL）并带租户与实例过滤")
    void shouldRenderBothNotStartedSources_whenInstanceNotStarted() {
        String sql = render(new JobMonitoringRecheckQuery("tenant-a", 42L, 101L, "NOT_STARTED", 3600));
        String normalized = normalize(sql);

        assertThat(normalized).startsWith("select candidate.* from (");
        assertThat(normalized).contains("union all");
        assertThat(normalized).contains("ji.tenant_id = ?");
        assertThat(normalized).contains("ji.id = ?");
        assertThat(normalized).contains("tr.id = ?");
        assertThat(normalized).endsWith("limit 1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"RUNNING_TOO_LONG", "NOT_COMPLETED_BY_DEADLINE", "FAILED_PARTITION"})
    @DisplayName("实例维度其余三类合法告警均生成完整 SELECT 并按租户与实例收敛")
    void shouldRenderValidInstanceRecheckSql_forOtherThreeViolations(String violationType) {
        String sql = render(new JobMonitoringRecheckQuery("tenant-a", 42L, null, violationType, 3600));
        String normalized = normalize(sql);

        assertThat(normalized).startsWith("select ");
        assertThat(normalized).contains("from batch.job_instance ji");
        assertThat(normalized).contains("and ji.tenant_id = ?");
        assertThat(normalized).contains("and ji.id = ?");
        assertThat(normalized).doesNotContain("where 1 = 0");
        assertThat(normalized).endsWith("limit 1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NOT_STARTED", "NOT_COMPLETED_BY_DEADLINE"})
    @DisplayName("Workflow 子作业触发请求维度合法告警生成带行锁的完整 SELECT")
    void shouldRenderValidWorkflowChildRequestSql_forSupportedViolations(String violationType) {
        String sql = render(new JobMonitoringRecheckQuery("tenant-a", null, 101L, violationType, 3600));
        String normalized = normalize(sql);

        assertThat(normalized).startsWith("select ");
        assertThat(normalized).contains("from batch.trigger_request tr");
        assertThat(normalized).contains("and tr.tenant_id = ?");
        assertThat(normalized).contains("and tr.id = ?");
        assertThat(normalized).contains("for update of tr skip locked");
        assertThat(normalized).doesNotContain("where 1 = 0");
        assertThat(normalized).endsWith("limit 1");
    }

    @Test
    @DisplayName("非法参数组合绝不生成 AND 开头的断句 SQL，也绝不退化为查表全量告警")
    void shouldRenderSafeZeroRowSelect_forAllInvalidCombinations() {
        List<JobMonitoringRecheckQuery> invalidQueries = List.of(
                // 缺少所有目标 ID
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .violationType("NOT_STARTED")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .violationType("RUNNING_TOO_LONG")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .violationType("NOT_COMPLETED_BY_DEADLINE")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .violationType("FAILED_PARTITION")
                        .lookbackSeconds(3600)
                        .build(),
                // 仅 triggerRequestId 不支持 RUNNING_TOO_LONG / FAILED_PARTITION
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
                // 未知或空 violationType
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .jobInstanceId(42L)
                        .violationType("UNKNOWN_VIOLATION")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .jobInstanceId(42L)
                        .triggerRequestId(101L)
                        .violationType("")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .jobInstanceId(42L)
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .triggerRequestId(101L)
                        .violationType("UNKNOWN_VIOLATION")
                        .lookbackSeconds(3600)
                        .build(),
                JobMonitoringRecheckQuery.builder()
                        .tenantId("tenant-a")
                        .lookbackSeconds(3600)
                        .build());

        for (JobMonitoringRecheckQuery query : invalidQueries) {
            String normalized = normalize(render(query));
            assertThat(normalized)
                    .as("invalid query %s must not start with AND", query)
                    .startsWith("select ")
                    .doesNotStartWith("and ");
            assertThat(normalized)
                    .as("invalid query %s must not query alert tables", query)
                    .contains("where 1 = 0")
                    .doesNotContain("from batch.")
                    .endsWith("limit 1");
        }
    }

    private static String render(JobMonitoringRecheckQuery query) {
        return configuration.getMappedStatement(STATEMENT_ID).getBoundSql(query).getSql();
    }

    private static String normalize(String sql) {
        return sql.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
