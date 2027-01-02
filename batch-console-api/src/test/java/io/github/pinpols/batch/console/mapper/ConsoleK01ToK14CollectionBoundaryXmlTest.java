package io.github.pinpols.batch.console.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.console.config.PostgresUuidTypeHandler;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiConversationMapper;
import io.github.pinpols.batch.console.domain.file.mapper.FilePipelineMapper;
import io.github.pinpols.batch.console.domain.file.mapper.FilePipelineStepRunMapper;
import io.github.pinpols.batch.console.domain.job.mapper.CalendarHolidayMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper;
import io.github.pinpols.batch.console.domain.notification.mapper.ConsoleWebhookDeliveryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.ConsoleClusterDiagnosticMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxRetryLogMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowNodeMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowRunMapper;

@DisplayName("MAP-0102 K01-K14 (batch-console-api 14 个 Mapper / 25 条语句) 统一集合边界语义回归")
class ConsoleK01ToK14CollectionBoundaryXmlTest {

    private static Configuration configuration;

    @BeforeAll
    static void loadAllConsoleMappers() throws Exception {
        configuration = new Configuration();
        configuration.getTypeHandlerRegistry().register(UUID.class, new PostgresUuidTypeHandler());
        for (String resource : List.of(
                "mapper/CommonFragments.xml",
                "mapper/PipelineProgressFragments.xml",
                "mapper/CalendarHolidayMapper.xml",
                "mapper/ConsoleAiConversationMapper.xml",
                "mapper/ConsoleClusterDiagnosticMapper.xml",
                "mapper/ConsoleUserAccountMapper.xml",
                "mapper/ConsoleWebhookDeliveryLogMapper.xml",
                "mapper/FilePipelineMapper.xml",
                "mapper/FilePipelineStepRunMapper.xml",
                "mapper/JobDefinitionMapper.xml",
                "mapper/JobInstanceMapper.xml",
                "mapper/OutboxRetryLogMapper.xml",
                "mapper/TenantMapper.xml",
                "mapper/WorkflowEdgeMapper.xml",
                "mapper/WorkflowNodeMapper.xml",
                "mapper/WorkflowRunMapper.xml")) {
            parseMapper(configuration, resource);
        }
    }

    @ParameterizedTest(name = "{0} ({1}#{2})")
    @MethodSource("rejectScalarCases")
    @DisplayName("拒绝口径(标量集合): null/空/含null/含空白抛出定位异常，单值与多值正常渲染")
    void shouldRejectInvalidScalarCollectionAndRenderValidSql(
            String fId,
            String statementId,
            String paramName,
            String expectedLocation,
            Map<String, Object> baseParams,
            List<Object> singleValue,
            List<Object> multiValue,
            boolean stringElements,
            String expectedInColumn) {
        MappedStatement statement = configuration.getMappedStatement(statementId);

        assertRejects(statement, withParam(baseParams, paramName, null), paramName);
        assertRejects(statement, withParam(baseParams, paramName, List.of()), paramName);
        assertRejects(
                statement, withParam(baseParams, paramName, Arrays.asList(singleValue.getFirst(), null)), paramName);
        if (stringElements) {
            assertRejects(statement, withParam(baseParams, paramName, List.of("   ")), paramName);
            assertRejects(statement, withParam(baseParams, paramName, List.of(singleValue.getFirst(), "")), paramName);
        }

        String singleSql = normalizeSql(statement.getBoundSql(withParam(baseParams, paramName, singleValue)));
        assertThat(singleSql).as(fId + " single").contains(expectedInColumn + " in ( ? )");

        String multiSql = normalizeSql(statement.getBoundSql(withParam(baseParams, paramName, multiValue)));
        assertThat(multiSql).as(fId + " multi").contains(expectedInColumn + " in ( ? , ? )");
    }

    @ParameterizedTest(name = "{0} ({1}#{2})")
    @MethodSource("rejectObjectBatchCases")
    @DisplayName("拒绝口径(对象批量插入): null/空/含null元素抛出定位异常，单行与多行正常渲染 VALUES")
    void shouldRejectInvalidObjectBatchAndRenderValidValues(
            String fId,
            String statementId,
            String paramName,
            String expectedLocation,
            Map<String, Object> baseParams,
            Object firstItem,
            Object secondItem) {
        MappedStatement statement = configuration.getMappedStatement(statementId);

        assertRejects(statement, withParam(baseParams, paramName, null), paramName);
        assertRejects(statement, withParam(baseParams, paramName, List.of()), paramName);
        assertRejects(statement, withParam(baseParams, paramName, Arrays.asList(firstItem, null)), paramName);

        String singleSql = normalizeSql(statement.getBoundSql(withParam(baseParams, paramName, List.of(firstItem))));
        assertThat(singleSql).as(fId + " single insert").contains("values (");

        String multiSql =
                normalizeSql(statement.getBoundSql(withParam(baseParams, paramName, List.of(firstItem, secondItem))));
        assertThat(multiSql).as(fId + " multi insert").contains("values (").contains(") , (");
    }

