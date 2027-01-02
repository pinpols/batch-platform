package io.github.pinpols.batch.orchestrator.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.pinpols.batch.common.enums.OutboxPublishStatus;
import io.github.pinpols.batch.common.enums.PartitionStatus;
import io.github.pinpols.batch.common.enums.RetryScheduleStatus;
import io.github.pinpols.batch.orchestrator.config.OutboxProperties;
import io.github.pinpols.batch.orchestrator.config.PartitionLeaseProperties;
import io.github.pinpols.batch.orchestrator.config.RetryGovernanceProperties;
import io.github.pinpols.batch.orchestrator.domain.query.OutboxEventQuery;
import io.github.pinpols.batch.orchestrator.domain.query.RetryScheduleQuery;
import io.github.pinpols.batch.orchestrator.domain.query.WorkflowRunActiveByTenantWorkflowBizDateQuery;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

/**
 * MAP-02 与 M05 边界守护：
 *
 * <ul>
 *   <li>三类后台扫描批次属性（reclaim-batch-size / outbox.batch-size / retry.batch-size）默认值为正，非正值在配置校验阶段被拒绝；
 *   <li>Mapper XML 无论收到 null、0、负数还是正数，始终生成有界 LIMIT，绝不因非正配置省略 LIMIT；
 *   <li>K36（F136）保留接口并用完整 choose/otherwise 谓词守护空/null 状态集；D0915/D0927 本批保留原样。
 * </ul>
 */
@DisplayName("编排器后台扫描上限与未用语句移除边界测试")
class OrchestratorScanLimitBoundaryTest {

    private static final Pattern POSITIVE_LIMIT_PARAM_PATTERN = Pattern.compile("(?is)\\blimit\\s+\\?");
    private static final Pattern FALLBACK_LIMIT_500_PATTERN = Pattern.compile("(?is)\\blimit\\s+500\\b");
    private static final Pattern FALLBACK_LIMIT_100_PATTERN = Pattern.compile("(?is)\\blimit\\s+100\\b");

    @Test
    @DisplayName("三类扫描配置默认值通过 Bean Validation，0 与负数被拒绝")
    void shouldValidateBatchSizePropertiesForDefaultPositiveZeroAndNegative() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();

            PartitionLeaseProperties leaseProps = new PartitionLeaseProperties();
            assertThat(leaseProps.getReclaimBatchSize()).isEqualTo(500);
            assertThat(validator.validate(leaseProps)).isEmpty();
            leaseProps.setReclaimBatchSize(1);
            assertThat(validator.validate(leaseProps)).isEmpty();
            leaseProps.setReclaimBatchSize(17);
            assertThat(validator.validate(leaseProps)).isEmpty();
            leaseProps.setReclaimBatchSize(0);
            assertViolationOnProperty(validator.validate(leaseProps), "reclaimBatchSize");
            leaseProps.setReclaimBatchSize(-1);
            assertViolationOnProperty(validator.validate(leaseProps), "reclaimBatchSize");

            OutboxProperties outboxProps = new OutboxProperties();
            assertThat(outboxProps.getBatchSize()).isEqualTo(100);
            assertThat(validator.validate(outboxProps)).isEmpty();
            outboxProps.setBatchSize(1);
            assertThat(validator.validate(outboxProps)).isEmpty();
            outboxProps.setBatchSize(17);
            assertThat(validator.validate(outboxProps)).isEmpty();
            outboxProps.setBatchSize(0);
            assertViolationOnProperty(validator.validate(outboxProps), "batchSize");
            outboxProps.setBatchSize(-1);
            assertViolationOnProperty(validator.validate(outboxProps), "batchSize");

