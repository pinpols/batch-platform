package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.enums.JobType;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.persistence.entity.TriggerRequestEntity;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowDagService.DagNodeResolution;
import io.github.pinpols.batch.orchestrator.domain.context.TriggerLaunchPersistenceContext;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.orchestrator.domain.param.TriggerRequestIsValidParentWorkflowNodeLaunchParam;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;
import io.github.pinpols.batch.orchestrator.domain.view.WorkflowDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorConfigCacheService;
import io.github.pinpols.batch.orchestrator.mapper.JobInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.TriggerRequestMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;
import io.github.pinpols.batch.orchestrator.service.DefaultLaunchValidationService;
import io.github.pinpols.batch.orchestrator.service.LaunchValidationService;

@DisplayName("工作流启动快照协作者: 快照序列化、初始节点解析与缺失作业定义拦截")
class WorkflowLaunchSnapshotSupportTest {

    @Test
    @DisplayName("构建执行快照并可还原初始节点列表，缺失作业定义时回调拒绝并抛异常")
    void shouldBuildSnapshotAndParseInitialNodes() {
        OrchestratorConfigCacheService cache = mock(OrchestratorConfigCacheService.class);
        RerunJobDefinitionResolver rerunResolver = mock(RerunJobDefinitionResolver.class);

        LaunchRequest request = LaunchRequest.builder()
                .tenantId("t1")
                .bizDate(LocalDate.of(2026, 12, 17))
                .requestId("req-1")
                .triggerType(TriggerType.API)
                .params(Map.of("k", "v"))
                .build();
        WorkflowDefinitionView definition =
                new WorkflowDefinitionView(10L, "t1", "wf-1", "WF", "DAG", 2, true, null, "CAL");
        WorkflowNodeEntity jobNode = new WorkflowNodeEntity();
        jobNode.setNodeCode("n1");
        jobNode.setNodeType(WorkflowNodeType.JOB.code());
        jobNode.setRelatedJobCode("job-1");
        WorkflowNodeEntity startNode = new WorkflowNodeEntity();
        startNode.setNodeCode("START");
        startNode.setNodeType(WorkflowNodeType.START.code());

        JobDefinitionView jobView = JobDefinitionView.builder()
                .id(100L)
                .tenantId("t1")
                .jobCode("job-1")
                .jobName("Job 1")
                .jobType(JobType.IMPORT.code())
                .version(3)
                .enabled(true)
                .build();
        when(cache.findEnabledJobDefinition("t1", "job-1")).thenReturn(jobView);
        when(rerunResolver.resolve(eq(request), eq("job-1"), eq(jobView))).thenReturn(jobView);

        String snapshot = WorkflowLaunchSnapshotSupport.buildExecutionSnapshot(
                request,
                new WorkflowLaunchSnapshotSupport.SnapshotGraph(
                        definition,
                        List.of(new DagNodeResolution("n1", WorkflowNodeType.JOB.code())),
                        List.of(startNode, jobNode),
                        List.of()),
                cache,
                rerunResolver,
                () -> {},
                (n, j) -> {});

        assertThat(snapshot).contains("\"schemaVersion\":2").contains("\"jobCode\":\"job-1\"");
        List<DagNodeResolution> parsed = WorkflowLaunchSnapshotSupport.initialNodesFromSnapshot(snapshot);
        assertThat(parsed).containsExactly(new DagNodeResolution("n1", WorkflowNodeType.JOB.code()));
        assertThat(WorkflowLaunchSnapshotSupport.initialNodesFromSnapshot("{}")).isEmpty();
        assertThat(WorkflowLaunchSnapshotSupport.serializeLaunchParams(request)).contains("\"k\":\"v\"");

        when(cache.findEnabledJobDefinition("t1", "job-1")).thenReturn(null);
        AtomicBoolean rejected = new AtomicBoolean(false);
        assertThatThrownBy(() -> WorkflowLaunchSnapshotSupport.buildExecutionSnapshot(
                        request,
                        new WorkflowLaunchSnapshotSupport.SnapshotGraph(
                                definition, List.of(), List.of(jobNode), List.of()),
                        cache,
                        rerunResolver,
                        () -> rejected.set(true),
                        (n, j) -> {}))
                .isInstanceOf(BizException.class);
        assertThat(rejected).isTrue();
    }