    @ParameterizedTest(name = "{0} ({1}#{2})")
    @MethodSource("zeroMatchCases")
    @DisplayName("零命中口径: null/空集合生成 and false 且保留租户隔离，含null/空白抛异常，单值多值正常渲染")
    void shouldRenderZeroMatchForEmptyOrNullAndRejectInvalidElements(
            String fId,
            String statementId,
            String paramName,
            String expectedLocation,
            Map<String, Object> baseParams,
            List<Object> singleValue,
            List<Object> multiValue,
            boolean stringElements,
            String expectedInColumn,
            String expectedTenantPredicate) {
        MappedStatement statement = configuration.getMappedStatement(statementId);

        for (Object emptyOrNull : Arrays.asList(null, List.of())) {
            String sql = normalizeSql(statement.getBoundSql(withParam(baseParams, paramName, emptyOrNull)));
            assertThat(sql)
                    .as(fId + " empty/null")
                    .contains(expectedTenantPredicate)
                    .contains("and false")
                    .doesNotContain(expectedInColumn + " in");
        }

        assertRejects(
                statement, withParam(baseParams, paramName, Arrays.asList(singleValue.getFirst(), null)), paramName);
        if (stringElements) {
            assertRejects(statement, withParam(baseParams, paramName, List.of(" ")), paramName);
            assertRejects(
                    statement, withParam(baseParams, paramName, List.of(singleValue.getFirst(), "\t")), paramName);
        }

        String singleSql = normalizeSql(statement.getBoundSql(withParam(baseParams, paramName, singleValue)));
        assertThat(singleSql)
                .as(fId + " single")
                .contains(expectedTenantPredicate)
                .contains(expectedInColumn + " in ( ? )")
                .doesNotContain("and false");

        String multiSql = normalizeSql(statement.getBoundSql(withParam(baseParams, paramName, multiValue)));
        assertThat(multiSql)
                .as(fId + " multi")
                .contains(expectedTenantPredicate)
                .contains(expectedInColumn + " in ( ? , ? )")
                .doesNotContain("and false");
    }

    @Test
    @DisplayName("关联可选筛选保留原语义: F021-022 / F029-030 / F032-033 / F037-038 空集合不退化为 and false")
    void shouldPreserveOptionalFilterSemantics() {
        Map<String, Object> jobQuery =
                Map.of("tenantId", "tenant-a", "instanceStatuses", List.of(), "pageRequest", new PageRequest(1, 15));
        for (String stmt : List.of("selectByQuery", "countByQuery")) {
            String sql = normalizeSql(configuration
                    .getMappedStatement(JobInstanceMapper.class.getName() + "." + stmt)
                    .getBoundSql(jobQuery));
            assertThat(sql).contains("tenant_id = ?").doesNotContain("and false");
        }

        Map<String, Object> retryQuery =
                Map.of("tenantId", "tenant-a", "retryStatuses", List.of(), "pageRequest", new PageRequest(1, 15));
        for (String stmt : List.of("selectByQuery", "countByQuery")) {
            String sql = normalizeSql(configuration
                    .getMappedStatement(OutboxRetryLogMapper.class.getName() + "." + stmt)
                    .getBoundSql(retryQuery));
            assertThat(sql).contains("r.tenant_id = ?").doesNotContain("and false");
        }

        Map<String, Object> tenantQuery = Map.of("excludedTenantIds", List.of(), "pageRequest", new PageRequest(1, 15));
        for (String stmt : List.of("selectByQuery", "countByQuery")) {
            String sql = normalizeSql(configuration
                    .getMappedStatement(TenantMapper.class.getName() + "." + stmt)
                    .getBoundSql(tenantQuery));
            assertThat(sql).doesNotContain("not in").doesNotContain("and false");
        }

        Map<String, Object> wfQuery =
                Map.of("tenantId", "tenant-a", "runStatuses", List.of(), "pageRequest", new PageRequest(1, 15));
        for (String stmt : List.of("selectByQuery", "countByQuery")) {
            String sql = normalizeSql(configuration
                    .getMappedStatement(WorkflowRunMapper.class.getName() + "." + stmt)
                    .getBoundSql(wfQuery));
            assertThat(sql).contains("tenant_id = ?").doesNotContain("and false");
        }
    }

