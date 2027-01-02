package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;

@DisplayName("WorkflowRunExecutionSnapshot：冻结图邻接索引 O(1) 查询与边界语义（DS-0102-I）")
class WorkflowRunExecutionSnapshotGraphIndexTest {

    @Test
    @DisplayName("DS-0102-I：512 条启用边链反复查询出入边仅线性构建一次索引，保留重复边顺序并过滤禁用边")
    void shouldIndexGraphOnceAndPreserveOrderDuplicatesAndEnabledFilter() {
        int edgeCount = 512;
        List<WorkflowNodeEntity> rawNodes = new ArrayList<>(edgeCount + 1);
        for (int i = 0; i <= edgeCount; i++) {
            WorkflowNodeEntity node = new WorkflowNodeEntity();
            node.setNodeCode("N" + i);
            rawNodes.add(node);
        }
        List<WorkflowEdgeEntity> rawEdges = new ArrayList<>(edgeCount + 2);
        for (int i = 0; i < edgeCount; i++) {
            WorkflowEdgeEntity edge = new WorkflowEdgeEntity();
            edge.setFromNodeCode("N" + i);
            edge.setToNodeCode("N" + (i + 1));
            edge.setEnabled(true);
            edge.setEdgeType("ON_SUCCESS");
            rawEdges.add(edge);
        }
        // 增加一条重复边与一条禁用边，验证重复边保序且禁用边被过滤
        WorkflowEdgeEntity duplicateEdge = new WorkflowEdgeEntity();
        duplicateEdge.setFromNodeCode("N0");
        duplicateEdge.setToNodeCode("N1");
        duplicateEdge.setEnabled(true);
        duplicateEdge.setEdgeType("ON_CONDITION");
        rawEdges.add(duplicateEdge);

        WorkflowEdgeEntity disabledEdge = new WorkflowEdgeEntity();
        disabledEdge.setFromNodeCode("N0");
        disabledEdge.setToNodeCode("N1");
        disabledEdge.setEnabled(false);
        disabledEdge.setEdgeType("ON_FAILURE");
        rawEdges.add(disabledEdge);

        AtomicInteger edgeAccesses = new AtomicInteger();
        List<WorkflowEdgeEntity> countingEdges = new AbstractList<>() {
            @Override
            public WorkflowEdgeEntity get(int index) {
                edgeAccesses.incrementAndGet();
                return rawEdges.get(index);
            }

            @Override
            public int size() {
                return rawEdges.size();
            }
        };

        WorkflowRunExecutionSnapshot snapshot = new WorkflowRunExecutionSnapshot(
                1,
                10L,
                1,
                null,
                null,
                null,
                rawNodes,
                countingEdges,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of());

        for (int i = 0; i < edgeCount; i++) {
            assertThat(snapshot.node("N" + i)).isNotNull();
            assertThat(snapshot.outgoing("N" + i)).isNotEmpty();
            assertThat(snapshot.incoming("N" + (i + 1))).isNotEmpty();
        }
        assertThat(snapshot.outgoing("N0"))
                .extracting(WorkflowEdgeEntity::getEdgeType)
                .containsExactly("ON_SUCCESS", "ON_CONDITION");
        assertThat(snapshot.incoming("N1"))
                .extracting(WorkflowEdgeEntity::getEdgeType)
                .containsExactly("ON_SUCCESS", "ON_CONDITION");
        // 只遍历一次全边列表构建索引（514 次），而非 524,288+ 次全图扫描
        assertThat(edgeAccesses.get()).isEqualTo(rawEdges.size());
    }
}
