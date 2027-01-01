package io.github.pinpols.batch.orchestrator.infrastructure.sensor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.orchestrator.config.SensorProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeRunEntity;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("传感器探测轮询调度,验证排空期间跳过扫描与探测期间租户上下文的建立和清理")
class SensorPollSchedulerTest {

    @Mock
    private SensorProbeTransactionExecutor transactionExecutor;

    @Mock
    private OrchestratorGracefulShutdown gracefulShutdown;

    @Mock
    private WorkflowRunMapper workflowRunMapper;

    @AfterEach
    void clearTenantContext() {
        RlsTenantContextHolder.clear();
    }

    @Test
    @DisplayName("编排器处于排空状态时跳过待探测任务扫描,不触发数据库取数")
    void shouldSkipDatabaseScan_whenDraining() {
        when(gracefulShutdown.isDraining()).thenReturn(true);

        scheduler().scan();

        verify(transactionExecutor, never()).fetchDue(any(), anyInt());
    }

    @Test
    @DisplayName("探测执行期间使用工作流运行归属的租户上下文,轮询结束后清理该上下文")
    void shouldProbeWithinOwnedTenantContext_andClearItAfterPolling() {
        WorkflowNodeRunEntity nodeRun = new WorkflowNodeRunEntity();
        nodeRun.setId(7L);
        nodeRun.setWorkflowRunId(11L);
        WorkflowRunEntity workflowRun = new WorkflowRunEntity();
        workflowRun.setId(11L);
        workflowRun.setTenantId("tenant-a");
        when(transactionExecutor.fetchDue(any(Instant.class), anyInt())).thenReturn(List.of(nodeRun));
        when(workflowRunMapper.selectTenantIdsByIdsAnyTenant(anyCollection())).thenReturn(List.of(workflowRun));
        doAnswer(invocation -> {
                    assertThat(RlsTenantContextHolder.get()).isEqualTo("tenant-a");
                    return null;
                })
                .when(transactionExecutor)
                .probeOne(any(), any());

        scheduler().scan();

        verify(transactionExecutor).probeOne(any(), any());
        verify(workflowRunMapper, never()).selectByIdAnyTenant(any());
        assertThat(RlsTenantContextHolder.get()).isNull();
    }

    @Test
    @DisplayName("无法解析 WAIT 节点的工作流租户时失败关闭,不在无租户上下文下探测")
    void shouldSkipProbe_whenOwningTenantCannotBeResolved() {
        WorkflowNodeRunEntity nodeRun = new WorkflowNodeRunEntity();
        nodeRun.setId(7L);
        nodeRun.setWorkflowRunId(11L);
        when(transactionExecutor.fetchDue(any(Instant.class), anyInt())).thenReturn(List.of(nodeRun));
        when(workflowRunMapper.selectTenantIdsByIdsAnyTenant(anyCollection())).thenReturn(List.of());

        scheduler().scan();

        verify(transactionExecutor, never()).probeOne(any(), any());
        verify(workflowRunMapper, never()).selectByIdAnyTenant(any());
        assertThat(RlsTenantContextHolder.get()).isNull();
    }

    @Test
    @DisplayName("单 tick 多个到期 WAIT 节点只执行一次去重后的批量租户查询")
    @SuppressWarnings("unchecked")
    void shouldBatchResolveTenantsOncePerTick_withoutNPlusOneQueries() {
        WorkflowNodeRunEntity node1 = new WorkflowNodeRunEntity();
        node1.setId(1L);
        node1.setWorkflowRunId(11L);
        WorkflowNodeRunEntity node2 = new WorkflowNodeRunEntity();
        node2.setId(2L);
        node2.setWorkflowRunId(11L);
        WorkflowNodeRunEntity node3 = new WorkflowNodeRunEntity();
        node3.setId(3L);
        node3.setWorkflowRunId(12L);
        WorkflowRunEntity run11 = new WorkflowRunEntity();
        run11.setId(11L);
        run11.setTenantId("tenant-a");
        WorkflowRunEntity run12 = new WorkflowRunEntity();
        run12.setId(12L);
        run12.setTenantId("tenant-b");
        when(transactionExecutor.fetchDue(any(Instant.class), anyInt())).thenReturn(List.of(node1, node2, node3));
        when(workflowRunMapper.selectTenantIdsByIdsAnyTenant(anyCollection())).thenReturn(List.of(run11, run12));
        List<String> observedTenants = new ArrayList<>();
        doAnswer(invocation -> {
                    observedTenants.add(RlsTenantContextHolder.get());
                    return null;
                })
                .when(transactionExecutor)
                .probeOne(any(), any());

        scheduler().scan();

        ArgumentCaptor<Collection<Long>> idsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(workflowRunMapper, times(1)).selectTenantIdsByIdsAnyTenant(idsCaptor.capture());
        verify(workflowRunMapper, never()).selectByIdAnyTenant(any());
        assertThat(idsCaptor.getValue()).containsExactly(11L, 12L);
        assertThat(observedTenants).containsExactly("tenant-a", "tenant-a", "tenant-b");
        assertThat(RlsTenantContextHolder.get()).isNull();
    }

    private SensorPollScheduler scheduler() {
        return new SensorPollScheduler(
                transactionExecutor, new SensorProperties(), gracefulShutdown, workflowRunMapper);
    }
}