    private static List<Arguments> rejectScalarCases() {
        return List.of(
                // K02: F005
                Arguments.of(
                        "F005",
                        ConsoleAiConversationMapper.class.getName() + ".selectRecentTurnsByStatuses",
                        "turnStatuses",
                        "ConsoleAiConversationMapper.selectRecentTurnsByStatuses#turnStatuses",
                        Map.of("conversationId", "conv-1", "tenantId", "tenant-a", "limit", 10),
                        List.of("COMPLETED"),
                        List.of("COMPLETED", "FAILED"),
                        true,
                        "turn_status"),
                // K03: F006-F009
                Arguments.of(
                        "F006",
                        ConsoleClusterDiagnosticMapper.class.getName() + ".countOutboxEventsByStatuses",
                        "statuses",
                        "ConsoleClusterDiagnosticMapper.countOutboxEventsByStatuses#statuses",
                        Map.of("tenantId", "tenant-a"),
                        List.of("NEW"),
                        List.of("NEW", "FAILED"),
                        true,
                        "publish_status"),
                Arguments.of(
                        "F007",
                        ConsoleClusterDiagnosticMapper.class.getName() + ".countJobInstancesByStatuses",
                        "statuses",
                        "ConsoleClusterDiagnosticMapper.countJobInstancesByStatuses#statuses",
                        Map.of("tenantId", "tenant-a"),
                        List.of("RUNNING"),
                        List.of("RUNNING", "WAITING"),
                        true,
                        "instance_status"),
                Arguments.of(
                        "F008",
                        ConsoleClusterDiagnosticMapper.class.getName() + ".countOldTerminalJobInstances",
                        "terminalStatuses",
                        "ConsoleClusterDiagnosticMapper.countOldTerminalJobInstances#terminalStatuses",
                        Map.of("tenantId", "tenant-a", "olderThanDays", 30),
                        List.of("SUCCESS"),
                        List.of("SUCCESS", "FAILED"),
                        true,
                        "instance_status"),
                Arguments.of(
                        "F009",
                        ConsoleClusterDiagnosticMapper.class.getName() + ".selectArchivePolicyCoverage",
                        "targetTables",
                        "ConsoleClusterDiagnosticMapper.selectArchivePolicyCoverage#targetTables",
                        Map.of(),
                        List.of("job_instance"),
                        List.of("job_instance", "outbox_event"),
                        true,
                        "target_table"),
                // K04: F012
                Arguments.of(
                        "F012",
                        ConsoleUserAccountMapper.class.getName() + ".selectBuiltinSystemAccounts",
                        "usernames",
                        "ConsoleUserAccountMapper.selectBuiltinSystemAccounts#usernames",
                        Map.of(),
                        List.of("admin"),
                        List.of("admin", "auditor"),
                        true,
                        "username"),
                // K05: F013-F014
                Arguments.of(
                        "F013",
                        ConsoleWebhookDeliveryLogMapper.class.getName() + ".findEligibleRetriesByStatuses",
                        "eligibleStatuses",
                        "ConsoleWebhookDeliveryLogMapper.findEligibleRetriesByStatuses#eligibleStatuses",
                        Map.of("now", Instant.EPOCH, "limit", 20),
                        List.of("RETRY_SCHEDULED"),
                        List.of("RETRY_SCHEDULED", "FAILED"),
                        true,
                        "delivery_status"),
                Arguments.of(
                        "F014",
                        ConsoleWebhookDeliveryLogMapper.class.getName() + ".claimForRetryByStatuses",
                        "eligibleStatuses",
                        "ConsoleWebhookDeliveryLogMapper.claimForRetryByStatuses#eligibleStatuses",
                        Map.of("id", 99L),
                        List.of("RETRY_SCHEDULED"),
                        List.of("RETRY_SCHEDULED", "FAILED"),
                        true,
                        "delivery_status"),
                // K06: F015
                Arguments.of(
                        "F015",
                        FilePipelineMapper.class.getName() + ".countByStatuses",
                        "statuses",
                        "FilePipelineMapper.countByStatuses#statuses",
                        Map.of("tenantId", "tenant-a"),
                        List.of("RUNNING"),
                        List.of("RUNNING", "PENDING"),
                        true,
                        "run_status"),
                // K08: F020
                Arguments.of(
                        "F020",
                        JobDefinitionMapper.class.getName() + ".batchToggleEnabled",
                        "ids",
                        "JobDefinitionMapper.batchToggleEnabled#ids",
                        Map.of("tenantId", "tenant-a", "enabled", true, "updatedBy", "op-1"),
                        List.of(10L),
                        List.of(10L, 20L),
                        false,
                        "id"),
                // K09: F023-F025
                Arguments.of(
                        "F023",
                        JobInstanceMapper.class.getName() + ".countByStatuses",
                        "statuses",
                        "JobInstanceMapper.countByStatuses#statuses",
                        Map.of("tenantId", "tenant-a"),
                        List.of("RUNNING"),
                        List.of("RUNNING", "WAITING"),
                        true,
                        "instance_status"),
                Arguments.of(
                        "F024",
                        JobInstanceMapper.class.getName() + ".countByStatusesOnBizDate",
                        "statuses",
                        "JobInstanceMapper.countByStatusesOnBizDate#statuses",
                        Map.of("tenantId", "tenant-a", "bizDate", LocalDate.of(2027, 1, 2)),
                        List.of("RUNNING"),
                        List.of("RUNNING", "FAILED"),
                        true,
                        "instance_status"),
                Arguments.of(
                        "F025",
                        JobInstanceMapper.class.getName() + ".countSlaBreaches",
                        "activeStatuses",
                        "JobInstanceMapper.countSlaBreaches#activeStatuses",
                        Map.of("tenantId", "tenant-a"),
                        List.of("RUNNING"),
                        List.of("RUNNING", "READY"),
                        true,
                        "instance_status"),
                // K10: F031
                Arguments.of(
                        "F031",
                        OutboxRetryLogMapper.class.getName() + ".countByStatuses",
                        "statuses",
                        "OutboxRetryLogMapper.countByStatuses#statuses",
                        Map.of("tenantId", "tenant-a"),
                        List.of("WAITING"),
                        List.of("WAITING", "FAILED"),
                        true,
                        "retry_status"),
                // K11: F034
                Arguments.of(
                        "F034",
                        TenantMapper.class.getName() + ".selectByTenantIds",
                        "tenantIds",
                        "TenantMapper.selectByTenantIds#tenantIds",
                        Map.of(),
                        List.of("tenant-a"),
                        List.of("tenant-a", "tenant-b"),
                        true,
                        "tenant_id"),
                // K14: F039
                Arguments.of(
                        "F039",
                        WorkflowRunMapper.class.getName() + ".countByStatuses",
                        "statuses",
                        "WorkflowRunMapper.countByStatuses#statuses",
                        Map.of("tenantId", "tenant-a"),
                        List.of("RUNNING"),
                        List.of("RUNNING", "WAITING"),
                        true,
                        "run_status"));
    }

