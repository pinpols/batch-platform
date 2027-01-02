package io.github.pinpols.batch.orchestrator.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.pinpols.batch.orchestrator.domain.entity.TenantSchedulerSnapshotEntity;
import io.github.pinpols.batch.orchestrator.domain.param.UpdateWorkflowRunStatusParam;

/**
 * MAP-0102 统一 Mapper 层集合兜底快速语义回归测试（K28–K36，覆盖 F084–F143）。
 *
 * <p>基于真实 {@link XMLMapperBuilder} 加载 9 份生产 Mapper XML，验证每条集合语句的零命中 / 拒绝 / 合法单多值与 F138 回退语义。
 */
@DisplayName("K28–K36 Orchestrator Mapper 层统一集合兜底 XML 语义回归")
class OrchestratorK28ToK36CollectionGuardMapperXmlTest {

    private static Configuration configuration;

    @BeforeAll
    static void loadMappers() throws Exception {
        configuration = new Configuration();
        List<String> resources = List.of(
                "mapper/CommonFragments.xml",
                "mapper/PipelineProgressClaimMapper.xml",
                "mapper/ResultVersionMapper.xml",
                "mapper/SuccessInstanceArchiveMapper.xml",
                "mapper/TenantSchedulerSnapshotMapper.xml",
                "mapper/TriggerRequestMapper.xml",
                "mapper/WorkerRegistryMapper.xml",
                "mapper/WorkflowNodeMapper.xml",
                "mapper/WorkflowNodeRunMapper.xml",
                "mapper/WorkflowRunMapper.xml");
        for (String resource : resources) {
            try (InputStream xml = Resources.getResourceAsStream(resource)) {
                assertThat(xml).as("Mapper resource %s", resource).isNotNull();
                new XMLMapperBuilder(xml, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
    }

    @ParameterizedTest(name = "{0}#{1} (string={2})")
    @CsvSource({
        // K28: F084–F085
        "io.github.pinpols.batch.orchestrator.mapper.PipelineProgressClaimMapper.selectLiveClaimsByPipelines, pipelineIds, false, PipelineProgressClaimMapper.selectLiveClaimsByPipelines#pipelineIds",
        "io.github.pinpols.batch.orchestrator.mapper.PipelineProgressClaimMapper.selectRunningStagesByPipelines, pipelineIds, false, PipelineProgressClaimMapper.selectRunningStagesByPipelines#pipelineIds",
        // K29: F086
        "io.github.pinpols.batch.orchestrator.mapper.ResultVersionMapper.selectByIds, ids, false, ResultVersionMapper.selectByIds#ids",
        // K33: F133
        "io.github.pinpols.batch.orchestrator.mapper.WorkerRegistryMapper.countByTenantsAndStatus, tenantIds, true, WorkerRegistryMapper.countByTenantsAndStatus#tenantIds",
        // K34: F134
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeMapper.selectByWorkflowDefinitionIdAndNodeCodesIn, nodeCodes, true, WorkflowNodeMapper.selectByWorkflowDefinitionIdAndNodeCodesIn#nodeCodes",
        // K35: F135
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCodesIn, nodeCodes, true, WorkflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCodesIn#nodeCodes",
        // K36: F136–F137
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper.selectActiveByTenantWorkflowBizDate, activeStatuses, true, WorkflowRunMapper.selectActiveByTenantWorkflowBizDate#activeStatuses",
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper.selectTenantIdsByIdsAnyTenant, ids, false, WorkflowRunMapper.selectTenantIdsByIdsAnyTenant#ids"
    })
    @DisplayName("零命中语句: null/空集合生成恒假条件，含 null/空白元素抛非法参数，合法单多值保留 IN")
    void shouldEnforceZeroHitSemantics(String statementId, String paramName, boolean stringItems, String location) {
        MappedStatement ms = configuration.getMappedStatement(statementId);

        // null -> 零命中 false，无悬空 IN
        String nullSql = renderSql(ms, baseParams(paramName, null));
        assertThat(nullSql.toLowerCase()).contains("false");
        assertThat(nullSql.toLowerCase()).doesNotContain("in ()");

        // 空集合 -> 零命中 false，无悬空 IN
        String emptySql = renderSql(ms, baseParams(paramName, List.of()));
        assertThat(emptySql.toLowerCase()).contains("false");
        assertThat(emptySql.toLowerCase()).doesNotContain("in ()");

        // 含 null 元素 -> 拒绝
        List<Object> withNull = stringItems ? Arrays.asList("V1", null) : Arrays.asList(1L, null);
        assertRejected(ms, baseParams(paramName, withNull), paramName);

        // 字符串集合含空白元素 -> 拒绝
        if (stringItems) {
            assertRejected(ms, baseParams(paramName, List.of("V1", "   ")), paramName);
        }

        // 合法单值 / 多值 -> 生成 IN 占位
        List<Object> single = stringItems ? List.of("V1") : List.of(1L);
        List<Object> multi = stringItems ? List.of("V1", "V2") : List.of(1L, 2L);
        String singleSql = renderSql(ms, baseParams(paramName, single));
        String multiSql = renderSql(ms, baseParams(paramName, multi));
        assertThat(singleSql.toLowerCase()).contains("in");
        assertThat(singleSql).contains("?");
        assertThat(multiSql).containsPattern("\\?\\s*,\\s*\\?");
    }

    @ParameterizedTest(name = "{0}#{1}")
    @CsvSource({
        // K30: F087–F125 (39 statements)
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.lockRuntimeTreeRows, instanceIds, false, SuccessInstanceArchiveMapper.lockRuntimeTreeRows#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.selectPipelineInstanceIdsForUpdate, instanceIds, false, SuccessInstanceArchiveMapper.selectPipelineInstanceIdsForUpdate#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.selectPipelineProgressIdsForUpdate, pipelineIds, false, SuccessInstanceArchiveMapper.selectPipelineProgressIdsForUpdate#pipelineIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archivePipelineProgressByPipelineIds, pipelineIds, false, SuccessInstanceArchiveMapper.archivePipelineProgressByPipelineIds#pipelineIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.countPipelineCheckpointArchiveMismatches, pipelineIds, false, SuccessInstanceArchiveMapper.countPipelineCheckpointArchiveMismatches#pipelineIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deletePipelineProgressByPipelineIds, pipelineIds, false, SuccessInstanceArchiveMapper.deletePipelineProgressByPipelineIds#pipelineIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveJobInstancesByIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveJobInstancesByIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.countJobInstanceArchiveMismatches, instanceIds, false, SuccessInstanceArchiveMapper.countJobInstanceArchiveMismatches#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveJobPartitionsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveJobPartitionsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveJobTasksByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveJobTasksByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.countJobTaskArchiveMismatches, instanceIds, false, SuccessInstanceArchiveMapper.countJobTaskArchiveMismatches#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveJobStepInstancesByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveJobStepInstancesByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archivePipelineInstancesByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archivePipelineInstancesByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archivePipelineStepRunsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archivePipelineStepRunsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveFileRecordsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveFileRecordsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveFileDispatchRecordsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveFileDispatchRecordsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveWorkflowRunsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveWorkflowRunsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveWorkflowNodeRunsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveWorkflowNodeRunsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveJobExecutionLogsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveJobExecutionLogsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveCompensationCommandsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveCompensationCommandsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.countRuntimeTreeArchiveMismatches, instanceIds, false, SuccessInstanceArchiveMapper.countRuntimeTreeArchiveMismatches#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteJobStepInstancesByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteJobStepInstancesByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteJobTasksByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteJobTasksByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deletePipelineStepRunsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deletePipelineStepRunsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.nullifyPipelineInstanceFileIdByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.nullifyPipelineInstanceFileIdByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteFileDispatchRecordsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteFileDispatchRecordsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deletePipelineInstancesByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deletePipelineInstancesByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteJobPartitionsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteJobPartitionsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteWorkflowNodeRunsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteWorkflowNodeRunsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteWorkflowRunsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteWorkflowRunsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteJobExecutionLogsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteJobExecutionLogsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteCompensationCommandsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteCompensationCommandsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteJobMonitoringAlertClaimsByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteJobMonitoringAlertClaimsByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.nullifyParentInstanceIdByParentIds, parentIds, false, SuccessInstanceArchiveMapper.nullifyParentInstanceIdByParentIds#parentIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteJobInstancesByIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteJobInstancesByIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.selectDataQualityCheckIdsForUpdate, instanceIds, false, SuccessInstanceArchiveMapper.selectDataQualityCheckIdsForUpdate#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.archiveDataQualityChecksByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.archiveDataQualityChecksByInstanceIds#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.countDataQualityCheckArchiveMismatches, instanceIds, false, SuccessInstanceArchiveMapper.countDataQualityCheckArchiveMismatches#instanceIds",
        "io.github.pinpols.batch.orchestrator.mapper.SuccessInstanceArchiveMapper.deleteDataQualityChecksByInstanceIds, instanceIds, false, SuccessInstanceArchiveMapper.deleteDataQualityChecksByInstanceIds#instanceIds",
        // K32: F127–F129
        "io.github.pinpols.batch.orchestrator.mapper.TriggerRequestMapper.countUnlaunchedForCalendarBizDate, pendingStatuses, true, TriggerRequestMapper.countUnlaunchedForCalendarBizDate#pendingStatuses",
        "io.github.pinpols.batch.orchestrator.mapper.TriggerRequestMapper.updateAcceptanceGuarded, protectedStatuses, true, TriggerRequestMapper.updateAcceptanceGuarded#protectedStatuses",
        "io.github.pinpols.batch.orchestrator.mapper.TriggerRequestMapper.reconcileStatus, expectedStatuses, true, TriggerRequestMapper.reconcileStatus#expectedStatuses",
        // K33: F130–F132
        "io.github.pinpols.batch.orchestrator.mapper.WorkerRegistryMapper.touchHeartbeat, preservedStatuses, true, WorkerRegistryMapper.touchHeartbeat#preservedStatuses",
        "io.github.pinpols.batch.orchestrator.mapper.WorkerRegistryMapper.updateStaleHeartbeatsStatus, expectedStatuses, true, WorkerRegistryMapper.updateStaleHeartbeatsStatus#expectedStatuses",
        "io.github.pinpols.batch.orchestrator.mapper.WorkerRegistryMapper.selectReplayCapabilitiesByTenantAndWorkerGroup, statuses, true, WorkerRegistryMapper.selectReplayCapabilitiesByTenantAndWorkerGroup#statuses",
        // K36: F139–F143
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper.deleteNodeRunsByWorkflowRunIds, ids, false, WorkflowRunMapper.deleteNodeRunsByWorkflowRunIds#ids",
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper.deleteByIds, ids, false, WorkflowRunMapper.deleteByIds#ids",
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper.archiveWorkflowRunsByIds, ids, false, WorkflowRunMapper.archiveWorkflowRunsByIds#ids",
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper.archiveWorkflowNodeRunsByWorkflowRunIds, ids, false, WorkflowRunMapper.archiveWorkflowNodeRunsByWorkflowRunIds#ids",
        "io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper.countArchiveCopyMismatches, ids, false, WorkflowRunMapper.countArchiveCopyMismatches#ids"
    })
    @DisplayName("拒绝语句: null/空集合/含 null/空白元素均在发 SQL 前抛 IllegalArgumentException，合法单多值正常渲染")
    void shouldRejectInvalidCollectionsBeforeSql(
            String statementId, String paramName, boolean stringItems, String location) {
        MappedStatement ms = configuration.getMappedStatement(statementId);

        assertRejected(ms, baseParams(paramName, null), paramName);
        assertRejected(ms, baseParams(paramName, List.of()), paramName);
        List<Object> withNull = stringItems ? Arrays.asList("S1", null) : Arrays.asList(1L, null);
        assertRejected(ms, baseParams(paramName, withNull), paramName);
        if (stringItems) {
            assertRejected(ms, baseParams(paramName, List.of("S1", "  ")), paramName);
        }

        List<Object> single = stringItems ? List.of("S1") : List.of(1L);
        List<Object> multi = stringItems ? List.of("S1", "S2") : List.of(1L, 2L);
        String singleSql = renderSql(ms, baseParams(paramName, single));
        String multiSql = renderSql(ms, baseParams(paramName, multi));
        assertThat(singleSql).contains("?");
        assertThat(multiSql).containsPattern("\\?\\s*,\\s*\\?");
    }

    @Test
    @DisplayName("K31 (F126): TenantSchedulerSnapshotMapper.insertBatch 拒绝 null/空列表/含 null 行对象，合法批次正常渲染")
    void shouldRejectEmptyOrNullRowsOnTenantSchedulerSnapshotInsertBatch() {
        MappedStatement ms = configuration.getMappedStatement(
                "io.github.pinpols.batch.orchestrator.mapper.TenantSchedulerSnapshotMapper.insertBatch");
        String location = "rows";

        assertRejected(ms, Map.of("rows", List.of()), location);
        Map<String, Object> nullRows = new HashMap<>();
        nullRows.put("rows", null);
        assertRejected(ms, nullRows, location);
        TenantSchedulerSnapshotEntity row1 = new TenantSchedulerSnapshotEntity(
                null, "tenant-a", null, "fg-a", "pol-a", 1, 2, 10, 5, 15, 1, 10, "NONE", 2, null);
        TenantSchedulerSnapshotEntity row2 = new TenantSchedulerSnapshotEntity(
                null, "tenant-b", null, "fg-b", "pol-b", 1, 2, 10, 5, 15, 1, 10, "NONE", 2, null);
        assertRejected(ms, Map.of("rows", Arrays.asList(row1, null)), location);

        String sql = renderSql(ms, Map.of("rows", List.of(row1, row2)));
        assertThat(sql.toLowerCase()).contains("insert into batch.tenant_scheduler_snapshot");
        assertThat(sql.toLowerCase()).contains("values");
    }

    @Test
    @DisplayName("K36 (F138): WorkflowRunMapper.updateStatus 保留空 expectedStatuses 终态保护回退分支")
    void shouldPreserveF138FallbackOnWorkflowRunUpdateStatus() {
        MappedStatement ms = configuration.getMappedStatement(
                "io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper.updateStatus");

        String emptyFallbackSql = renderSql(
                ms,
                UpdateWorkflowRunStatusParam.builder()
                        .tenantId("tenant-a")
                        .id(1L)
                        .runStatus("SUCCESS")
                        .expectedStatuses(List.of())
                        .build());
        assertThat(emptyFallbackSql.toLowerCase()).contains("run_status not in");

        String explicitSql = renderSql(
                ms,
                UpdateWorkflowRunStatusParam.builder()
                        .tenantId("tenant-a")
                        .id(1L)
                        .runStatus("SUCCESS")
                        .expectedStatuses(List.of("RUNNING"))
                        .build());
        assertThat(explicitSql.toLowerCase()).contains("run_status in");
        assertThat(explicitSql.toLowerCase()).doesNotContain("run_status not in");
    }

    private static Map<String, Object> baseParams(String paramName, Object value) {
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", "tenant-a");
        params.put("workflowDefinitionId", 10L);
        params.put("workflowRunId", 20L);
        params.put("status", "ONLINE");
        params.put("workerGroup", "default");
        params.put("requestId", "REQ-1");
        params.put("requestStatus", "LAUNCHED");
        params.put("launchedStatus", "LAUNCHED");
        params.put("targetStatus", "OFFLINE");
        params.put("nextStatus", "ONLINE");
        params.put("workerCode", "W-1");
        params.put("currentLoad", 1);
        params.put("timeoutSeconds", 60L);
        params.put("requireUnboundInstance", true);
        params.put("jobInstanceId", 100L);
        params.put("calendarCode", "CAL-1");
        params.put("bizDate", "2027-01-02");
        params.put(paramName, value);
        return params;
    }

    private static String renderSql(MappedStatement ms, Object params) {
        BoundSql boundSql = ms.getBoundSql(params);
        return boundSql.getSql().replaceAll("\\s+", " ").trim();
    }

    private static void assertRejected(MappedStatement ms, Object params, String expectedLocation) {
        assertThatThrownBy(() -> ms.getBoundSql(params))
                .hasRootCauseInstanceOf(IllegalArgumentException.class)
                .rootCause()
                .hasMessageContaining(expectedLocation);
    }
}
