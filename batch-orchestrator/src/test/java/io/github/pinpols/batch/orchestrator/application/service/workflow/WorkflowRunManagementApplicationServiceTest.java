package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import com.fasterxml.jackson.core.type.TypeReference;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.application.engine.WorkflowTerminalOutboxService;
import io.github.pinpols.batch.orchestrator.application.service.governance.AlertEventService;
import io.github.pinpols.batch.orchestrator.application.service.task.OrchestratorJobMappers;
import io.github.pinpols.batch.orchestrator.application.service.task.WorkflowRunResumeProgressor;
import io.github.pinpols.batch.orchestrator.config.SensorProperties;
import io.github.pinpols.batch.orchestrator.domain.command.AlertEmitCommand;
import io.github.pinpols.batch.orchestrator.domain.entity.JobExecutionLogEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeRunEntity;
import io.github.pinpols.batch.orchestrator.domain.param.UpdateNodeRunStatusParam;
import io.github.pinpols.batch.orchestrator.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobExecutionLogMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobTaskMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowDefinitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeRunMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;

@DisplayName("流程运行管理应用服务: 节点跳过入口与状态返回口径")
class WorkflowRunManagementApplicationServiceTest {

    @Test
    @DisplayName("两个跳过节点入口都可用, 分别返回跳过状态与操作人信息")
    void shouldSupportBothSkipEntrypoints_whenSkippingNode() {
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowNodeRunMapper workflowNodeRunMapper = mock(WorkflowNodeRunMapper.class);
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(1L);
        run.setTenantId("tenant-A");
        run.setRunStatus("RUNNING");
        WorkflowNodeRunEntity node = new WorkflowNodeRunEntity();
        node.setId(2L);
        node.setNodeStatus("FAILED");
        when(workflowRunMapper.selectById("tenant-A", 1L)).thenReturn(run);
        when(workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCode(1L, "NODE"))
                .thenReturn(node);
        when(workflowNodeRunMapper.updateStatus(ArgumentMatchers.any())).thenReturn(1, 1);

        WorkflowRunManagementApplicationService service = new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                mock(WorkflowDefinitionMapper.class),
                workflowNodeRunMapper,
                mock(WorkflowTerminalOutboxService.class),
                mock(WorkflowDagService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowNodeDispatchService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowRunResumeProgressor.class),
                mock(OrchestratorJobMappers.class),
                null,
                null,
                mock(WorkflowNodeTerminalFinalizer.class));