    private static List<Arguments> rejectObjectBatchCases() {
        Map<String, Object> holiday1 = Map.of(
                "tenantId", "tenant-a",
                "calendarId", 1L,
                "bizDate", "2027-01-01",
                "dayType", "HOLIDAY",
                "holidayName", "New Year",
                "description", "desc");
        Map<String, Object> holiday2 = Map.of(
                "tenantId", "tenant-a",
                "calendarId", 1L,
                "bizDate", "2027-01-02",
                "dayType", "HOLIDAY",
                "holidayName", "Holiday 2",
                "description", "desc2");
        Map<String, Object> rule1 = Map.of("upstreamJobCode", "JOB_UP_1", "bizDateAlignment", "SAME_DAY");
        Map<String, Object> rule2 = Map.of("upstreamJobCode", "JOB_UP_2", "bizDateAlignment", "PREV_BIZ_DAY");

        return List.of(
                // K01: F003-F004
                Arguments.of(
                        "F003",
                        CalendarHolidayMapper.class.getName() + ".batchInsert",
                        "list",
                        "CalendarHolidayMapper.batchInsert#list",
                        Map.of(),
                        holiday1,
                        holiday2),
                Arguments.of(
                        "F004",
                        CalendarHolidayMapper.class.getName() + ".upsertBatch",
                        "list",
                        "CalendarHolidayMapper.upsertBatch#list",
                        Map.of(),
                        holiday1,
                        holiday2),
                // K08: F019
                Arguments.of(
                        "F019",
                        JobDefinitionMapper.class.getName() + ".insertDependencyRules",
                        "rules",
                        "JobDefinitionMapper.insertDependencyRules#rules",
                        Map.of("tenantId", "tenant-a", "downstreamJobCode", "JOB_DOWN"),
                        rule1,
                        rule2));
    }

