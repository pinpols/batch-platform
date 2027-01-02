package io.github.pinpols.batch.console.infrastructure.excel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.EdgeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.NodeSpec;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowDefinitionService.DagValidationResult;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest.EdgeItem;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest.NodeItem;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.console.domain.workflow.validation.WorkflowDagValidator;
import io.github.pinpols.batch.console.infrastructure.workflow.WorkflowDefinitionDagInspector;
import io.github.pinpols.batch.console.support.excel.ConsoleExcelPreviewWorkbookSupport.WorkbookIssue;

/**
 * WF-END-03 / WF-END-04 同图契约一致性矩阵测试：对同一组正反例图集，断言共享内核、Console 保存校验、已存图诊断与 Excel 配置包预检结论 100% 一致。
 */
@DisplayName("工作流拓扑四入口同图契约一致性矩阵（WF-END-03）")
class WorkflowTopologyContractMatrixTest {

    private static final String TENANT = "ta";

    private record GraphCase(String name, boolean expectedValid, List<NodeSpec> nodes, List<EdgeSpec> edges) {
        @Override
        public String toString() {
            return name;
        }
    }

    static List<GraphCase> contractMatrix() {
        return List.of(
                new GraphCase(
                        "valid: linear uppercase START/END",
                        true,
                        List.of(node("START", "START"), node("J1", "JOB"), node("END", "END")),
                        List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "END", "SUCCESS", null))),
                new GraphCase(
                        "valid: custom lowercase boundary codes with WAIT and TASK",
                        true,
                        List.of(node("start", "START"), node("w1", "WAIT"), node("t1", "TASK"), node("end", "END")),
                        List.of(
                                edge(0, "start", "w1", "ALWAYS", null),
                                edge(1, "w1", "t1", "SUCCESS", null),
                                edge(2, "t1", "end", "SUCCESS", null))),
                new GraphCase(
                        "valid: explicit fork + ALL/ANY/N_OF join",
                        true,
                        List.of(
                                node("START", "START"),
                                node("FORK", "GATEWAY"),
                                node("A", "JOB"),
                                node("B", "JOB"),
                                node("JOIN", "GATEWAY", "{\"joinMode\":\"N_OF\",\"joinThreshold\":2}", true),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "FORK", "ALWAYS", null),
                                edge(1, "FORK", "A", "CONDITION", "amount >= 100"),
                                edge(2, "FORK", "B", "CONDITION", "amount < 100"),
                                edge(3, "A", "JOIN", "SUCCESS", null),
                                edge(4, "B", "JOIN", "SUCCESS", null),
                                edge(5, "JOIN", "END", "ALWAYS", null))),
                new GraphCase(
                        "valid: failure compensation via explicit ANY join",
                        true,
                        List.of(
                                node("START", "START"),
                                node("MAIN", "JOB"),
                                node("FALLBACK", "JOB"),
                                node("JOIN", "GATEWAY", "{\"joinMode\":\"ANY\"}", true),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "MAIN", "ALWAYS", null),
                                edge(1, "MAIN", "JOIN", "SUCCESS", null),
                                edge(2, "MAIN", "FALLBACK", "FAILURE", null),
                                edge(3, "FALLBACK", "JOIN", "SUCCESS", null),
                                edge(4, "JOIN", "END", "ALWAYS", null))),
                new GraphCase(
                        "valid: disabled node with disabled edge leaves active subgraph valid",
                        true,
                        List.of(
                                node("START", "START"),
                                node("J1", "JOB"),
                                node("J2", "JOB", null, false),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "J1", "ALWAYS", null),
                                edge(1, "J1", "END", "SUCCESS", null),
                                edge(2, "J1", "J2", "FAILURE", null, false))),
                new GraphCase(
                        "invalid: missing START",
                        false,
                        List.of(node("J1", "JOB"), node("END", "END")),
                        List.of(edge(0, "J1", "END", "SUCCESS", null))),
                new GraphCase(
                        "invalid: multiple START",
                        false,
                        List.of(node("S1", "START"), node("S2", "START"), node("J1", "JOB"), node("END", "END")),
                        List.of(
                                edge(0, "S1", "J1", "ALWAYS", null),
                                edge(1, "S2", "J1", "ALWAYS", null),
                                edge(2, "J1", "END", "SUCCESS", null))),
                new GraphCase(
                        "invalid: missing END",
                        false,
                        List.of(node("START", "START"), node("J1", "JOB")),
                        List.of(edge(0, "START", "J1", "ALWAYS", null))),
                new GraphCase(
                        "invalid: multiple END",
                        false,
                        List.of(node("START", "START"), node("J1", "JOB"), node("E1", "END"), node("E2", "END")),
                        List.of(
                                edge(0, "START", "J1", "ALWAYS", null),
                                edge(1, "J1", "E1", "SUCCESS", null),
                                edge(2, "J1", "E2", "FAILURE", null))),
                new GraphCase(
                        "invalid: disabled extra END cannot bypass uniqueness",
                        false,
                        List.of(
                                node("START", "START"),
                                node("J1", "JOB"),
                                node("E1", "END"),
                                node("E2", "END", null, false)),
                        List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "E1", "SUCCESS", null))),
                new GraphCase(
                        "invalid: disabled START",
                        false,
                        List.of(node("START", "START", null, false), node("J1", "JOB"), node("END", "END")),
                        List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "END", "SUCCESS", null))),
                new GraphCase(
                        "invalid: empty START -> END skeleton (0 executable nodes)",
                        false,
                        List.of(node("START", "START"), node("END", "END")),
                        List.of(edge(0, "START", "END", "ALWAYS", null))),
                new GraphCase(
                        "invalid: enabled edge touching disabled node",
                        false,
                        List.of(
                                node("START", "START"),
                                node("J1", "JOB"),
                                node("J2", "JOB", null, false),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "J1", "ALWAYS", null),
                                edge(1, "J1", "END", "SUCCESS", null),
                                edge(2, "J1", "J2", "FAILURE", null, true))),
                new GraphCase(
                        "invalid: START outDegree=2",
                        false,
                        List.of(
                                node("START", "START"),
                                node("A", "JOB"),
                                node("B", "JOB"),
                                node("JOIN", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "A", "ALWAYS", null),
                                edge(1, "START", "B", "ALWAYS", null),
                                edge(2, "A", "JOIN", "SUCCESS", null),
                                edge(3, "B", "JOIN", "SUCCESS", null),
                                edge(4, "JOIN", "END", "ALWAYS", null))),
                new GraphCase(
                        "invalid: END inDegree=2",
                        false,
                        List.of(
                                node("START", "START"),
                                node("FORK", "GATEWAY"),
                                node("A", "JOB"),
                                node("B", "JOB"),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "FORK", "ALWAYS", null),
                                edge(1, "FORK", "A", "ALWAYS", null),
                                edge(2, "FORK", "B", "ALWAYS", null),
                                edge(3, "A", "END", "SUCCESS", null),
                                edge(4, "B", "END", "SUCCESS", null))),
                new GraphCase(
                        "invalid: JOB implicit join (inDegree=2)",
                        false,
                        List.of(
                                node("START", "START"),
                                node("FORK", "GATEWAY"),
                                node("A", "JOB"),
                                node("B", "JOB"),
                                node("MERGE", "JOB"),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "FORK", "ALWAYS", null),
                                edge(1, "FORK", "A", "ALWAYS", null),
                                edge(2, "FORK", "B", "ALWAYS", null),
                                edge(3, "A", "MERGE", "SUCCESS", null),
                                edge(4, "B", "MERGE", "SUCCESS", null),
                                edge(5, "MERGE", "END", "SUCCESS", null))),
                new GraphCase(
                        "invalid: hybrid gateway (in=2, out=2)",
                        false,
                        List.of(
                                node("START", "START"),
                                node("FORK", "GATEWAY"),
                                node("A", "JOB"),
                                node("B", "JOB"),
                                node("HYBRID", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                                node("C", "JOB"),
                                node("D", "JOB"),
                                node("JOIN", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "FORK", "ALWAYS", null),
                                edge(1, "FORK", "A", "ALWAYS", null),
                                edge(2, "FORK", "B", "ALWAYS", null),
                                edge(3, "A", "HYBRID", "SUCCESS", null),
                                edge(4, "B", "HYBRID", "SUCCESS", null),
                                edge(5, "HYBRID", "C", "ALWAYS", null),
                                edge(6, "HYBRID", "D", "ALWAYS", null),
                                edge(7, "C", "JOIN", "SUCCESS", null),
                                edge(8, "D", "JOIN", "SUCCESS", null),
                                edge(9, "JOIN", "END", "ALWAYS", null))),
                new GraphCase(
                        "invalid: pass-through gateway (in=1, out=1)",
                        false,
                        List.of(node("START", "START"), node("GW", "GATEWAY"), node("J1", "JOB"), node("END", "END")),
                        List.of(
                                edge(0, "START", "GW", "ALWAYS", null),
                                edge(1, "GW", "J1", "ALWAYS", null),
                                edge(2, "J1", "END", "SUCCESS", null))),
                new GraphCase(
                        "invalid: fork gateway with joinMode",
                        false,
                        List.of(
                                node("START", "START"),
                                node("FORK", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                                node("A", "JOB"),
                                node("B", "JOB"),
                                node("JOIN", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "FORK", "ALWAYS", null),
                                edge(1, "FORK", "A", "ALWAYS", null),
                                edge(2, "FORK", "B", "ALWAYS", null),
                                edge(3, "A", "JOIN", "SUCCESS", null),
                                edge(4, "B", "JOIN", "SUCCESS", null),
                                edge(5, "JOIN", "END", "ALWAYS", null))),
                new GraphCase(
                        "invalid: join gateway missing joinMode",
                        false,
                        List.of(
                                node("START", "START"),
                                node("FORK", "GATEWAY"),
                                node("A", "JOB"),
                                node("B", "JOB"),
                                node("JOIN", "GATEWAY", "{}", true),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "FORK", "ALWAYS", null),
                                edge(1, "FORK", "A", "ALWAYS", null),
                                edge(2, "FORK", "B", "ALWAYS", null),
                                edge(3, "A", "JOIN", "SUCCESS", null),
                                edge(4, "B", "JOIN", "SUCCESS", null),
                                edge(5, "JOIN", "END", "ALWAYS", null))),
                new GraphCase(
                        "invalid: join gateway N_OF threshold out of range",
                        false,
                        List.of(
                                node("START", "START"),
                                node("FORK", "GATEWAY"),
                                node("A", "JOB"),
                                node("B", "JOB"),
                                node("JOIN", "GATEWAY", "{\"joinMode\":\"N_OF\",\"joinThreshold\":3}", true),
                                node("END", "END")),
                        List.of(
                                edge(0, "START", "FORK", "ALWAYS", null),
                                edge(1, "FORK", "A", "ALWAYS", null),
                                edge(2, "FORK", "B", "ALWAYS", null),
                                edge(3, "A", "JOIN", "SUCCESS", null),
                                edge(4, "B", "JOIN", "SUCCESS", null),
                                edge(5, "JOIN", "END", "ALWAYS", null))),
                new GraphCase(
                        "invalid: CONDITION edge missing conditionExpr",
                        false,
                        List.of(node("START", "START"), node("J1", "JOB"), node("END", "END")),
                        List.of(edge(0, "START", "J1", "CONDITION", ""), edge(1, "J1", "END", "SUCCESS", null))),
                new GraphCase(
                        "invalid: non-CONDITION edge carrying conditionExpr",
                        false,
                        List.of(node("START", "START"), node("J1", "JOB"), node("END", "END")),
                        List.of(
                                edge(0, "START", "J1", "ALWAYS", null),
                                edge(1, "J1", "END", "SUCCESS", "branch_label"))),
                new GraphCase(
                        "invalid: cycle",
                        false,
                        List.of(node("START", "START"), node("A", "JOB"), node("B", "JOB"), node("END", "END")),
                        List.of(
                                edge(0, "START", "A", "ALWAYS", null),
                                edge(1, "A", "B", "SUCCESS", null),
                                edge(2, "B", "A", "FAILURE", null),
                                edge(3, "B", "END", "SUCCESS", null))),
                new GraphCase(
                        "invalid: unreachable node & dead-end",
                        false,
                        List.of(node("START", "START"), node("J1", "JOB"), node("ORPHAN", "JOB"), node("END", "END")),
                        List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "END", "SUCCESS", null))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("contractMatrix")
    @DisplayName("内核、Console 保存校验、已存定义诊断与 Excel 预检对同一拓扑给出完全一致的通过/拒绝结论")
    void allEntrypointsMustAgree(GraphCase graphCase) {
        // 1. Shared kernel
        boolean kernelValid = WorkflowTopologyValidator.validate(graphCase.nodes(), graphCase.edges())
                .isEmpty();
        assertThat(kernelValid).as("kernel: " + graphCase.name()).isEqualTo(graphCase.expectedValid());

        // 2. Console save validator (WorkflowDagValidator)
        WorkflowDagValidator saveValidator = new WorkflowDagValidator();
        boolean saveValid = runSaveValidator(saveValidator, graphCase);
        assertThat(saveValid).as("WorkflowDagValidator: " + graphCase.name()).isEqualTo(graphCase.expectedValid());

        // 3. Console stored definition inspector (WorkflowDefinitionDagInspector)
        JobDefinitionMapper jobMapper = mock(JobDefinitionMapper.class);
        when(jobMapper.selectCodeStatusesByTenantAndJobCodes(eq(TENANT), any())).thenAnswer(invocation -> {
            Collection<String> codes = invocation.getArgument(1);
            return codes.stream()
                    .map(code -> new JobDefinitionMapper.JobDefinitionCodeStatus(code, true))
                    .toList();
        });
        WorkflowDefinitionDagInspector inspector = new WorkflowDefinitionDagInspector(jobMapper);
        List<DagValidationResult.Finding> findings =
                inspector.inspect(TENANT, toNodeEntities(graphCase.nodes()), toEdgeEntities(graphCase.edges()));
        boolean inspectorValid =
                findings.stream().noneMatch(f -> DagValidationResult.Finding.LEVEL_ERROR.equals(f.level()));
        assertThat(inspectorValid)
                .as("WorkflowDefinitionDagInspector: " + graphCase.name())
                .isEqualTo(graphCase.expectedValid());

        // 4. Console Excel topology validator (WorkflowGraphTopologyValidator)
        List<WorkbookIssue> excelIssues = WorkflowGraphTopologyValidator.validate(
                toExcelNodes(graphCase.nodes()), toExcelEdges(graphCase.edges()));
        boolean excelValid = excelIssues.isEmpty();
        assertThat(excelValid)
                .as("WorkflowGraphTopologyValidator: " + graphCase.name())
                .isEqualTo(graphCase.expectedValid());
    }

    @Test
    @DisplayName("已存定义诊断在多 END 存量图上仍报告无法到达 END 的死路节点")
    void shouldDiagnoseDeadEnd_whenMultiEndLegacyDefinition() {
        JobDefinitionMapper jobMapper = mock(JobDefinitionMapper.class);
        when(jobMapper.selectCodeStatusesByTenantAndJobCodes(eq(TENANT), any())).thenAnswer(invocation -> {
            Collection<String> codes = invocation.getArgument(1);
            return codes.stream()
                    .map(code -> new JobDefinitionMapper.JobDefinitionCodeStatus(code, true))
                    .toList();
        });
        WorkflowDefinitionDagInspector inspector = new WorkflowDefinitionDagInspector(jobMapper);

        List<NodeSpec> nodes = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY"),
                node("J1", "JOB"),
                node("DEAD", "JOB"),
                node("END1", "END"),
                node("END2", "END"));
        List<EdgeSpec> edges = List.of(
                edge(0, "START", "FORK", "ALWAYS", null),
                edge(1, "FORK", "J1", "ALWAYS", null),
                edge(2, "FORK", "DEAD", "ALWAYS", null),
                edge(3, "J1", "END1", "SUCCESS", null),
                edge(4, "J1", "END2", "FAILURE", null));

        List<DagValidationResult.Finding> findings =
                inspector.inspect(TENANT, toNodeEntities(nodes), toEdgeEntities(edges));
        assertThat(findings).anyMatch(f -> "MULTIPLE_END".equals(f.code()));
        assertThat(findings).anyMatch(f -> "CANNOT_REACH_END".equals(f.code()) && "DEAD".equals(f.nodeCode()));
    }

    private static boolean runSaveValidator(WorkflowDagValidator validator, GraphCase graphCase) {
        WorkflowDefinitionSaveRequest req = new WorkflowDefinitionSaveRequest();
        req.setTenantId(TENANT);
        req.setWorkflowCode("WF_MATRIX");
        req.setWorkflowName("Matrix");
        req.setWorkflowType("DAG");
        List<NodeItem> nodeItems = new ArrayList<>();
        for (NodeSpec n : graphCase.nodes()) {
            NodeItem item = new NodeItem();
            item.setNodeCode(n.nodeCode());
            item.setNodeType(n.nodeType());
            item.setNodeParams(n.nodeParams());
            item.setEnabled(n.enabled());
            if ("JOB".equalsIgnoreCase(n.nodeType())) {
                item.setRelatedJobCode("job_" + n.nodeCode());
            }
            nodeItems.add(item);
        }
        List<EdgeItem> edgeItems = new ArrayList<>();
        for (EdgeSpec e : graphCase.edges()) {
            EdgeItem item = new EdgeItem();
            item.setFromNodeCode(e.fromNodeCode());
            item.setToNodeCode(e.toNodeCode());
            item.setEdgeType(e.edgeType());
            item.setConditionExpr(e.conditionExpr());
            item.setEnabled(e.enabled());
            edgeItems.add(item);
        }
        req.setNodes(nodeItems);
        req.setEdges(edgeItems);
        try {
            validator.validate(TENANT, req);
            return true;
        } catch (BizException ex) {
            return false;
        }
    }

    private static List<WorkflowNodeEntity> toNodeEntities(List<NodeSpec> nodes) {
        List<WorkflowNodeEntity> list = new ArrayList<>();
        for (NodeSpec n : nodes) {
            WorkflowNodeEntity entity = new WorkflowNodeEntity();
            entity.setNodeCode(n.nodeCode());
            entity.setNodeType(n.nodeType());
            entity.setNodeParams(n.nodeParams());
            entity.setEnabled(n.enabled());
            if ("JOB".equalsIgnoreCase(n.nodeType())) {
                entity.setRelatedJobCode("job_" + n.nodeCode());
            }
            list.add(entity);
        }
        return list;
    }

    private static List<WorkflowEdgeEntity> toEdgeEntities(List<EdgeSpec> edges) {
        List<WorkflowEdgeEntity> list = new ArrayList<>();
        for (EdgeSpec e : edges) {
            WorkflowEdgeEntity entity = new WorkflowEdgeEntity();
            entity.setFromNodeCode(e.fromNodeCode());
            entity.setToNodeCode(e.toNodeCode());
            entity.setEdgeType(e.edgeType());
            entity.setConditionExpr(e.conditionExpr());
            entity.setEnabled(e.enabled());
            list.add(entity);
        }
        return list;
    }

    private static List<Map<String, String>> toExcelNodes(List<NodeSpec> nodes) {
        List<Map<String, String>> rows = new ArrayList<>();
        int rowNo = 2;
        for (NodeSpec n : nodes) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put(ConfigPackageExcelValidator.COL_WORKFLOW_CODE, "WF_MATRIX");
            row.put(ConfigPackageExcelValidator.COL_WORKFLOW_VERSION, "1");
            row.put(ConfigPackageExcelValidator.COL_NODE_CODE, n.nodeCode());
            row.put(ConfigPackageExcelValidator.COL_NODE_TYPE, n.nodeType());
            row.put(ConfigPackageExcelValidator.COL_NODE_PARAMS, n.nodeParams() == null ? "" : n.nodeParams());
            row.put(ConfigPackageExcelValidator.COL_ENABLED, String.valueOf(n.enabled()));
            row.put("_row", String.valueOf(rowNo++));
            rows.add(row);
        }
        return rows;
    }

    private static List<Map<String, String>> toExcelEdges(List<EdgeSpec> edges) {
        List<Map<String, String>> rows = new ArrayList<>();
        int rowNo = 2;
        for (EdgeSpec e : edges) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put(ConfigPackageExcelValidator.COL_WORKFLOW_CODE, "WF_MATRIX");
            row.put(ConfigPackageExcelValidator.COL_WORKFLOW_VERSION, "1");
            row.put(ConfigPackageExcelValidator.COL_FROM_NODE_CODE, e.fromNodeCode());
            row.put(ConfigPackageExcelValidator.COL_TO_NODE_CODE, e.toNodeCode());
            row.put(ConfigPackageExcelValidator.COL_EDGE_TYPE, e.edgeType() == null ? "ALWAYS" : e.edgeType());
            row.put(ConfigPackageExcelValidator.COL_CONDITION_EXPR, e.conditionExpr() == null ? "" : e.conditionExpr());
            row.put(ConfigPackageExcelValidator.COL_ENABLED, String.valueOf(e.enabled()));
            row.put("_row", String.valueOf(rowNo++));
            rows.add(row);
        }
        return rows;
    }

    private static NodeSpec node(String code, String type) {
        return new NodeSpec(code, type, null, true);
    }

    private static NodeSpec node(String code, String type, String params, boolean enabled) {
        return new NodeSpec(code, type, params, enabled);
    }

    private static EdgeSpec edge(int idx, String from, String to, String edgeType, String conditionExpr) {
        return new EdgeSpec(idx, from, to, edgeType, conditionExpr, true);
    }

    private static EdgeSpec edge(
            int idx, String from, String to, String edgeType, String conditionExpr, boolean enabled) {
        return new EdgeSpec(idx, from, to, edgeType, conditionExpr, enabled);
    }
}
