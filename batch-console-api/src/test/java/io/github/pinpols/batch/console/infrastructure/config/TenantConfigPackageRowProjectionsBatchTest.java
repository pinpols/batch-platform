package io.github.pinpols.batch.console.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowDefinitionEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowNodeMapper;

@DisplayName("TenantConfigPackageRowProjections：工作流节点与边批量查询消除 N+1（DS-0102-J）")
class TenantConfigPackageRowProjectionsBatchTest {

    @Test
    @DisplayName("DS-0102-J：100 个工作流定义仅触发 1 次节点批查与 1 次边批查，并按原定义顺序组装且保留空定义")
    void shouldBatchLoadWorkflowNodesAndEdgesInSingleQueryPerBatchAndPreserveOrder() {
        WorkflowNodeMapper nodeMapper = mock(WorkflowNodeMapper.class);
        WorkflowEdgeMapper edgeMapper = mock(WorkflowEdgeMapper.class);
        TenantConfigPackageRowProjections projections = new TenantConfigPackageRowProjections(nodeMapper, edgeMapper);

        List<WorkflowDefinitionEntity> defs = new ArrayList<>();
        for (long i = 1; i <= 100; i++) {
            WorkflowDefinitionEntity def = new WorkflowDefinitionEntity();
            def.setId(i);
            def.setTenantId("ta");
            def.setWorkflowCode("WF_" + i);
            def.setVersion((int) i);
            defs.add(def);
        }

        WorkflowNodeEntity n1 = new WorkflowNodeEntity();
        n1.setWorkflowDefinitionId(1L);
        n1.setNodeCode("START");
        n1.setNodeOrder(1);
        WorkflowNodeEntity n50 = new WorkflowNodeEntity();
        n50.setWorkflowDefinitionId(50L);
        n50.setNodeCode("JOB_50");
        n50.setNodeOrder(2);

        WorkflowEdgeEntity e50 = new WorkflowEdgeEntity();
        e50.setWorkflowDefinitionId(50L);
        e50.setFromNodeCode("START");
        e50.setToNodeCode("JOB_50");
        e50.setEnabled(true);

        when(nodeMapper.selectByDefinitionIds(eq("ta"), anyList())).thenReturn(List.of(n50, n1));
        when(edgeMapper.selectByDefinitionIds(eq("ta"), anyList())).thenReturn(List.of(e50));

        List<Map<String, Object>> nodeRows = projections.collectWorkflowNodes("ta", defs);
        List<Map<String, Object>> edgeRows = projections.collectWorkflowEdges("ta", defs);

        verify(nodeMapper, times(1)).selectByDefinitionIds(eq("ta"), anyList());
        verify(edgeMapper, times(1)).selectByDefinitionIds(eq("ta"), anyList());

        assertThat(nodeRows).extracting(row -> row.get("workflow_code")).containsExactly("WF_1", "WF_50");
        assertThat(edgeRows).extracting(row -> row.get("workflow_code")).containsExactly("WF_50");
    }
}