    private static List<Arguments> zeroMatchCases() {
        return List.of(
                // K07: F016-F018
                Arguments.of(
                        "F016",
                        FilePipelineStepRunMapper.class.getName() + ".selectExecutionsByIds",
                        "pipelineInstanceIds",
                        "FilePipelineStepRunMapper.selectExecutionsByIds#pipelineInstanceIds",
                        Map.of("tenantId", "tenant-a"),
                        List.of(1001L),
                        List.of(1001L, 1002L),
                        false,
                        "id",
                        "tenant_id=?"),
                Arguments.of(
                        "F017",
                        FilePipelineStepRunMapper.class.getName() + ".selectLatestProgressByPipelineInstances",
                        "pipelineInstanceIds",
                        "FilePipelineStepRunMapper.selectLatestProgressByPipelineInstances#pipelineInstanceIds",
                        Map.of("tenantId", "tenant-a"),
                        List.of(1001L),
                        List.of(1001L, 1002L),
                        false,
                        "s.pipeline_instance_id",
                        "p.tenant_id = ?"),
                Arguments.of(
                        "F018",
                        FilePipelineStepRunMapper.class.getName() + ".selectFileInfosByPipelineInstances",
                        "pipelineInstanceIds",
                        "FilePipelineStepRunMapper.selectFileInfosByPipelineInstances#pipelineInstanceIds",
                        Map.of("tenantId", "tenant-a"),
                        List.of(1001L),
                        List.of(1001L, 1002L),
                        false,
                        "p.id",
                        "p.tenant_id = ?"),
                // K09: F026
                Arguments.of(
                        "F026",
                        JobInstanceMapper.class.getName() + ".selectByInstanceNos",
                        "instanceNos",
                        "JobInstanceMapper.selectByInstanceNos#instanceNos",
                        Map.of("tenantId", "tenant-a"),
                        List.of("INS-001"),
                        List.of("INS-001", "INS-002"),
                        true,
                        "instance_no",
                        "tenant_id = ?"),
                // K12: F035
                Arguments.of(
                        "F035",
                        WorkflowEdgeMapper.class.getName() + ".selectByDefinitionIds",
                        "workflowDefinitionIds",
                        "WorkflowEdgeMapper.selectByDefinitionIds#workflowDefinitionIds",
                        Map.of("tenantId", "tenant-a"),
                        List.of(501L),
                        List.of(501L, 502L),
                        false,
                        "e.workflow_definition_id",
                        "d.tenant_id = ?"),
                // K13: F036
                Arguments.of(
                        "F036",
                        WorkflowNodeMapper.class.getName() + ".selectByDefinitionIds",
                        "workflowDefinitionIds",
                        "WorkflowNodeMapper.selectByDefinitionIds#workflowDefinitionIds",
                        Map.of("tenantId", "tenant-a"),
                        List.of(501L),
                        List.of(501L, 502L),
                        false,
                        "n.workflow_definition_id",
                        "d.tenant_id = ?"));
    }

    private static void assertRejects(MappedStatement statement, Map<String, Object> params, String expectedLocation) {
        assertThatThrownBy(() -> statement.getBoundSql(params))
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .rootCause()
                .hasMessageContaining(expectedLocation);
    }

    private static Map<String, Object> withParam(Map<String, Object> base, String key, Object value) {
        Map<String, Object> copy = new HashMap<>(base);
        copy.put(key, value);
        return copy;
    }

    private static String normalizeSql(BoundSql boundSql) {
        return boundSql.getSql().replaceAll("\\s+", " ").trim().toLowerCase();
    }

    private static void parseMapper(Configuration targetConfig, String resource) throws Exception {
        try (InputStream inputStream =
                Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            assertThat(inputStream).as(resource).isNotNull();
            byte[] mapperBytes = inputStream.readAllBytes();
            new XMLMapperBuilder(
                            new ByteArrayInputStream(mapperBytes),
                            targetConfig,
                            resource,
                            targetConfig.getSqlFragments())
                    .parse();
        }
    }
}
