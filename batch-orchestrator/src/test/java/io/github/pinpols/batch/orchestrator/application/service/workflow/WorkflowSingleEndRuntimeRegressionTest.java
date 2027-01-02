package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.enums.ReplayOperationStatus;
import io.github.pinpols.batch.common.enums.TriggerRequestStatus;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.enums.WorkflowEdgeType;
import io.github.pinpols.batch.common.enums.WorkflowNodeRunStatus;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.enums.WorkflowRunStatus;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.persistence.entity.TriggerRequestEntity;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.service.SecretPayloadProtector;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.application.engine.CountContinuityOutboxService;
import io.github.pinpols.batch.orchestrator.application.engine.TaskDispatchOutboxService;
import io.github.pinpols.batch.orchestrator.application.engine.WorkflowTerminalOutboxService;
import io.github.pinpols.batch.orchestrator.application.plan.SchedulePlanBuilder;
import io.github.pinpols.batch.orchestrator.application.scheduler.ResourceScheduler;
import io.github.pinpols.batch.orchestrator.application.service.batchday.ExternalEventExpectationService;
import io.github.pinpols.batch.orchestrator.application.service.governance.RelatedFileReferenceValidator;
import io.github.pinpols.batch.orchestrator.application.service.replay.WorkflowRunReplaySnapshotResolver;
import io.github.pinpols.batch.orchestrator.application.service.task.ChildJobLaunchSupport;
import io.github.pinpols.batch.orchestrator.application.service.task.OrchestratorJobMappers;
import io.github.pinpols.batch.orchestrator.application.service.task.PartitionLifecycleService;
import io.github.pinpols.batch.orchestrator.application.service.task.TaskCreationService;
import io.github.pinpols.batch.orchestrator.application.service.task.WorkflowRunResumeProgressor;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowDagService.DagNodeResolution;
import io.github.pinpols.batch.orchestrator.config.SensorProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.ReplayOperationEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeRunEntity;
import io.github.pinpols.batch.orchestrator.domain.param.UpdateNodeRunStatusParam;
import io.github.pinpols.batch.orchestrator.domain.param.UpdateWorkflowRunStatusParam;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;
import io.github.pinpols.batch.orchestrator.domain.view.WorkflowDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorConfigCacheService;
import io.github.pinpols.batch.orchestrator.mapper.BatchDayInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobDependencyWaitingLaunchMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobPartitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobStepInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobTaskMapper;
import io.github.pinpols.batch.orchestrator.mapper.ReplayOperationMapper;
import io.github.pinpols.batch.orchestrator.mapper.TriggerRequestMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowDefinitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeRunMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;
import io.github.pinpols.batch.orchestrator.observability.LaunchPhaseMetrics;
import io.github.pinpols.batch.orchestrator.service.LaunchParamResolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("WF-END-03/04 单入口单出口与显式网关运行期回归")
class WorkflowSingleEndRuntimeRegressionTest {

    private static final String TENANT = "tenant-wf-end";
    private static final Long DEF_ID = 500L;
    private static final Long RUN_ID = 9001L;
    private static final LocalDate BIZ_DATE = LocalDate.of(2027, 1, 2);

