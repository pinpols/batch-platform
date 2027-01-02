package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.enums.ConfigVersionPolicy;
import io.github.pinpols.batch.common.enums.ResultVersionPolicy;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.BatchOrchestratorApplication;
import io.github.pinpols.batch.orchestrator.application.service.replay.WorkflowRunReplayCommand;
import io.github.pinpols.batch.orchestrator.application.service.replay.WorkflowRunReplayPreviewResponse;
import io.github.pinpols.batch.orchestrator.application.service.replay.WorkflowRunReplayPreviewService;
import io.github.pinpols.batch.orchestrator.application.service.replay.WorkflowRunReplaySourceResolver;
import io.github.pinpols.batch.orchestrator.application.service.task.TaskOutcomeService;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunExecutionSnapshot;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunLaunchService;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunManagementApplicationService;
import io.github.pinpols.batch.orchestrator.domain.command.TaskOutcomeCommand;
import io.github.pinpols.batch.orchestrator.integration.support.LaunchIntegrationFixture;
import io.github.pinpols.batch.orchestrator.integration.support.LaunchIntegrationFixture.WorkflowLaunchSeed;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

@Tag("integration")
@SpringBootTest(classes = BatchOrchestratorApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DisplayName("WF-END TODO-01: 完整定义准入与禁用节点快照读写一致性（PostgreSQL 19）")
class WorkflowFullDefinitionAdmissionIntegrationTest extends AbstractIntegrationTest {

    private static final LocalDate BIZ_DATE = LocalDate.of(2027, 1, 2);

    private final JdbcTemplate jdbc;
    private final WorkflowRunLaunchService launchService;
    private final WorkflowRunManagementApplicationService managementService;
    private final WorkflowRunReplaySourceResolver replaySourceResolver;
    private final WorkflowRunReplayPreviewService replayPreviewService;
    private final WorkflowRunMapper workflowRunMapper;
    private final TaskOutcomeService taskOutcomeService;

    private String tenantId;

    @Autowired
    WorkflowFullDefinitionAdmissionIntegrationTest(
            JdbcTemplate jdbc,
            WorkflowRunLaunchService launchService,
            WorkflowRunManagementApplicationService managementService,
            WorkflowRunReplaySourceResolver replaySourceResolver,
            WorkflowRunReplayPreviewService replayPreviewService,
            WorkflowRunMapper workflowRunMapper,
            TaskOutcomeService taskOutcomeService) {
        this.jdbc = jdbc;
        this.launchService = launchService;
        this.managementService = managementService;
        this.replaySourceResolver = replaySourceResolver;
        this.replayPreviewService = replayPreviewService;
        this.workflowRunMapper = workflowRunMapper;
        this.taskOutcomeService = taskOutcomeService;
    }

    @AfterEach
    void clearTenantContext() {
        RlsTenantContextHolder.clear();
    }

    @Test
    @DisplayName("包含禁用第二个 END 的定义在启动准入阶段被拒绝，且零 workflow_run 写入")
    void shouldRejectLaunchWithZeroRuns_whenDisabledSecondEndExists() {
        tenantId = "wf-disabled-end-" + UUID.randomUUID().toString().replace("-", "");
        WorkflowLaunchSeed seed = LaunchIntegrationFixture.prepareWorkflowLaunchWithWorker(
                jdbc, tenantId, "GENERAL", "WG-" + tenantId, TriggerType.API, BIZ_DATE);
        String insertDisabledEndSql = """
                insert into batch.workflow_node (
                    tenant_id, workflow_definition_id, node_code, node_name, node_type,
                    node_order, retry_policy, retry_max_count, timeout_seconds, enabled
                ) values (?, ?, 'END_2', 'Disabled End', 'END', 3, 'NONE', 0, 0, false)
                """;
        jdbc.update(insertDisabledEndSql, tenantId, seed.workflowDefinitionId());

        LaunchRequest request = LaunchRequest.builder()
                .tenantId(tenantId)
                .workflowDefinitionId(seed.workflowDefinitionId())
                .bizDate(BIZ_DATE)
                .triggerType(TriggerType.API)
                .requestId(seed.requestId())
                .traceId("trace-" + tenantId)
                .params(Map.of())
                .build();

        assertThatThrownBy(() -> RlsTenantContextHolder.runWithTenant(tenantId, () -> launchService.launch(request)))
                .isInstanceOf(BizException.class)
                .hasMessage("error.workflow.definition_invalid");

        Integer runCount = jdbc.queryForObject(
                "select count(*) from batch.workflow_run where tenant_id = ? and workflow_definition_id = ?",
                Integer.class,
                tenantId,
                seed.workflowDefinitionId());
        assertThat(runCount).isZero();
    }

    @Test
    @DisplayName("禁用业务 JOB 与禁用边合法共存：可启动、反序列化、暂停恢复、完结且可重放，不派发禁用 JOB")
    void shouldLaunchDeserializeResumeAndReplayCleanly_whenDisabledJobWithDisabledEdgeExists() {
        tenantId = "wf-disabled-job-" + UUID.randomUUID().toString().replace("-", "");
        WorkflowLaunchSeed seed = LaunchIntegrationFixture.prepareWorkflowLaunchWithWorker(
                jdbc, tenantId, "GENERAL", "WG-" + tenantId, TriggerType.API, BIZ_DATE);

        // 禁用 JOB_X 关联一个不存在/未启用的作业，并由禁用边 J -> JOB_X 连接
        String insertDisabledJobSql = """
                insert into batch.workflow_node (
                    tenant_id, workflow_definition_id, node_code, node_name, node_type,
                    related_job_code, node_order, retry_policy, retry_max_count, timeout_seconds, enabled
                ) values (?, ?, 'JOB_X', 'Disabled Job', 'JOB', 'MISSING_OR_DISABLED_JOB', 3, 'NONE', 0, 0, false)
                """;
        jdbc.update(insertDisabledJobSql, tenantId, seed.workflowDefinitionId());
        String insertDisabledEdgeSql = """
                insert into batch.workflow_edge (
                    tenant_id, workflow_definition_id, from_node_code, to_node_code, edge_type, enabled
                ) values (?, ?, 'JOB', 'JOB_X', 'SUCCESS', false)
                """;
        jdbc.update(insertDisabledEdgeSql, tenantId, seed.workflowDefinitionId());

        LaunchRequest request = LaunchRequest.builder()
                .tenantId(tenantId)
                .workflowDefinitionId(seed.workflowDefinitionId())
                .bizDate(BIZ_DATE)
                .triggerType(TriggerType.API)
                .requestId(seed.requestId())
                .traceId("trace-" + tenantId)
                .params(Map.of("amount", 100))
                .build();

        RlsTenantContextHolder.runWithTenant(tenantId, () -> launchService.launch(request));

        Long runId = jdbc.queryForObject(
                "select id from batch.workflow_run where tenant_id = ? and workflow_definition_id = ?",
                Long.class,
                tenantId,
                seed.workflowDefinitionId());
        assertThat(runId).isNotNull();

        // 1) 反序列化冻结快照应成功且包含完整 nodes（含禁用 JOB_X），但 jobDefinitions 不含 JOB_X
        WorkflowRunEntity persistedRun =
                RlsTenantContextHolder.runWithTenant(tenantId, () -> workflowRunMapper.selectById(tenantId, runId));
        WorkflowRunExecutionSnapshot snapshot = WorkflowRunExecutionSnapshot.from(persistedRun);
        assertThat(snapshot).isNotNull();
        assertThat(snapshot.node("JOB_X")).isNotNull();
        assertThat(snapshot.node("JOB_X").getEnabled()).isFalse();
        assertThat(snapshot.jobDefinition("JOB")).isNotNull();
        assertThat(snapshot.jobDefinition("JOB_X")).isNull();

        // 2) PAUSE -> RESUME 应通过冻结图准入且不派发 JOB_X
        RlsTenantContextHolder.runWithTenant(tenantId, () -> managementService.pause(tenantId, runId));
        RlsTenantContextHolder.runWithTenant(tenantId, () -> managementService.resume(tenantId, runId));

        // 3) 完成 JOB -> WorkflowRun 正常终结为 SUCCESS 且从未派发 JOB_X
        Long jobInstanceId = jdbc.queryForObject(
                "select job_instance_id from batch.workflow_node_run where workflow_run_id = ? and node_code = 'JOB'",
                Long.class,
                runId);
        Long taskId = jdbc.queryForObject(
                "select id from batch.job_task where tenant_id = ? and job_instance_id = ? limit 1",
                Long.class,
                tenantId,
                jobInstanceId);
        jdbc.update(
                "update batch.job_task set task_status = 'RUNNING', started_at = now() where tenant_id = ? and id = ?",
                tenantId,
                taskId);
        TaskOutcomeCommand successCommand = TaskOutcomeCommand.builder()
                .tenantId(tenantId)
                .taskId(taskId)
                .success(true)
                .resultSummary("{}")
                .build();
        RlsTenantContextHolder.runWithTenant(tenantId, () -> taskOutcomeService.applyTaskOutcome(successCommand));

        String runStatus = jdbc.queryForObject(
                "select run_status from batch.workflow_run where tenant_id = ? and id = ?",
                String.class,
                tenantId,
                runId);
        assertThat(runStatus).isEqualTo("SUCCESS");
        Integer disabledJobRuns = jdbc.queryForObject(
                "select count(*) from batch.workflow_node_run where workflow_run_id = ? and node_code = 'JOB_X'",
                Integer.class,
                runId);
        assertThat(disabledJobRuns).isZero();

        // 4) 终态后重放源解析与重放预览均应通过，且禁用 JOB_X 不产生 CONFIGURATION_UNAVAILABLE 阻断
        WorkflowRunReplaySourceResolver.Source replaySource =
                RlsTenantContextHolder.runWithTenant(tenantId, () -> replaySourceResolver.resolve(tenantId, runId));
        assertThat(replaySource.rootParams()).containsEntry("amount", 100);
        WorkflowRunReplayCommand previewCommand = WorkflowRunReplayCommand.builder()
                .tenantId(tenantId)
                .workflowRunId(runId)
                .reason("verify disabled job replay preview")
                .requestedBy("ops-user")
                .resultPolicy(ResultVersionPolicy.CREATE_NEW_VERSION.code())
                .configVersionPolicy(ConfigVersionPolicy.USE_ORIGINAL_CONFIG.code())
                .traceId("trace-preview-" + tenantId)
                .build();
        WorkflowRunReplayPreviewResponse previewResponse =
                RlsTenantContextHolder.runWithTenant(tenantId, () -> replayPreviewService.preview(previewCommand));
        assertThat(previewResponse.nodes())
                .filteredOn(node -> "JOB_X".equals(node.nodeCode()))
                .singleElement()
                .satisfies(disabledNode ->
                        assertThat(disabledNode.blockers()).doesNotContain("CONFIGURATION_UNAVAILABLE"));

        // 5) 启用 JOB 缺元数据仍拒绝反序列化
        WorkflowRunEntity corrupted = new WorkflowRunEntity();
        corrupted.setId(runId);
        corrupted.setTenantId(tenantId);
        corrupted.setWorkflowDefinitionId(seed.workflowDefinitionId());
        corrupted.setWorkflowVersionSnapshot(persistedRun.getWorkflowVersionSnapshot());
        corrupted.setExecutionSnapshot(JsonUtils.toJson(Map.of(
                "schemaVersion", 2,
                "workflowDefinitionId", seed.workflowDefinitionId(),
                "workflowVersion", persistedRun.getWorkflowVersionSnapshot(),
                "nodes", snapshot.nodes(),
                "edges", snapshot.edges(),
                "jobDefinitions", Map.of())));
        assertThatThrownBy(() -> WorkflowRunExecutionSnapshot.from(corrupted))
                .isInstanceOf(BizException.class)
                .hasMessage("error.workflow.execution_snapshot_invalid");
    }
}