    @Test
    @DisplayName("工作流运行中途修改或停用后续节点作业定义时，当前运行仍严格使用启动期冻结版本，新发起运行使用新版本或被停用拦截")
    void shouldFreezeJobVersionAtWorkflowLaunchAndIgnoreMidRunModification() {
        OrchestratorConfigCacheService cache = mock(OrchestratorConfigCacheService.class);
        TriggerRequestMapper triggerRequestMapper = mock(TriggerRequestMapper.class);
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        JobInstanceMapper jobInstanceMapper = mock(JobInstanceMapper.class);
        RerunJobDefinitionResolver passthroughResolver = mock(RerunJobDefinitionResolver.class);
        when(passthroughResolver.resolve(any(), anyString(), any()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        DefaultLaunchValidationService validationService =
                new DefaultLaunchValidationService(triggerRequestMapper, cache, workflowRunMapper, jobInstanceMapper);

        WorkflowDefinitionView wfDef =
                new WorkflowDefinitionView(90L, "ta", "WF_TWO_STEP", "Two Step", "DAG", 1, true, null, "CAL");
        WorkflowNodeEntity node1 = new WorkflowNodeEntity();
        node1.setTenantId("ta");
        node1.setWorkflowDefinitionId(90L);
        node1.setNodeCode("NODE_1");
        node1.setNodeType(WorkflowNodeType.JOB.code());
        node1.setRelatedJobCode("job_a");
        WorkflowNodeEntity node2 = new WorkflowNodeEntity();
        node2.setTenantId("ta");
        node2.setWorkflowDefinitionId(90L);
        node2.setNodeCode("NODE_2");
        node2.setNodeType(WorkflowNodeType.JOB.code());
        node2.setRelatedJobCode("job_b");

        JobDefinitionView jobAV1 = JobDefinitionView.builder()
                .id(11L)
                .tenantId("ta")
                .jobCode("job_a")
                .jobType(JobType.GENERAL.code())
                .version(1)
                .enabled(true)
                .defaultParams(Map.of("batchSize", 100))
                .build();
        JobDefinitionView jobBV1 = JobDefinitionView.builder()
                .id(12L)
                .tenantId("ta")
                .jobCode("job_b")
                .jobType(JobType.GENERAL.code())
                .version(1)
                .enabled(true)
                .defaultParams(Map.of("batchSize", 200))
                .build();
        when(cache.findEnabledJobDefinition("ta", "job_a")).thenReturn(jobAV1);
        when(cache.findEnabledJobDefinition("ta", "job_b")).thenReturn(jobBV1);

        LaunchRequest wfLaunchReq = LaunchRequest.builder()
                .tenantId("ta")
                .bizDate(LocalDate.of(2026, 5, 20))
                .requestId("wf-req-1")
                .triggerType(TriggerType.MANUAL)
                .params(Map.of())
                .build();
        String frozenSnapshotRun1 = WorkflowLaunchSnapshotSupport.buildExecutionSnapshot(
                wfLaunchReq,
                new WorkflowLaunchSnapshotSupport.SnapshotGraph(
                        wfDef,
                        List.of(new DagNodeResolution("NODE_1", WorkflowNodeType.JOB.code())),
                        List.of(node1, node2),
                        List.of()),
                cache,
                passthroughResolver,
                () -> {},
                (n, j) -> {});

        // 模拟工作流启动后且 NODE_1 执行期间，job_b 被修改并升级至 v2
        JobDefinitionView jobBV2 = JobDefinitionView.builder()
                .id(12L)
                .tenantId("ta")
                .jobCode("job_b")
                .jobType(JobType.GENERAL.code())
                .version(2)
                .enabled(true)
                .defaultParams(Map.of("batchSize", 999))
                .build();
        when(cache.findEnabledJobDefinition("ta", "job_b")).thenReturn(jobBV2);

        WorkflowRunEntity runningWf = new WorkflowRunEntity();
        runningWf.setTenantId("ta");
        runningWf.setId(501L);
        runningWf.setWorkflowDefinitionId(90L);
        runningWf.setWorkflowVersionSnapshot(1);
        runningWf.setExecutionSnapshot(frozenSnapshotRun1);

        TriggerRequestEntity node2Trigger = new TriggerRequestEntity();
        node2Trigger.setTenantId("ta");
        node2Trigger.setRequestId("child-req-node2");
        node2Trigger.setJobCode("job_b");
        node2Trigger.setBizDate(LocalDate.of(2026, 5, 20));
        node2Trigger.setDedupKey("dedup-node2");
        node2Trigger.setParentWorkflowRunId(501L);
        node2Trigger.setParentNodeCode("NODE_2");

        TriggerLaunchPersistenceContext persistenceContext = new TriggerLaunchPersistenceContext();
        persistenceContext.setTriggerRequest(node2Trigger);
        when(triggerRequestMapper.selectLaunchPersistenceContext("ta", "child-req-node2"))
                .thenReturn(persistenceContext);
        when(workflowRunMapper.selectById("ta", 501L)).thenReturn(runningWf);
        when(triggerRequestMapper.isValidParentWorkflowNodeLaunch(
                        TriggerRequestIsValidParentWorkflowNodeLaunchParam.builder()
                                .tenantId("ta")
                                .parentWorkflowRunId(501L)
                                .parentNodeCode("NODE_2")
                                .existingChildJobInstanceId(null)
                                .frozenWorkflowSnapshot(true)
                                .build()))
                .thenReturn(true);

        LaunchRequest node2Req = new LaunchRequest(
                "ta", "job_b", LocalDate.of(2026, 5, 20), TriggerType.EVENT, "child-req-node2", "trace-2", Map.of());
        LaunchValidationService.LaunchLoadResult node2Loaded = validationService.load(node2Req);

        // 已启动工作流派发 NODE_2 时，必须严格沿用启动期冻结的 v1
        assertThat(node2Loaded.jobDefinition().version()).isEqualTo(1);
        assertThat(node2Loaded.jobDefinition().defaultParams()).containsEntry("batchSize", 200);

        // 新发起的工作流运行应冻结最新启用版本 v2
        String frozenSnapshotRun2 = WorkflowLaunchSnapshotSupport.buildExecutionSnapshot(
                wfLaunchReq,
                new WorkflowLaunchSnapshotSupport.SnapshotGraph(
                        wfDef,
                        List.of(new DagNodeResolution("NODE_1", WorkflowNodeType.JOB.code())),
                        List.of(node1, node2),
                        List.of()),
                cache,
                passthroughResolver,
                () -> {},
                (n, j) -> {});
        assertThat(frozenSnapshotRun2).contains("\"jobDefinitionVersion\":2").contains("\"batchSize\":999");

        // 若 job_b 被停用，新发起运行必须被拦截，不得回退到旧版本
        when(cache.findEnabledJobDefinition("ta", "job_b")).thenReturn(null);
        assertThatThrownBy(() -> WorkflowLaunchSnapshotSupport.buildExecutionSnapshot(
                        wfLaunchReq,
                        new WorkflowLaunchSnapshotSupport.SnapshotGraph(
                                wfDef,
                                List.of(new DagNodeResolution("NODE_1", WorkflowNodeType.JOB.code())),
                                List.of(node1, node2),
                                List.of()),
                        cache,
                        passthroughResolver,
                        () -> {},
                        (n, j) -> {}))
                .isInstanceOf(BizException.class);
    }
}