    @Test
    @DisplayName("小写自定义 start/end 节点编码端到端推进并终结为 SUCCESS")
    void shouldRunCustomLowercaseStartAndEndToSuccess() {
        List<WorkflowNodeEntity> nodes = List.of(
                node("start", WorkflowNodeType.START, null, null),
                node("step_a", WorkflowNodeType.JOB, "JOB_A", null),
                node("end", WorkflowNodeType.END, null, null));
        List<WorkflowEdgeEntity> edges = List.of(
                edge("start", "step_a", WorkflowEdgeType.SUCCESS, null),
                edge("step_a", "end", WorkflowEdgeType.SUCCESS, null));

        RuntimeHarness harness = new RuntimeHarness(nodes, edges);
        List<DagNodeResolution> initial = harness.dagService.resolveInitialNodes(nodes, edges, "{}");
        assertThat(initial).containsExactly(new DagNodeResolution("step_a", WorkflowNodeType.JOB.code()));

        harness.seedStartNode("start", "{}");
        harness.dispatch("step_a", WorkflowNodeType.JOB, "{}");
        assertThat(harness.dispatchedJobs).containsExactly("step_a");
        assertThat(harness.run.getRunStatus()).isEqualTo(WorkflowRunStatus.RUNNING.code());

        harness.completeJobAndAdvance("step_a", true, "{}");

        assertThat(harness.statusOf("start")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(harness.statusOf("step_a")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(harness.statusOf("end")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(harness.run.getRunStatus()).isEqualTo(WorkflowRunStatus.SUCCESS.code());
        verify(harness.terminalOutbox, times(1)).writeTerminalEvent(any(), anyString(), any());
    }

    @Test
    @DisplayName("GATEWAY 处 PAUSE -> RESUME 保留 sourcePayloadProtected 并正确求值下游 CONDITION")
    void shouldPreserveSourcePayloadOnGatewayPauseResumeAndEvaluateDownstreamCondition() {
        List<WorkflowNodeEntity> nodes = List.of(
                node("START", WorkflowNodeType.START, null, null),
                node("ROUTER", WorkflowNodeType.GATEWAY, null, null),
                node("HIGH_JOB", WorkflowNodeType.JOB, "JOB_HIGH", null),
                node("LOW_JOB", WorkflowNodeType.JOB, "JOB_LOW", null),
                node("JOIN", WorkflowNodeType.GATEWAY, null, "{\"joinMode\":\"ANY\"}"),
                node("END", WorkflowNodeType.END, null, null));
        List<WorkflowEdgeEntity> edges = List.of(
                edge("START", "ROUTER", WorkflowEdgeType.SUCCESS, null),
                edge("ROUTER", "HIGH_JOB", WorkflowEdgeType.CONDITION, "amount >= 10000"),
                edge("ROUTER", "LOW_JOB", WorkflowEdgeType.CONDITION, "amount < 10000"),
                edge("HIGH_JOB", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("LOW_JOB", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("JOIN", "END", WorkflowEdgeType.SUCCESS, null));

        RuntimeHarness harness = new RuntimeHarness(nodes, edges);
        String payload = "{\"amount\":15000}";
        harness.seedStartNode("START", payload);

        // 模拟 ROUTER 网关完成时把 sourcePayloadProtected 落库，但在派发下游前工作流进入 PAUSED
        harness.pauseBeforeNextJobDispatch = true;
        harness.dispatch("ROUTER", WorkflowNodeType.GATEWAY, payload);

        WorkflowNodeRunEntity routerRun = harness.latestNodeRun("ROUTER");
        assertThat(routerRun).isNotNull();
        assertThat(routerRun.getNodeStatus()).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(routerRun.getSourcePayloadProtected()).isEqualTo("ENC:" + payload);
        assertThat(harness.dispatchedJobs).isEmpty();

        // 恢复运行：WorkflowRunResumeProgressor 从 ROUTER 还原 sourcePayload，命中 HIGH_JOB
        harness.run.setRunStatus(WorkflowRunStatus.RUNNING.code());
        harness.resumeProgressor.resume(TENANT, RUN_ID);

        assertThat(harness.dispatchedJobs).containsExactly("HIGH_JOB");
        assertThat(harness.statusOf("LOW_JOB")).isEqualTo(WorkflowNodeRunStatus.SKIPPED.code());
    }

    @ParameterizedTest
    @CsvSource({
        "'{\"amount\":9999}', LOW_JOB, HIGH_JOB",
        "'{\"amount\":10000}', HIGH_JOB, LOW_JOB",
        "'{\"amount\":25000}', HIGH_JOB, LOW_JOB"
    })
    @DisplayName("conditionalBranch 在 < 10000、= 10000、> 10000 时路由正确且经 ANY 网关收尾")
    void shouldRouteConditionalBranchForNumericValues(String payload, String expectedRan, String expectedSkipped) {
        RuntimeHarness harness = conditionalBranchHarness();
        harness.seedStartNode("START", payload);

        harness.dispatch("ROUTER", WorkflowNodeType.GATEWAY, payload);

        assertThat(harness.dispatchedJobs).containsExactly(expectedRan);
        assertThat(harness.statusOf(expectedSkipped)).isEqualTo(WorkflowNodeRunStatus.SKIPPED.code());

        harness.completeJobAndAdvance(expectedRan, true, payload);

        assertThat(harness.statusOf("JOIN")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(harness.statusOf("END")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(harness.run.getRunStatus()).isEqualTo(WorkflowRunStatus.SUCCESS.code());
    }

    @ParameterizedTest
    @CsvSource({"'{}'", "'{\"amount\":null}'"})
    @DisplayName("conditionalBranch 缺少或为 null 的 amount 时两分支与 JOIN 均级联 SKIPPED，工作流正常终结")
    void shouldSkipBothConditionalBranchesWhenAmountMissingOrNull(String payload) {
        RuntimeHarness harness = conditionalBranchHarness();
        harness.seedStartNode("START", payload);

        harness.dispatch("ROUTER", WorkflowNodeType.GATEWAY, payload);

        assertThat(harness.dispatchedJobs).isEmpty();
        assertThat(harness.statusOf("HIGH_JOB")).isEqualTo(WorkflowNodeRunStatus.SKIPPED.code());
        assertThat(harness.statusOf("LOW_JOB")).isEqualTo(WorkflowNodeRunStatus.SKIPPED.code());
        assertThat(harness.statusOf("JOIN")).isEqualTo(WorkflowNodeRunStatus.SKIPPED.code());
        assertThat(harness.latestNodeRun("END")).isNull();
        assertThat(harness.run.getRunStatus()).isEqualTo(WorkflowRunStatus.SUCCESS.code());
    }

    @Test
    @DisplayName("failureCompensation: 主成功跳过补偿；主败备成终态仍为 FAILED；主备双败 ANY 网关级联 SKIPPED")
    void shouldEnforceFailureCompensationSemanticsAcrossAllThreeOutcomes() {
        // 1) 主成功
        RuntimeHarness mainSuccess = failureCompensationHarness();
        mainSuccess.seedStartNode("START", "{}");
        mainSuccess.dispatch("MAIN_JOB", WorkflowNodeType.JOB, "{}");
        mainSuccess.completeJobAndAdvance("MAIN_JOB", true, "{}");

        assertThat(mainSuccess.statusOf("FALLBACK_JOB")).isEqualTo(WorkflowNodeRunStatus.SKIPPED.code());
        assertThat(mainSuccess.statusOf("JOIN")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(mainSuccess.statusOf("END")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(mainSuccess.run.getRunStatus()).isEqualTo(WorkflowRunStatus.SUCCESS.code());

        // 2) 主败备成：补偿成功经 JOIN(ANY) 达 END，但整条 WorkflowRun 终态保持 FAILED
        RuntimeHarness mainFailCompSuccess = failureCompensationHarness();
        mainFailCompSuccess.seedStartNode("START", "{}");
        mainFailCompSuccess.dispatch("MAIN_JOB", WorkflowNodeType.JOB, "{}");
        mainFailCompSuccess.completeJobAndAdvance("MAIN_JOB", false, "{}");

        assertThat(mainFailCompSuccess.dispatchedJobs).containsExactly("MAIN_JOB", "FALLBACK_JOB");
        assertThat(mainFailCompSuccess.run.getRunStatus()).isEqualTo(WorkflowRunStatus.RUNNING.code());

        mainFailCompSuccess.completeJobAndAdvance("FALLBACK_JOB", true, "{}");

        assertThat(mainFailCompSuccess.statusOf("JOIN")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(mainFailCompSuccess.statusOf("END")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(mainFailCompSuccess.run.getRunStatus()).isEqualTo(WorkflowRunStatus.FAILED.code());

        // 3) 主备双败：两条 SUCCESS 入边均不命中，JOIN(ANY) 级联 SKIPPED，不误触发 END
        RuntimeHarness dualFail = failureCompensationHarness();
        dualFail.seedStartNode("START", "{}");
        dualFail.dispatch("MAIN_JOB", WorkflowNodeType.JOB, "{}");
        dualFail.completeJobAndAdvance("MAIN_JOB", false, "{}");
        dualFail.completeJobAndAdvance("FALLBACK_JOB", false, "{}");

        assertThat(dualFail.statusOf("JOIN")).isEqualTo(WorkflowNodeRunStatus.SKIPPED.code());
        assertThat(dualFail.latestNodeRun("END")).isNull();
        assertThat(dualFail.run.getRunStatus()).isEqualTo(WorkflowRunStatus.FAILED.code());
    }

    @Test
    @DisplayName("ANY 与 N_OF 快慢并行分支：快分支先行放行下游，慢分支结束前保持 RUNNING 且终态事件仅写一次")
    void shouldWaitForSlowBranchBeforeFinalizingAnyAndNOfParallelJoins() {
        // ANY 并行
        List<WorkflowNodeEntity> anyNodes = List.of(
                node("START", WorkflowNodeType.START, null, null),
                node("FORK", WorkflowNodeType.GATEWAY, null, null),
                node("FAST", WorkflowNodeType.JOB, "JOB_FAST", null),
                node("SLOW", WorkflowNodeType.JOB, "JOB_SLOW", null),
                node("JOIN", WorkflowNodeType.GATEWAY, null, "{\"joinMode\":\"ANY\"}"),
                node("END", WorkflowNodeType.END, null, null));
        List<WorkflowEdgeEntity> anyEdges = List.of(
                edge("START", "FORK", WorkflowEdgeType.SUCCESS, null),
                edge("FORK", "FAST", WorkflowEdgeType.SUCCESS, null),
                edge("FORK", "SLOW", WorkflowEdgeType.SUCCESS, null),
                edge("FAST", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("SLOW", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("JOIN", "END", WorkflowEdgeType.SUCCESS, null));

        RuntimeHarness anyHarness = new RuntimeHarness(anyNodes, anyEdges);
        anyHarness.seedStartNode("START", "{}");
        anyHarness.dispatch("FORK", WorkflowNodeType.GATEWAY, "{}");
        assertThat(anyHarness.dispatchedJobs).containsExactly("FAST", "SLOW");

        anyHarness.completeJobAndAdvance("FAST", true, "{}");
        assertThat(anyHarness.statusOf("JOIN")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(anyHarness.statusOf("END")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(anyHarness.run.getRunStatus()).isEqualTo(WorkflowRunStatus.RUNNING.code());
        verify(anyHarness.terminalOutbox, never()).writeTerminalEvent(any(), anyString(), any());

        anyHarness.completeJobAndAdvance("SLOW", true, "{}");
        assertThat(anyHarness.run.getRunStatus()).isEqualTo(WorkflowRunStatus.SUCCESS.code());
        verify(anyHarness.terminalOutbox, times(1)).writeTerminalEvent(any(), anyString(), any());

        // N_OF (2 of 3) 并行
        List<WorkflowNodeEntity> nOfNodes = List.of(
                node("START", WorkflowNodeType.START, null, null),
                node("FORK", WorkflowNodeType.GATEWAY, null, null),
                node("B1", WorkflowNodeType.JOB, "JOB_B1", null),
                node("B2", WorkflowNodeType.JOB, "JOB_B2", null),
                node("B3", WorkflowNodeType.JOB, "JOB_B3", null),
                node("JOIN", WorkflowNodeType.GATEWAY, null, "{\"joinMode\":\"N_OF\",\"joinThreshold\":2}"),
                node("SUMMARY", WorkflowNodeType.JOB, "JOB_SUMMARY", null),
                node("END", WorkflowNodeType.END, null, null));
        List<WorkflowEdgeEntity> nOfEdges = List.of(
                edge("START", "FORK", WorkflowEdgeType.SUCCESS, null),
                edge("FORK", "B1", WorkflowEdgeType.SUCCESS, null),
                edge("FORK", "B2", WorkflowEdgeType.SUCCESS, null),
                edge("FORK", "B3", WorkflowEdgeType.SUCCESS, null),
                edge("B1", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("B2", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("B3", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("JOIN", "SUMMARY", WorkflowEdgeType.SUCCESS, null),
                edge("SUMMARY", "END", WorkflowEdgeType.SUCCESS, null));

        RuntimeHarness nOfHarness = new RuntimeHarness(nOfNodes, nOfEdges);
        nOfHarness.seedStartNode("START", "{}");
        nOfHarness.dispatch("FORK", WorkflowNodeType.GATEWAY, "{}");
        assertThat(nOfHarness.dispatchedJobs).containsExactly("B1", "B2", "B3");

        nOfHarness.completeJobAndAdvance("B1", true, "{}");
        assertThat(nOfHarness.dispatchedJobs).doesNotContain("SUMMARY");

        nOfHarness.completeJobAndAdvance("B2", true, "{}");
        assertThat(nOfHarness.dispatchedJobs).contains("SUMMARY");

        nOfHarness.completeJobAndAdvance("SUMMARY", true, "{}");
        assertThat(nOfHarness.statusOf("END")).isEqualTo(WorkflowNodeRunStatus.SUCCESS.code());
        assertThat(nOfHarness.run.getRunStatus()).isEqualTo(WorkflowRunStatus.RUNNING.code());

        nOfHarness.completeJobAndAdvance("B3", true, "{}");
        assertThat(nOfHarness.run.getRunStatus()).isEqualTo(WorkflowRunStatus.SUCCESS.code());
        assertThat(nOfHarness.dispatchedJobs.stream().filter("SUMMARY"::equals).count())
                .isEqualTo(1L);
        verify(nOfHarness.terminalOutbox, times(1)).writeTerminalEvent(any(), anyString(), any());
    }

    @Test
    @DisplayName("重跑不合规的历史多 END 冻结快照被准入拒绝，零运行写入且零节点派发")
    void shouldRejectLegacyMultiEndFrozenSnapshotOnRerun() {
        List<WorkflowNodeEntity> multiEndNodes = List.of(
                node("START", WorkflowNodeType.START, null, null),
                node("FORK", WorkflowNodeType.GATEWAY, null, null),
                node("JOB_A", WorkflowNodeType.JOB, "JOB_A", null),
                node("JOB_B", WorkflowNodeType.JOB, "JOB_B", null),
                node("END_A", WorkflowNodeType.END, null, null),
                node("END_B", WorkflowNodeType.END, null, null));
        List<WorkflowEdgeEntity> multiEndEdges = List.of(
                edge("START", "FORK", WorkflowEdgeType.SUCCESS, null),
                edge("FORK", "JOB_A", WorkflowEdgeType.SUCCESS, null),
                edge("FORK", "JOB_B", WorkflowEdgeType.SUCCESS, null),
                edge("JOB_A", "END_A", WorkflowEdgeType.SUCCESS, null),
                edge("JOB_B", "END_B", WorkflowEdgeType.SUCCESS, null));

        String legacyMultiEndSnapshotJson = JsonUtils.toJson(Map.of(
                "schemaVersion",
                2,
                "workflowDefinitionId",
                DEF_ID,
                "workflowVersion",
                1,
                "workflowCalendarCode",
                "CAL",
                "nodes",
                multiEndNodes,
                "edges",
                multiEndEdges,
                "jobDefinitions",
                Map.of("JOB_A", frozenJob("JOB_A"), "JOB_B", frozenJob("JOB_B")),
                "initialNodes",
                List.of(Map.of("nodeCode", "FORK", "nodeType", "GATEWAY"))));

        TriggerRequestMapper triggerRequests = mock(TriggerRequestMapper.class);
        WorkflowDefinitionMapper workflowDefinitions = mock(WorkflowDefinitionMapper.class);
        WorkflowRunMapper workflowRuns = mock(WorkflowRunMapper.class);
        ReplayOperationMapper replayOperations = mock(ReplayOperationMapper.class);
        WorkflowRunReplaySnapshotResolver replaySnapshotResolver = mock(WorkflowRunReplaySnapshotResolver.class);
        WorkflowNodeDispatchService nodeDispatch = mock(WorkflowNodeDispatchService.class);
        WorkflowGraphValidator realGraphValidator = new WorkflowGraphValidator(
                mock(WorkflowNodeMapper.class),
                mock(WorkflowEdgeMapper.class),
                mock(JobDefinitionMapper.class),
                new WorkflowWaitSensorSpecValidator(new SensorProperties()));

        DefaultWorkflowRunLaunchService launchService = new DefaultWorkflowRunLaunchService(
                triggerRequests,
                workflowDefinitions,
                workflowRuns,
                replayOperations,
                replaySnapshotResolver,
                mock(JobInstanceMapper.class),
                mock(LaunchParamResolver.class),
                mock(WorkflowNodeRunMapper.class),
                mock(WorkflowNodeMapper.class),
                mock(WorkflowEdgeMapper.class),
                realGraphValidator,
                mock(WorkflowDagService.class),
                nodeDispatch,
                mock(OrchestratorConfigCacheService.class),
                mock(RerunJobDefinitionResolver.class),
                noOpTransactions(),
                mock(WorkflowLaunchWaitService.class),
                mock(ExternalEventExpectationService.class),
                mock(RelatedFileReferenceValidator.class),
                mock(SecretPayloadProtector.class),
                mock(WorkflowNodeTerminalFinalizer.class),
                new LaunchPhaseMetrics(new SimpleMeterRegistry()));

        String reqId = "rerun-multi-end-01";
        TriggerRequestEntity accepted = new TriggerRequestEntity();
        accepted.setId(88L);
        accepted.setTenantId(TENANT);
        accepted.setRequestId(reqId);
        accepted.setTriggerType(TriggerType.RERUN.code());
        accepted.setWorkflowDefinitionId(DEF_ID);
        accepted.setBizDate(BIZ_DATE);
        accepted.setRequestStatus(TriggerRequestStatus.ACCEPTED.code());
        accepted.setDryRun(false);
        accepted.setTraceId("trace-rerun");

        ReplayOperationEntity operation = ReplayOperationEntity.builder()
                .id(77L)
                .tenantId(TENANT)
                .operationType("WORKFLOW_RUN")
                .status(ReplayOperationStatus.RUNNING.code())
                .scope("FULL_WORKFLOW")
                .executionMode("REPLAY")
                .targetRequestId(reqId)
                .sourceWorkflowRunId(66L)
                .approvedBy("ops")
                .build();

        WorkflowRunReplaySnapshotResolver.Snapshot replaySnapshot = new WorkflowRunReplaySnapshotResolver.Snapshot(
                TENANT, DEF_ID, 1, "CAL", BIZ_DATE, null, null, false, null, Map.of(), legacyMultiEndSnapshotJson);

        when(triggerRequests.selectByTenantAndRequestId(TENANT, reqId)).thenReturn(accepted);
        when(triggerRequests.selectByTenantAndRequestIdForUpdateNoWait(TENANT, reqId))
                .thenReturn(accepted);
        when(triggerRequests.selectByTenantAndRequestIdForUpdate(TENANT, reqId)).thenReturn(accepted);
        when(replayOperations.selectByTargetRequest(TENANT, reqId)).thenReturn(operation);
        when(replaySnapshotResolver.resolve(operation, reqId)).thenReturn(replaySnapshot);

        LaunchRequest request = LaunchRequest.builder()
                .tenantId(TENANT)
                .workflowDefinitionId(DEF_ID)
                .bizDate(BIZ_DATE)
                .triggerType(TriggerType.RERUN)
                .requestId(reqId)
                .traceId("trace-rerun")
                .params(Map.of())
                .dryRun(false)
                .build();

        assertThatThrownBy(() -> launchService.launch(request))
                .isInstanceOf(BizException.class)
                .hasMessage("error.workflow.definition_invalid");

        verify(workflowRuns, never()).insertIfActiveSlotFree(any());
        verify(nodeDispatch, never()).dispatchNode(any(), any(), any(), any(), any());
    }

    private RuntimeHarness conditionalBranchHarness() {
        List<WorkflowNodeEntity> nodes = List.of(
                node("START", WorkflowNodeType.START, null, null),
                node("ROUTER", WorkflowNodeType.GATEWAY, null, null),
                node("HIGH_JOB", WorkflowNodeType.JOB, "JOB_HIGH", null),
                node("LOW_JOB", WorkflowNodeType.JOB, "JOB_LOW", null),
                node("JOIN", WorkflowNodeType.GATEWAY, null, "{\"joinMode\":\"ANY\"}"),
                node("END", WorkflowNodeType.END, null, null));
        List<WorkflowEdgeEntity> edges = List.of(
                edge("START", "ROUTER", WorkflowEdgeType.SUCCESS, null),
                edge("ROUTER", "HIGH_JOB", WorkflowEdgeType.CONDITION, "amount >= 10000"),
                edge("ROUTER", "LOW_JOB", WorkflowEdgeType.CONDITION, "amount < 10000"),
                edge("HIGH_JOB", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("LOW_JOB", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("JOIN", "END", WorkflowEdgeType.SUCCESS, null));
        return new RuntimeHarness(nodes, edges);
    }

    private RuntimeHarness failureCompensationHarness() {
        List<WorkflowNodeEntity> nodes = List.of(
                node("START", WorkflowNodeType.START, null, null),
                node("MAIN_JOB", WorkflowNodeType.JOB, "JOB_MAIN", null),
                node("FALLBACK_JOB", WorkflowNodeType.JOB, "JOB_FALLBACK", null),
                node("JOIN", WorkflowNodeType.GATEWAY, null, "{\"joinMode\":\"ANY\"}"),
                node("END", WorkflowNodeType.END, null, null));
        List<WorkflowEdgeEntity> edges = List.of(
                edge("START", "MAIN_JOB", WorkflowEdgeType.SUCCESS, null),
                edge("MAIN_JOB", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("MAIN_JOB", "FALLBACK_JOB", WorkflowEdgeType.FAILURE, null),
                edge("FALLBACK_JOB", "JOIN", WorkflowEdgeType.SUCCESS, null),
                edge("JOIN", "END", WorkflowEdgeType.SUCCESS, null));
        return new RuntimeHarness(nodes, edges);
    }

    private static WorkflowNodeEntity node(String code, WorkflowNodeType type, String jobCode, String nodeParams) {
        WorkflowNodeEntity entity = new WorkflowNodeEntity();
        entity.setTenantId(TENANT);
        entity.setWorkflowDefinitionId(DEF_ID);
        entity.setNodeCode(code);
        entity.setNodeType(type.code());
        entity.setRelatedJobCode(jobCode);
        entity.setNodeParams(nodeParams);
        entity.setEnabled(true);
        return entity;
    }

    private static WorkflowEdgeEntity edge(String from, String to, WorkflowEdgeType type, String conditionExpr) {
        WorkflowEdgeEntity entity = new WorkflowEdgeEntity();
        entity.setTenantId(TENANT);
        entity.setWorkflowDefinitionId(DEF_ID);
        entity.setFromNodeCode(from);
        entity.setToNodeCode(to);
        entity.setEdgeType(type.code());
        entity.setConditionExpr(conditionExpr);
        entity.setEnabled(true);
        return entity;
    }

    private static Map<String, Object> frozenJob(String jobCode) {
        JobDefinitionView job = JobDefinitionView.builder()
                .id(100L + Math.abs(jobCode.hashCode() % 1000))
                .tenantId(TENANT)
                .jobCode(jobCode)
                .jobName(jobCode)
                .jobType("COMPUTE")
                .version(1)
                .enabled(true)
                .build();
        return JobExecutionSnapshotSupport.freezeJobDefinitionEntry(job);
    }

    private static PlatformTransactionManager noOpTransactions() {
        return new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {}

            @Override
            public void rollback(TransactionStatus status) {}
        };
    }

    /** 内存驱动的真实运行期协作者组合，覆盖 DAG 解析、条件求值、网关/终点派发、恢复推进与终态聚合。 */
    private static final class RuntimeHarness {
        final WorkflowRunEntity run;
        final Map<Long, WorkflowNodeRunEntity> nodeRunsById = new LinkedHashMap<>();
        final List<String> dispatchedJobs = new ArrayList<>();
        final AtomicLong idSeq = new AtomicLong(1000L);
        final WorkflowTerminalOutboxService terminalOutbox = mock(WorkflowTerminalOutboxService.class);
        final DefaultWorkflowDagService dagService;
        final WorkflowNodeTerminalFinalizer terminalFinalizer;
        final DefaultWorkflowNodeDispatchService dispatchService;
        final WorkflowRunResumeProgressor resumeProgressor;
        boolean pauseBeforeNextJobDispatch;

        RuntimeHarness(List<WorkflowNodeEntity> nodes, List<WorkflowEdgeEntity> edges) {
            Map<String, Object> jobDefs = new LinkedHashMap<>();
            for (WorkflowNodeEntity n : nodes) {
                if (WorkflowNodeType.JOB.code().equals(n.getNodeType())) {
                    jobDefs.put(n.getNodeCode(), frozenJob(n.getRelatedJobCode()));
                }
            }
            this.run = new WorkflowRunEntity();
            this.run.setId(RUN_ID);
            this.run.setTenantId(TENANT);
            this.run.setWorkflowDefinitionId(DEF_ID);
            this.run.setWorkflowVersionSnapshot(1);
            this.run.setBizDate(BIZ_DATE);
            this.run.setRunStatus(WorkflowRunStatus.RUNNING.code());
            this.run.setTraceId("trace-wf-end");
            this.run.setExecutionSnapshot(JsonUtils.toJson(Map.of(
                    "schemaVersion", 2,
                    "workflowDefinitionId", DEF_ID,
                    "workflowVersion", 1,
                    "workflowCalendarCode", "CAL",
                    "nodes", nodes,
                    "edges", edges,
                    "jobDefinitions", jobDefs)));

            WorkflowNodeRunMapper nodeRunMapper = mock(WorkflowNodeRunMapper.class);
            when(nodeRunMapper.insert(any(WorkflowNodeRunEntity.class))).thenAnswer(inv -> {
                WorkflowNodeRunEntity row = inv.getArgument(0);
                if (row.getId() == null) {
                    row.setId(idSeq.incrementAndGet());
                }
                nodeRunsById.put(row.getId(), row);
                return 1;
            });
            when(nodeRunMapper.updateStatus(any(UpdateNodeRunStatusParam.class)))
                    .thenAnswer(inv -> {
                        UpdateNodeRunStatusParam param = inv.getArgument(0);
                        WorkflowNodeRunEntity row = nodeRunsById.get(param.getId());
                        if (row == null) {
                            return 0;
                        }
                        row.setNodeStatus(param.getNodeStatus());
                        row.setFinishedAt(param.getFinishedAt());
                        if (pauseBeforeNextJobDispatch
                                && WorkflowNodeType.GATEWAY.code().equals(row.getNodeType())
                                && WorkflowNodeRunStatus.SUCCESS.code().equals(param.getNodeStatus())) {
                            run.setRunStatus(WorkflowRunStatus.PAUSED.code());
                            pauseBeforeNextJobDispatch = false;
                        }
                        return 1;
                    });
            when(nodeRunMapper.selectByWorkflowRunId(RUN_ID)).thenAnswer(inv -> new ArrayList<>(nodeRunsById.values()));
            when(nodeRunMapper.selectLatestByWorkflowRunIdAndNodeCode(anyLong(), anyString()))
                    .thenAnswer(inv -> latestNodeRun(inv.getArgument(1)));
            when(nodeRunMapper.selectLatestForUpdate(anyLong(), anyString()))
                    .thenAnswer(inv -> latestNodeRun(inv.getArgument(1)));
            when(nodeRunMapper.selectLatestByWorkflowRunIdAndNodeCodesIn(anyLong(), any()))
                    .thenAnswer(inv -> {
                        Collection<String> codes = inv.getArgument(1);
                        List<WorkflowNodeRunEntity> found = new ArrayList<>();
                        for (String code : codes) {
                            WorkflowNodeRunEntity latest = latestNodeRun(code);
                            if (latest != null) {
                                found.add(latest);
                            }
                        }
                        return found;
                    });

            WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
            when(workflowRunMapper.selectById(TENANT, RUN_ID)).thenReturn(run);
            when(workflowRunMapper.selectByTenantAndIdForUpdate(TENANT, RUN_ID)).thenReturn(run);
            when(workflowRunMapper.updateStatus(any(UpdateWorkflowRunStatusParam.class)))
                    .thenAnswer(inv -> {
                        UpdateWorkflowRunStatusParam param = inv.getArgument(0);
                        if (param.getExpectedStatuses() != null
                                && !param.getExpectedStatuses().contains(run.getRunStatus())) {
                            return 0;
                        }
                        run.setRunStatus(param.getRunStatus());
                        run.setCurrentNodeCode(param.getCurrentNodeCode());
                        run.setFinishedAt(param.getFinishedAt());
                        return 1;
                    });

            SecretPayloadProtector protector = mock(SecretPayloadProtector.class);
            when(protector.protect(anyString())).thenAnswer(inv -> "ENC:" + inv.getArgument(0, String.class));
            when(protector.reveal(anyString())).thenAnswer(inv -> {
                String raw = inv.getArgument(0, String.class);
                return raw.startsWith("ENC:") ? raw.substring(4) : raw;
            });

            @SuppressWarnings("unchecked")
            ObjectProvider<MeterRegistry> meterProvider = mock(ObjectProvider.class);
            this.dagService = new DefaultWorkflowDagService(
                    mock(WorkflowEdgeMapper.class),
                    mock(WorkflowNodeMapper.class),
                    nodeRunMapper,
                    new WorkflowConditionEvaluator(),
                    meterProvider);

            OrchestratorWorkflowMappers workflowMappers =
                    new OrchestratorWorkflowMappers(mock(WorkflowNodeMapper.class), workflowRunMapper, nodeRunMapper);
            this.terminalFinalizer = new WorkflowNodeTerminalFinalizer(workflowMappers, terminalOutbox);

            ChildJobLaunchSupport childJobLaunchSupport = mock(ChildJobLaunchSupport.class);
            when(childJobLaunchSupport.dispatchJobNode(any(), any(), any(), any(), any()))
                    .thenAnswer(inv -> {
                        DagNodeResolution target = inv.getArgument(1);
                        String payload = inv.getArgument(3);
                        WorkflowNodeRunEntity row = new WorkflowNodeRunEntity();
                        row.setWorkflowRunId(RUN_ID);
                        row.setNodeCode(target.nodeCode());
                        row.setNodeType(target.nodeType());
                        row.setRunSeq(1);
                        row.setNodeStatus(WorkflowNodeRunStatus.RUNNING.code());
                        row.setSourcePayloadProtected(payload == null ? null : protector.protect(payload));
                        row.setStartedAt(Instant.now());
                        nodeRunMapper.insert(row);
                        dispatchedJobs.add(target.nodeCode());
                        return 1;
                    });

            OrchestratorJobMappers jobMappers = new OrchestratorJobMappers(
                    mock(JobInstanceMapper.class),
                    mock(JobPartitionMapper.class),
                    mock(JobTaskMapper.class),
                    mock(JobStepInstanceMapper.class),
                    mock(TriggerRequestMapper.class));
            WorkflowDefinitionMapper defMapper = mock(WorkflowDefinitionMapper.class);
            when(defMapper.selectById(DEF_ID))
                    .thenReturn(new WorkflowDefinitionView(DEF_ID, TENANT, "WF", "WF", "DAG", 1, true, null, "CAL"));

            this.dispatchService = new DefaultWorkflowNodeDispatchService(
                    jobMappers,
                    workflowMappers,
                    mock(SchedulePlanBuilder.class),
                    mock(PartitionLifecycleService.class),
                    mock(TaskDispatchOutboxService.class),
                    dagService,
                    mock(ResourceScheduler.class),
                    mock(TaskCreationService.class),
                    mock(WorkflowNodePayloadBuilder.class),
                    childJobLaunchSupport,
                    mock(CrossDayDependencyResolver.class),
                    terminalFinalizer,
                    protector,
                    mock(JobDependencyWaitingLaunchMapper.class),
                    mock(BatchDayInstanceMapper.class),
                    defMapper);

            this.resumeProgressor = new WorkflowRunResumeProgressor(
                    workflowRunMapper,
                    workflowMappers,
                    dagService,
                    dispatchService,
                    null,
                    mock(CountContinuityOutboxService.class),
                    protector,
                    terminalFinalizer);
        }

        void seedStartNode(String startNodeCode, String payload) {
            WorkflowNodeRunEntity start = new WorkflowNodeRunEntity();
            start.setId(idSeq.incrementAndGet());
            start.setWorkflowRunId(RUN_ID);
            start.setNodeCode(startNodeCode);
            start.setNodeType(WorkflowNodeType.START.code());
            start.setRunSeq(1);
            start.setNodeStatus(WorkflowNodeRunStatus.SUCCESS.code());
            start.setSourcePayloadProtected("ENC:" + payload);
            start.setStartedAt(Instant.now());
            start.setFinishedAt(Instant.now());
            nodeRunsById.put(start.getId(), start);
        }

        void dispatch(String nodeCode, WorkflowNodeType nodeType, String payload) {
            dispatchService.dispatchNode(null, run, new DagNodeResolution(nodeCode, nodeType.code()), payload, "trace");
        }

        void completeJobAndAdvance(String nodeCode, boolean success, String payload) {
            WorkflowNodeRunEntity current = latestNodeRun(nodeCode);
            assertThat(current).as("node_run for %s", nodeCode).isNotNull();
            current.setNodeStatus(success ? WorkflowNodeRunStatus.SUCCESS.code() : WorkflowNodeRunStatus.FAILED.code());
            current.setFinishedAt(Instant.now());
            List<DagNodeResolution> nextNodes = dagService.resolveNextNodesForRun(run, nodeCode, success, payload);
            for (DagNodeResolution next : nextNodes) {
                dispatchService.dispatchNode(null, run, next, payload, "trace");
            }
            dagService.cascadeSkipDownstreamForRun(run, nodeCode, payload);
            terminalFinalizer.finalizeIfAllNodesTerminal(run);
        }

        WorkflowNodeRunEntity latestNodeRun(String nodeCode) {
            WorkflowNodeRunEntity best = null;
            for (WorkflowNodeRunEntity row : nodeRunsById.values()) {
                if (nodeCode.equals(row.getNodeCode()) && (best == null || row.getRunSeq() >= best.getRunSeq())) {
                    best = row;
                }
            }
            return best;
        }

        String statusOf(String nodeCode) {
            WorkflowNodeRunEntity row = latestNodeRun(nodeCode);
            return row == null ? null : row.getNodeStatus();
        }
    }
}