        assertThat(service.skipNode("tenant-A", 1L, "NODE").nodeStatus()).isEqualTo("SKIPPED");
        assertThat(service.skipNode("tenant-A", 1L, "NODE", "operator-1", "manual review"))
                .extracting(WorkflowManagementResults.NodeAction::nodeStatus)
                .isEqualTo("SKIPPED");
    }

    @Test
    @DisplayName("取消或终止工作流运行时向关联子作业下发协作取消信号且不篡改子实例生命周期")
    void shouldRequestCooperativeCancelForChildJobInstances_whenCancellingWorkflowRun() {
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowNodeRunMapper workflowNodeRunMapper = mock(WorkflowNodeRunMapper.class);
        WorkflowTerminalOutboxService terminalOutbox = mock(WorkflowTerminalOutboxService.class);
        JobTaskMapper jobTaskMapper = mock(JobTaskMapper.class);
        OrchestratorJobMappers jobMappers = new OrchestratorJobMappers(null, null, jobTaskMapper, null, null);

        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(10L);
        run.setTenantId("tenant-A");
        run.setRunStatus("RUNNING");
        run.setRelatedJobInstanceId(29L);
        WorkflowNodeRunEntity runningNode = new WorkflowNodeRunEntity();
        runningNode.setId(20L);
        runningNode.setNodeCode("STEP_1");
        runningNode.setNodeStatus("RUNNING");
        runningNode.setJobInstanceId(30L);

        when(workflowRunMapper.selectById("tenant-A", 10L)).thenReturn(run);
        when(workflowRunMapper.updateStatus(ArgumentMatchers.any())).thenReturn(1);
        when(workflowNodeRunMapper.selectByWorkflowRunId(10L)).thenReturn(List.of(runningNode));

        WorkflowRunManagementApplicationService service = new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                mock(WorkflowDefinitionMapper.class),
                workflowNodeRunMapper,
                terminalOutbox,
                mock(WorkflowDagService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowNodeDispatchService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowRunResumeProgressor.class),
                jobMappers,
                null,
                null,
                mock(WorkflowNodeTerminalFinalizer.class));

        WorkflowManagementResults.RunAction action = service.cancel("tenant-A", 10L);

        assertThat(action.status()).isEqualTo("TERMINATED");
        verify(jobTaskMapper).requestCancelByInstance("tenant-A", 29L);
        verify(jobTaskMapper).requestCancelByInstance("tenant-A", 30L);
        verify(terminalOutbox)
                .writeTerminalEvent(
                        ArgumentMatchers.eq(run), ArgumentMatchers.eq("TERMINATED"), ArgumentMatchers.any());
    }

    @Test
    @DisplayName("工作流终止 CAS 失利时抛出状态冲突且不发终态事件或协作取消信号")
    void shouldFailAndNotRequestCancel_whenWorkflowRunCasLosesRace() {
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowNodeRunMapper workflowNodeRunMapper = mock(WorkflowNodeRunMapper.class);
        WorkflowTerminalOutboxService terminalOutbox = mock(WorkflowTerminalOutboxService.class);
        JobTaskMapper jobTaskMapper = mock(JobTaskMapper.class);
        OrchestratorJobMappers jobMappers = new OrchestratorJobMappers(null, null, jobTaskMapper, null, null);

        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(12L);
        run.setTenantId("tenant-A");
        run.setRunStatus("RUNNING");

        when(workflowRunMapper.selectById("tenant-A", 12L)).thenReturn(run);
        when(workflowRunMapper.updateStatus(ArgumentMatchers.any())).thenReturn(0);

        WorkflowRunManagementApplicationService service = new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                mock(WorkflowDefinitionMapper.class),
                workflowNodeRunMapper,
                terminalOutbox,
                mock(WorkflowDagService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowNodeDispatchService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowRunResumeProgressor.class),
                jobMappers,
                null,
                null,
                mock(WorkflowNodeTerminalFinalizer.class));

        assertThatThrownBy(() -> service.cancel("tenant-A", 12L))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getCode()).isEqualTo(ResultCode.STATE_CONFLICT));
        verifyNoInteractions(terminalOutbox, jobTaskMapper);
    }

    @Test
    @DisplayName("工作流终止后协作取消异常或无关联子作业时仍保持已提交终态返回")
    void shouldReturnTerminated_whenCooperativeCancelThrowsOrNoChildren() {
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowNodeRunMapper workflowNodeRunMapper = mock(WorkflowNodeRunMapper.class);
        WorkflowTerminalOutboxService terminalOutbox = mock(WorkflowTerminalOutboxService.class);
        JobTaskMapper jobTaskMapper = mock(JobTaskMapper.class);
        OrchestratorJobMappers jobMappers = new OrchestratorJobMappers(null, null, jobTaskMapper, null, null);

        WorkflowRunEntity runWithChild = new WorkflowRunEntity();
        runWithChild.setId(13L);
        runWithChild.setTenantId("tenant-A");
        runWithChild.setRunStatus("RUNNING");
        runWithChild.setRelatedJobInstanceId(33L);

        WorkflowRunEntity runWithoutChild = new WorkflowRunEntity();
        runWithoutChild.setId(14L);
        runWithoutChild.setTenantId("tenant-A");
        runWithoutChild.setRunStatus("RUNNING");

        when(workflowRunMapper.selectById("tenant-A", 13L)).thenReturn(runWithChild);
        when(workflowRunMapper.selectById("tenant-A", 14L)).thenReturn(runWithoutChild);
        when(workflowRunMapper.updateStatus(ArgumentMatchers.any())).thenReturn(1);
        when(workflowNodeRunMapper.selectByWorkflowRunId(13L)).thenReturn(List.of());
        when(workflowNodeRunMapper.selectByWorkflowRunId(14L)).thenReturn(List.of());
        when(jobTaskMapper.requestCancelByInstance("tenant-A", 33L)).thenThrow(new IllegalStateException("transient"));

        WorkflowRunManagementApplicationService service = new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                mock(WorkflowDefinitionMapper.class),
                workflowNodeRunMapper,
                terminalOutbox,
                mock(WorkflowDagService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowNodeDispatchService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowRunResumeProgressor.class),
                jobMappers,
                null,
                null,
                mock(WorkflowNodeTerminalFinalizer.class));

        assertThat(service.cancel("tenant-A", 13L).status()).isEqualTo("TERMINATED");
        assertThat(service.cancel("tenant-A", 14L).status()).isEqualTo("TERMINATED");
        verify(jobTaskMapper).requestCancelByInstance("tenant-A", 33L);
    }

    @Test
    @DisplayName("无包装 Job Instance 的 Workflow 手动跳过后仍派发后继节点并持久化操作原因")
    void shouldAdvanceRootlessWorkflowAndPersistManualSkipReason() {
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowNodeRunMapper workflowNodeRunMapper = mock(WorkflowNodeRunMapper.class);
        WorkflowDagService dagService = mock(WorkflowDagService.class);
        WorkflowNodeDispatchService dispatchService = mock(WorkflowNodeDispatchService.class);
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(1L);
        run.setTenantId("tenant-A");
        run.setWorkflowDefinitionId(7L);
        run.setTraceId("trace-1");
        run.setBizDate(LocalDate.of(2026, 10, 22));
        run.setRunStatus("RUNNING");
        WorkflowNodeRunEntity failedNode = new WorkflowNodeRunEntity();
        failedNode.setId(2L);
        failedNode.setNodeCode("FAILED_NODE");
        failedNode.setNodeStatus("FAILED");
        failedNode.setJobInstanceId(43L);
        WorkflowDagService.DagNodeResolution nextNode = new WorkflowDagService.DagNodeResolution("NEXT", "JOB");
        when(workflowRunMapper.selectById("tenant-A", 1L)).thenReturn(run);
        when(workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCode(1L, "FAILED_NODE"))
                .thenReturn(failedNode);
        when(workflowNodeRunMapper.updateStatus(ArgumentMatchers.any())).thenReturn(1);
        when(dagService.resolveNextNodesForRun(run, "FAILED_NODE", true, null)).thenReturn(List.of(nextNode));
        when(dagService.isNodeReadyForRunDispatch(run, "NEXT", null)).thenReturn(true);
        JobExecutionLogMapper auditMapper = mock(JobExecutionLogMapper.class);
        AlertEventService alertService = mock(AlertEventService.class);

        WorkflowRunManagementApplicationService service = new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                mock(WorkflowDefinitionMapper.class),
                workflowNodeRunMapper,
                mock(WorkflowTerminalOutboxService.class),
                dagService,
                new StaticListableBeanFactory(Map.of("dispatchService", dispatchService))
                        .getBeanProvider(WorkflowNodeDispatchService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowRunResumeProgressor.class),
                mock(OrchestratorJobMappers.class),
                new StaticListableBeanFactory(Map.of("auditMapper", auditMapper))
                        .getBeanProvider(JobExecutionLogMapper.class),
                new StaticListableBeanFactory(Map.of("alertService", alertService))
                        .getBeanProvider(AlertEventService.class),
                mock(WorkflowNodeTerminalFinalizer.class));

        service.skipNode("tenant-A", 1L, "FAILED_NODE", "operator-1", "approved bypass");

        verify(dispatchService).dispatchNode(null, run, nextNode, null, "trace-1");
        ArgumentCaptor<UpdateNodeRunStatusParam> update = ArgumentCaptor.forClass(UpdateNodeRunStatusParam.class);
        verify(workflowNodeRunMapper).updateStatus(update.capture());
        assertThat(update.getValue().getSkipReasonCode()).isEqualTo("OPERATOR_SKIPPED");
        assertThat(update.getValue().getSkipReason()).isEqualTo("approved bypass");

        ArgumentCaptor<AlertEmitCommand> emittedAlert = ArgumentCaptor.forClass(AlertEmitCommand.class);
        verify(alertService).emit(emittedAlert.capture());
        Map<String, Object> alertDetail =
                JsonUtils.fromJson(emittedAlert.getValue().detailJson(), new TypeReference<>() {});
        assertThat(alertDetail)
                .containsEntry("workflowRunId", 1)
                .containsEntry("workflowDefinitionId", 7)
                .containsEntry("nodeCode", "FAILED_NODE")
                .containsEntry("nodeRunId", 2)
                .containsEntry("jobInstanceId", "43")
                .containsEntry("bizDate", "2026-10-22");
        assertThat(emittedAlert.getValue().traceId()).isEqualTo("trace-1");

        ArgumentCaptor<JobExecutionLogEntity> auditEntry = ArgumentCaptor.forClass(JobExecutionLogEntity.class);
        verify(auditMapper).insert(auditEntry.capture());
        assertThat(auditEntry.getValue().getTraceId()).isEqualTo("trace-1");
        assertThat(auditEntry.getValue().getJobInstanceId()).isEqualTo(43L);
    }

    @Test
    @DisplayName("节点 CAS 已失效时拒绝手动 skip，且不推进后继")
    void shouldRejectManualSkip_whenFailedNodeWasChangedConcurrently() {
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowNodeRunMapper workflowNodeRunMapper = mock(WorkflowNodeRunMapper.class);
        WorkflowDagService dagService = mock(WorkflowDagService.class);
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(1L);
        run.setTenantId("tenant-A");
        run.setWorkflowDefinitionId(7L);
        run.setRunStatus("RUNNING");
        WorkflowNodeRunEntity failedNode = new WorkflowNodeRunEntity();
        failedNode.setId(2L);
        failedNode.setNodeCode("FAILED_NODE");
        failedNode.setNodeStatus("FAILED");
        when(workflowRunMapper.selectById("tenant-A", 1L)).thenReturn(run);
        when(workflowNodeRunMapper.selectLatestByWorkflowRunIdAndNodeCode(1L, "FAILED_NODE"))
                .thenReturn(failedNode);
        when(workflowNodeRunMapper.updateStatus(ArgumentMatchers.any())).thenReturn(0);

        WorkflowRunManagementApplicationService service = new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                mock(WorkflowDefinitionMapper.class),
                workflowNodeRunMapper,
                mock(WorkflowTerminalOutboxService.class),
                dagService,
                new StaticListableBeanFactory().getBeanProvider(WorkflowNodeDispatchService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowRunResumeProgressor.class),
                mock(OrchestratorJobMappers.class),
                null,
                null,
                mock(WorkflowNodeTerminalFinalizer.class));

        assertThatThrownBy(() -> service.skipNode("tenant-A", 1L, "FAILED_NODE", "operator-1", "approved bypass"))
                .isInstanceOf(BizException.class)
                .satisfies(error -> assertThat(((BizException) error).getCode()).isEqualTo(ResultCode.STATE_CONFLICT));
        verifyNoInteractions(dagService);
    }

    @Test
    @DisplayName("PAUSED 多 END 不合规快照恢复前被拒，保持 PAUSED、零占槽且零派发")
    void shouldRejectPausedMultiEndResume_beforeAcquiringSlotOrProgressing() {
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowDefinitionMapper definitionMapper = mock(WorkflowDefinitionMapper.class);
        WorkflowRunResumeProgressor resumeProgressor = mock(WorkflowRunResumeProgressor.class);
        WorkflowGraphValidator graphValidator = new WorkflowGraphValidator(
                mock(WorkflowNodeMapper.class),
                mock(WorkflowEdgeMapper.class),
                mock(JobDefinitionMapper.class),
                new WorkflowWaitSensorSpecValidator(new SensorProperties()));

        WorkflowRunEntity pausedRun = new WorkflowRunEntity();
        pausedRun.setId(99L);
        pausedRun.setTenantId("tenant-A");
        pausedRun.setWorkflowDefinitionId(10L);
        pausedRun.setWorkflowVersionSnapshot(1);
        pausedRun.setRunStatus("PAUSED");
        pausedRun.setExecutionSnapshot("""
                {"schemaVersion":2,"workflowDefinitionId":10,"workflowVersion":1,\
                "nodes":[{"tenantId":"tenant-A","workflowDefinitionId":10,"nodeCode":"START","nodeType":"START","enabled":true},\
                {"tenantId":"tenant-A","workflowDefinitionId":10,"nodeCode":"END_1","nodeType":"END","enabled":true},\
                {"tenantId":"tenant-A","workflowDefinitionId":10,"nodeCode":"END_2","nodeType":"END","enabled":true}],\
                "edges":[]}
                """);
        when(workflowRunMapper.selectById("tenant-A", 99L)).thenReturn(pausedRun);

        WorkflowRunManagementApplicationService service = new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                definitionMapper,
                mock(WorkflowNodeRunMapper.class),
                mock(WorkflowTerminalOutboxService.class),
                mock(WorkflowDagService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowNodeDispatchService.class),
                new StaticListableBeanFactory(Map.of("resumeProgressor", resumeProgressor))
                        .getBeanProvider(WorkflowRunResumeProgressor.class),
                mock(OrchestratorJobMappers.class),
                null,
                null,
                mock(WorkflowNodeTerminalFinalizer.class),
                graphValidator);

        assertThatThrownBy(() -> service.resume("tenant-A", 99L))
                .isInstanceOf(BizException.class)
                .hasMessage("error.workflow.definition_invalid");
        assertThat(pausedRun.getRunStatus()).isEqualTo("PAUSED");
        verify(definitionMapper, never()).lockMaxActiveRunsPerBizDate(ArgumentMatchers.any(), ArgumentMatchers.any());
        verify(workflowRunMapper, never()).resumeIntoFreeSlot(ArgumentMatchers.any());
        verifyNoInteractions(resumeProgressor);
    }

    @Test
    @DisplayName("FAILED 多 END 不合规快照手动 skip 前被拒，不修改节点状态也不推进下游")
    void shouldRejectMultiEndManualSkip_beforeUpdatingNodeStatus() {
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowNodeRunMapper nodeRunMapper = mock(WorkflowNodeRunMapper.class);
        WorkflowDagService dagService = mock(WorkflowDagService.class);
        WorkflowGraphValidator graphValidator = new WorkflowGraphValidator(
                mock(WorkflowNodeMapper.class),
                mock(WorkflowEdgeMapper.class),
                mock(JobDefinitionMapper.class),
                new WorkflowWaitSensorSpecValidator(new SensorProperties()));

        WorkflowRunEntity failedRun = new WorkflowRunEntity();
        failedRun.setId(100L);
        failedRun.setTenantId("tenant-A");
        failedRun.setWorkflowDefinitionId(10L);
        failedRun.setWorkflowVersionSnapshot(1);
        failedRun.setRunStatus("FAILED");
        failedRun.setExecutionSnapshot("""
                {"schemaVersion":2,"workflowDefinitionId":10,"workflowVersion":1,\
                "nodes":[{"tenantId":"tenant-A","workflowDefinitionId":10,"nodeCode":"START","nodeType":"START","enabled":true},\
                {"tenantId":"tenant-A","workflowDefinitionId":10,"nodeCode":"END_1","nodeType":"END","enabled":true},\
                {"tenantId":"tenant-A","workflowDefinitionId":10,"nodeCode":"END_2","nodeType":"END","enabled":true}],\
                "edges":[]}
                """);
        WorkflowNodeRunEntity failedNode = new WorkflowNodeRunEntity();
        failedNode.setId(200L);
        failedNode.setNodeCode("JOB_1");
        failedNode.setNodeStatus("FAILED");
        when(workflowRunMapper.selectById("tenant-A", 100L)).thenReturn(failedRun);
        when(nodeRunMapper.selectLatestByWorkflowRunIdAndNodeCode(100L, "JOB_1"))
                .thenReturn(failedNode);

        WorkflowRunManagementApplicationService service = new WorkflowRunManagementApplicationService(
                workflowRunMapper,
                mock(WorkflowDefinitionMapper.class),
                nodeRunMapper,
                mock(WorkflowTerminalOutboxService.class),
                dagService,
                new StaticListableBeanFactory().getBeanProvider(WorkflowNodeDispatchService.class),
                new StaticListableBeanFactory().getBeanProvider(WorkflowRunResumeProgressor.class),
                mock(OrchestratorJobMappers.class),
                null,
                null,
                mock(WorkflowNodeTerminalFinalizer.class),
                graphValidator);

        assertThatThrownBy(() -> service.skipNode("tenant-A", 100L, "JOB_1", "ops", "bypass"))
                .isInstanceOf(BizException.class)
                .hasMessage("error.workflow.definition_invalid");
        verify(nodeRunMapper, never()).updateStatus(ArgumentMatchers.any());
        verifyNoInteractions(dagService);
    }
}