            RetryGovernanceProperties retryProps = new RetryGovernanceProperties();
            assertThat(retryProps.getBatchSize()).isEqualTo(100);
            assertThat(validator.validate(retryProps)).isEmpty();
            retryProps.setBatchSize(1);
            assertThat(validator.validate(retryProps)).isEmpty();
            retryProps.setBatchSize(17);
            assertThat(validator.validate(retryProps)).isEmpty();
            retryProps.setBatchSize(0);
            assertViolationOnProperty(validator.validate(retryProps), "batchSize");
            retryProps.setBatchSize(-1);
            assertViolationOnProperty(validator.validate(retryProps), "batchSize");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 17, 500})
    @DisplayName("JobPartitionMapper.selectExpiredLeasesGlobal 正数批次生成参数化 LIMIT 并保留状态与排序条件")
    void selectExpiredLeasesGlobal_shouldEmitParameterizedLimitForPositiveBatchSize(int batchSize) throws Exception {
        Configuration config = loadMapper("mapper/JobPartitionMapper.xml");
        Map<String, Object> params = new HashMap<>();
        params.put("readyStatus", PartitionStatus.READY.code());
        params.put("runningStatus", PartitionStatus.RUNNING.code());
        params.put("batchSize", batchSize);

        BoundSql boundSql = config.getMappedStatement(JobPartitionMapper.class.getName() + ".selectExpiredLeasesGlobal")
                .getBoundSql(params);
        String sql = boundSql.getSql();
        assertThat(sql).containsPattern(POSITIVE_LIMIT_PARAM_PATTERN);
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("order by id asc");
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("lease_expire_at < current_timestamp");
        assertThat(boundSql.getParameterMappings())
                .extracting(m -> m.getProperty())
                .contains("batchSize");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -1, -100})
    @DisplayName("JobPartitionMapper.selectExpiredLeasesGlobal 非正或空批次仍强制兜底 LIMIT 500")
    void selectExpiredLeasesGlobal_shouldFallbackToBoundedLimitWhenNonPositiveOrNull(Integer batchSize)
            throws Exception {
        Configuration config = loadMapper("mapper/JobPartitionMapper.xml");
        Map<String, Object> params = new HashMap<>();
        params.put("readyStatus", PartitionStatus.READY.code());
        params.put("runningStatus", PartitionStatus.RUNNING.code());
        params.put("batchSize", batchSize);

        String sql = config.getMappedStatement(JobPartitionMapper.class.getName() + ".selectExpiredLeasesGlobal")
                .getBoundSql(params)
                .getSql();
        assertThat(sql).containsPattern(FALLBACK_LIMIT_500_PATTERN);
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("order by id asc");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 17, 100})
    @DisplayName("OutboxEventMapper.selectPending 正数批次生成参数化 LIMIT 并保留分片、租户与排序条件")
    void outboxSelectPending_shouldEmitParameterizedLimitForPositiveBatchSize(int batchSize) throws Exception {
        Configuration config = loadMapper("mapper/OutboxEventMapper.xml");
        OutboxEventQuery query = OutboxEventQuery.builder()
                .tenantId("t1")
                .pendingStatus1(OutboxPublishStatus.NEW.code())
                .pendingStatus2(OutboxPublishStatus.FAILED.code())
                .batchSize(batchSize)
                .shardTotal(4)
                .shardIndex(1)
                .build();

        BoundSql boundSql = config.getMappedStatement(OutboxEventMapper.class.getName() + ".selectPending")
                .getBoundSql(query);
        String sql = boundSql.getSql();
        assertThat(sql).containsPattern(POSITIVE_LIMIT_PARAM_PATTERN);
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("tenant_id = ?");
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("hashtext(tenant_id)");
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("order by priority desc, id asc");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -1, -50})
    @DisplayName("OutboxEventMapper.selectPending 非正或空批次仍强制兜底 LIMIT 100")
    void outboxSelectPending_shouldFallbackToBoundedLimitWhenNonPositiveOrNull(Integer batchSize) throws Exception {
        Configuration config = loadMapper("mapper/OutboxEventMapper.xml");
        OutboxEventQuery query = OutboxEventQuery.builder()
                .pendingStatus1(OutboxPublishStatus.NEW.code())
                .pendingStatus2(OutboxPublishStatus.FAILED.code())
                .batchSize(batchSize)
                .shardTotal(1)
                .shardIndex(0)
                .build();

        String sql = config.getMappedStatement(OutboxEventMapper.class.getName() + ".selectPending")
                .getBoundSql(query)
                .getSql();
        assertThat(sql).containsPattern(FALLBACK_LIMIT_100_PATTERN);
        assertThat(sql.toLowerCase(Locale.ROOT)).contains("order by priority desc, id asc");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 17, 100})
    @DisplayName("RetryScheduleMapper.selectDueNotPaused 与 selectByQuery 正数批次生成参数化 LIMIT")
    void retryScheduleMappers_shouldEmitParameterizedLimitForPositiveBatchSize(int batchSize) throws Exception {
        Configuration config = loadMapper("mapper/RetryScheduleMapper.xml");
        RetryScheduleQuery query =
                new RetryScheduleQuery("t1", RetryScheduleStatus.WAITING.code(), Instant.now(), batchSize);

        String dueSql = config.getMappedStatement(RetryScheduleMapper.class.getName() + ".selectDueNotPaused")
                .getBoundSql(query)
                .getSql();
        assertThat(dueSql).containsPattern(POSITIVE_LIMIT_PARAM_PATTERN);
        assertThat(dueSql.toLowerCase(Locale.ROOT)).contains("order by retry.next_retry_at asc, retry.id asc");

        String querySql = config.getMappedStatement(RetryScheduleMapper.class.getName() + ".selectByQuery")
                .getBoundSql(query)
                .getSql();
        assertThat(querySql).containsPattern(POSITIVE_LIMIT_PARAM_PATTERN);
        assertThat(querySql.toLowerCase(Locale.ROOT)).contains("order by next_retry_at asc, id asc");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, -1, -20})
    @DisplayName("RetryScheduleMapper.selectDueNotPaused 与 selectByQuery 非正或空批次仍强制兜底 LIMIT 100")
    void retryScheduleMappers_shouldFallbackToBoundedLimitWhenNonPositiveOrNull(Integer batchSize) throws Exception {
        Configuration config = loadMapper("mapper/RetryScheduleMapper.xml");
        RetryScheduleQuery query =
                new RetryScheduleQuery(null, RetryScheduleStatus.WAITING.code(), Instant.now(), batchSize);

        String dueSql = config.getMappedStatement(RetryScheduleMapper.class.getName() + ".selectDueNotPaused")
                .getBoundSql(query)
                .getSql();
        assertThat(dueSql).containsPattern(FALLBACK_LIMIT_100_PATTERN);

        String querySql = config.getMappedStatement(RetryScheduleMapper.class.getName() + ".selectByQuery")
                .getBoundSql(query)
                .getSql();
        assertThat(querySql).containsPattern(FALLBACK_LIMIT_100_PATTERN);
    }

    @Test
    @DisplayName("M05 D0915/D0927 本批保留；K36(F136) 保留接口并用 choose/otherwise 守护空状态集")
    void shouldKeepM05StatementsAndGuardF136WithCompletePredicate() throws Exception {
        Configuration partitionConfig = loadMapper("mapper/JobPartitionMapper.xml");
        assertThat(partitionConfig.hasStatement(JobPartitionMapper.class.getName() + ".selectByQueryForUpdate"))
                .isTrue();
        assertThat(partitionConfig.hasStatement(JobPartitionMapper.class.getName() + ".updateInputSnapshot"))
                .isTrue();

        Configuration workflowConfig = loadMapper("mapper/WorkflowRunMapper.xml");
        String stmtId = WorkflowRunMapper.class.getName() + ".selectActiveByTenantWorkflowBizDate";
        assertThat(workflowConfig.hasStatement(stmtId)).isTrue();

        WorkflowRunActiveByTenantWorkflowBizDateQuery emptyQuery =
                WorkflowRunActiveByTenantWorkflowBizDateQuery.builder()
                        .tenantId("t1")
                        .workflowDefinitionId(1L)
                        .bizDate(LocalDate.of(2026, 11, 15))
                        .dryRun(false)
                        .activeStatuses(List.of())
                        .build();
        String emptySql = workflowConfig
                .getMappedStatement(stmtId)
                .getBoundSql(emptyQuery)
                .getSql();
        assertThat(emptySql.toLowerCase(Locale.ROOT)).contains("and false");
        assertThat(emptySql.toLowerCase(Locale.ROOT)).doesNotContain("run_status in");
        assertThat(emptySql.toLowerCase(Locale.ROOT)).contains("order by id");
        assertThat(emptySql.toLowerCase(Locale.ROOT)).contains("limit 1");

        WorkflowRunActiveByTenantWorkflowBizDateQuery nullQuery =
                WorkflowRunActiveByTenantWorkflowBizDateQuery.builder()
                        .tenantId("t1")
                        .workflowDefinitionId(1L)
                        .bizDate(LocalDate.of(2026, 11, 15))
                        .dryRun(null)
                        .activeStatuses(null)
                        .build();
        String nullSql =
                workflowConfig.getMappedStatement(stmtId).getBoundSql(nullQuery).getSql();
        assertThat(nullSql.toLowerCase(Locale.ROOT)).contains("and false");
        assertThat(nullSql.toLowerCase(Locale.ROOT)).doesNotContain("run_status in");

        WorkflowRunActiveByTenantWorkflowBizDateQuery validQuery =
                WorkflowRunActiveByTenantWorkflowBizDateQuery.builder()
                        .tenantId("t1")
                        .workflowDefinitionId(1L)
                        .bizDate(LocalDate.of(2026, 11, 15))
                        .dryRun(false)
                        .activeStatuses(List.of("CREATED", "RUNNING"))
                        .build();
        String validSql = workflowConfig
                .getMappedStatement(stmtId)
                .getBoundSql(validQuery)
                .getSql();
        assertThat(validSql.toLowerCase(Locale.ROOT)).contains("and run_status in");
        assertThat(validSql.toLowerCase(Locale.ROOT)).doesNotContain("and false");
        assertThat(validSql.toLowerCase(Locale.ROOT)).contains("order by id");
        assertThat(validSql.toLowerCase(Locale.ROOT)).contains("limit 1");
    }

    private static Configuration loadMapper(String resource) throws Exception {
        Configuration configuration = new Configuration();
        String commonFragments = "mapper/CommonFragments.xml";
        try (InputStream common = Thread.currentThread().getContextClassLoader().getResourceAsStream(commonFragments)) {
            assertThat(common).as(commonFragments).isNotNull();
            new XMLMapperBuilder(common, configuration, commonFragments, configuration.getSqlFragments()).parse();
        }
        try (InputStream input = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            assertThat(input).as(resource).isNotNull();
            new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
        }
        return configuration;
    }

    private static <T> void assertViolationOnProperty(Set<ConstraintViolation<T>> violations, String propertyName) {
        assertThat(violations)
                .isNotEmpty()
                .anySatisfy(v -> assertThat(v.getPropertyPath().toString()).isEqualTo(propertyName));
    }
}
