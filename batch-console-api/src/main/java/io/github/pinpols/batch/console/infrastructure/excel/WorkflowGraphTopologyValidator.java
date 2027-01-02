package io.github.pinpols.batch.console.infrastructure.excel;

import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_CONDITION_EXPR;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_EDGE_TYPE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_ENABLED;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_FROM_NODE_CODE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_NODE_CODE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_NODE_PARAMS;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_NODE_TYPE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_TO_NODE_CODE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_VERSION;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_WORKFLOW_CODE;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.COL_WORKFLOW_VERSION;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.KEY_SEP_COLON;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.WF_EDGE_SHEET;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.WF_NODE_SHEET;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.excelRowNo;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.normalize;
import static io.github.pinpols.batch.console.infrastructure.excel.ConfigPackageExcelValidator.normalizeEnum;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.validation.WorkflowGraphs;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.EdgeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.NodeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.Violation;
import io.github.pinpols.batch.console.support.excel.ConsoleExcelPreviewWorkbookSupport.WorkbookIssue;

/**
 * Excel 配置包导入阶段的纯静态 DAG 拓扑校验。
 *
 * <p>核心拓扑与度数规则统一委托 {@link WorkflowTopologyValidator}，与 Console 保存校验、已存定义诊断及 Orchestrator 启动准入保持零口径差；同时保留 Excel
 * 阶段的 V4/V18 DSL 上游引用检查。
 */
final class WorkflowGraphTopologyValidator {

    private static final int FALLBACK_ROW_NO = 2;

    private WorkflowGraphTopologyValidator() {}

    static List<WorkbookIssue> validate(
            List<Map<String, String>> validWfNodes, List<Map<String, String>> validWfEdges) {
        Map<String, WfGraphCtx> graphs = new LinkedHashMap<>();
        for (Map<String, String> n : validWfNodes) {
            String key = wfTopoKey(n);
            graphs.computeIfAbsent(key, k -> new WfGraphCtx()).nodes.add(n);
        }
        for (Map<String, String> e : validWfEdges) {
            String key = wfTopoKey(e);
            WfGraphCtx g = graphs.get(key);
            if (g != null) {
                g.edges.add(e);
            }
            // 找不到 workflow 的 edge 已在 validateWfEdgeRow 中以 FK 失败标出,这里不重复
        }
        List<WorkbookIssue> issues = new ArrayList<>();
        for (WfGraphCtx g : graphs.values()) {
            validateWorkflowGraph(g, issues);
        }
        return issues;
    }

    private static String wfTopoKey(Map<String, String> row) {
        String v = EmptyValues.hasText(row.get(COL_WORKFLOW_VERSION))
                ? normalize(row.get(COL_WORKFLOW_VERSION))
                : normalize(row.get(COL_VERSION));
        return normalize(row.get(COL_WORKFLOW_CODE)) + KEY_SEP_COLON + v;
    }

    private record IndexedWorkflowGraph(
            Map<String, Map<String, String>> byCode,
            List<NodeSpec> nodeSpecs,
            List<EdgeSpec> edgeSpecs,
            Map<String, List<String>> activeOutgoing,
            Set<String> activeStartCodes) {}

    private static void validateWorkflowGraph(WfGraphCtx g, List<WorkbookIssue> issues) {
        IndexedWorkflowGraph graph = indexWorkflowGraph(g);
        if (EmptyValues.isEmpty(graph.byCode())) {
            return;
        }
        List<Violation> violations = WorkflowTopologyValidator.validate(graph.nodeSpecs(), graph.edgeSpecs());
        Map<String, String> firstNodeRow = graph.byCode().values().iterator().next();
        for (Violation violation : violations) {
            mapViolationToIssue(violation, g, graph, firstNodeRow, issues);
        }
        validateDslUpstreamReferences(graph, issues);
    }

    private static IndexedWorkflowGraph indexWorkflowGraph(WfGraphCtx g) {
        // 索引:nodeCode -> row(取首个,duplicate 已在 validateWfNodeRow 报过)
        Map<String, Map<String, String>> byCode = new LinkedHashMap<>();
        List<NodeSpec> nodeSpecs = new ArrayList<>();
        Set<String> activeNodeCodes = new HashSet<>();
        Set<String> activeStartCodes = new LinkedHashSet<>();
        for (Map<String, String> n : g.nodes) {
            String code = normalize(n.get(COL_NODE_CODE));
            if (!EmptyValues.hasText(code) || byCode.putIfAbsent(code, n) != null) {
                continue;
            }
            String type = normalizeEnum(n.get(COL_NODE_TYPE));
            boolean enabled = parseEnabledFlag(n.get(COL_ENABLED));
            nodeSpecs.add(new NodeSpec(code, type, n.get(COL_NODE_PARAMS), enabled));
            if (enabled) {
                activeNodeCodes.add(code);
                if ("START".equals(type)) {
                    activeStartCodes.add(code);
                }
            }
        }

        List<EdgeSpec> edgeSpecs = new ArrayList<>(g.edges.size());
        Map<String, List<String>> activeOutgoing = new HashMap<>();
        for (int i = 0; i < g.edges.size(); i++) {
            Map<String, String> e = g.edges.get(i);
            String from = normalize(e.get(COL_FROM_NODE_CODE));
            String to = normalize(e.get(COL_TO_NODE_CODE));
            String edgeType = normalizeEnum(e.get(COL_EDGE_TYPE));
            String conditionExpr = normalize(e.get(COL_CONDITION_EXPR));
            boolean enabled = parseEnabledFlag(e.get(COL_ENABLED));
            edgeSpecs.add(new EdgeSpec(i, from, to, edgeType, conditionExpr, enabled));
            if (enabled && activeNodeCodes.contains(from) && activeNodeCodes.contains(to)) {
                activeOutgoing.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
            }
        }
        return new IndexedWorkflowGraph(byCode, nodeSpecs, edgeSpecs, activeOutgoing, activeStartCodes);
    }

    private static boolean parseEnabledFlag(String raw) {
        if (!EmptyValues.hasText(raw)) {
            return true;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return !"false".equals(normalized)
                && !"0".equals(normalized)
                && !"no".equals(normalized)
                && !"n".equals(normalized);
    }

    private static void mapViolationToIssue(
            Violation v,
            WfGraphCtx g,
            IndexedWorkflowGraph graph,
            Map<String, String> firstNodeRow,
            List<WorkbookIssue> issues) {
        Map<String, String> nodeRow =
                v.nodeCode() == null ? firstNodeRow : graph.byCode().getOrDefault(v.nodeCode(), firstNodeRow);
        Map<String, String> edgeRow =
                v.edgeIndex() != null && v.edgeIndex() < g.edges.size() ? g.edges.get(v.edgeIndex()) : null;
        int edgeFallbackRow = v.edgeIndex() == null ? FALLBACK_ROW_NO : FALLBACK_ROW_NO + v.edgeIndex();

        switch (v.code()) {
            case DUPLICATE_NODE_CODE -> {
                // duplicate node_code 已在 validateWfNodeRow 标出，避免重复上报
            }
            case INVALID_NODE_TYPE ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "unsupported workflow node_type '" + v.detail() + "' on node: " + v.nodeCode());
            case INVALID_EDGE_TYPE ->
                addEdgeIssue(
                        issues,
                        edgeRow,
                        edgeFallbackRow,
                        COL_EDGE_TYPE,
                        "unsupported workflow edge_type '" + v.edgeType() + "' on edge: " + v.fromNodeCode() + " -> "
                                + v.toNodeCode());
            case MISSING_START ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        firstNodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "workflow graph missing START node");
            case MULTIPLE_START ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "workflow graph has multiple START nodes: " + v.detail());
            case START_DISABLED ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_ENABLED,
                        "START node must be enabled: " + v.nodeCode());
            case MISSING_END ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        firstNodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "workflow graph missing END node");
            case MULTIPLE_END ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "workflow graph has multiple END nodes: " + v.detail());
            case END_DISABLED ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_ENABLED,
                        "END node must be enabled: " + v.nodeCode());
            case MISSING_EXECUTABLE_NODE ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        firstNodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "workflow graph requires at least 1 enabled executable node (JOB/WAIT/TASK)");
            case EDGE_FROM_UNKNOWN ->
                addEdgeIssue(
                        issues,
                        edgeRow,
                        edgeFallbackRow,
                        COL_FROM_NODE_CODE,
                        "edge references unknown source node: " + v.fromNodeCode());
            case EDGE_TO_UNKNOWN ->
                addEdgeIssue(
                        issues,
                        edgeRow,
                        edgeFallbackRow,
                        COL_TO_NODE_CODE,
                        "edge references unknown target node: " + v.toNodeCode());
            case EDGE_FROM_DISABLED_NODE ->
                addEdgeIssue(
                        issues,
                        edgeRow,
                        edgeFallbackRow,
                        COL_FROM_NODE_CODE,
                        "enabled edge cannot reference disabled source node: " + v.fromNodeCode());
            case EDGE_TO_DISABLED_NODE ->
                addEdgeIssue(
                        issues,
                        edgeRow,
                        edgeFallbackRow,
                        COL_TO_NODE_CODE,
                        "enabled edge cannot reference disabled target node: " + v.toNodeCode());
            case CONDITION_EXPR_REQUIRED ->
                addEdgeIssue(
                        issues,
                        edgeRow,
                        edgeFallbackRow,
                        COL_CONDITION_EXPR,
                        "CONDITION edge requires non-empty condition_expr");
            case CONDITION_EXPR_FORBIDDEN_ON_NON_CONDITION ->
                addEdgeIssue(
                        issues,
                        edgeRow,
                        edgeFallbackRow,
                        COL_CONDITION_EXPR,
                        "non-CONDITION edge must not carry condition_expr: " + v.fromNodeCode() + " -> "
                                + v.toNodeCode());
            case FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE ->
                addEdgeIssue(
                        issues,
                        edgeRow,
                        edgeFallbackRow,
                        COL_EDGE_TYPE,
                        "FAILURE edge is only allowed from executable nodes (JOB/WAIT/TASK): " + v.fromNodeCode()
                                + " -> " + v.toNodeCode());
            case SELF_LOOP ->
                addEdgeIssue(
                        issues, edgeRow, edgeFallbackRow, COL_TO_NODE_CODE, "self-loop edge on node: " + v.nodeCode());
            case CYCLE_DETECTED ->
                addIssue(
                        issues,
                        WF_EDGE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_TO_NODE_CODE,
                        "topology cycle detected involving node: " + v.nodeCode());
            case UNREACHABLE_FROM_START ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_CODE,
                        "node unreachable from START: " + v.nodeCode());
            case CANNOT_REACH_END ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_CODE,
                        "node cannot reach END: " + v.nodeCode());
            case START_IN_DEGREE_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "START node cannot have incoming edges: " + v.nodeCode());
            case START_OUT_DEGREE_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "START node must have exactly 1 outgoing active edge: " + v.nodeCode());
            case END_IN_DEGREE_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "END node must have exactly 1 incoming active edge: " + v.nodeCode());
            case END_OUT_DEGREE_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "END node cannot have outgoing edges: " + v.nodeCode());
            case EXECUTABLE_IN_DEGREE_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_CODE,
                        "executable node must have exactly 1 incoming active edge (use explicit join GATEWAY): "
                                + v.nodeCode());
            case EXECUTABLE_OUT_DEGREE_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_CODE,
                        "executable node must have at least 1 outgoing active edge: " + v.nodeCode());
            case GATEWAY_HYBRID_FORBIDDEN ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "GATEWAY cannot both join and fork (in=" + v.actual() + ", out=" + v.expected() + "): "
                                + v.nodeCode());
            case GATEWAY_PASSTHROUGH_FORBIDDEN ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "GATEWAY cannot be a pass-through (1 in, 1 out): " + v.nodeCode());
            case GATEWAY_DEGREE_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_TYPE,
                        "GATEWAY has invalid active degrees (in=" + v.actual() + ", out=" + v.expected() + "): "
                                + v.nodeCode());
            case JOIN_MODE_REQUIRED ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_PARAMS,
                        "join GATEWAY requires explicit joinMode (ALL, ANY, or N_OF): " + v.nodeCode());
            case JOIN_MODE_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_PARAMS,
                        "join GATEWAY has invalid joinMode '" + v.detail() + "': " + v.nodeCode());
            case JOIN_MODE_FORBIDDEN_ON_NON_JOIN, JOIN_THRESHOLD_FORBIDDEN_ON_NON_JOIN ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_PARAMS,
                        "non-join node must not configure joinMode or joinThreshold: " + v.nodeCode());
            case JOIN_THRESHOLD_INVALID ->
                addIssue(
                        issues,
                        WF_NODE_SHEET,
                        nodeRow,
                        FALLBACK_ROW_NO,
                        COL_NODE_PARAMS,
                        "join GATEWAY N_OF threshold " + v.actual() + " out of range 1.." + v.expected() + ": "
                                + v.nodeCode());
        }
    }

    private static void addIssue(
            List<WorkbookIssue> issues,
            String sheet,
            Map<String, String> row,
            int fallbackRowNo,
            String column,
            String message) {
        int issueRowNo = row == null ? fallbackRowNo : excelRowNo(row, fallbackRowNo);
        issues.add(new WorkbookIssue(sheet, issueRowNo, column, message));
    }

    private static void addEdgeIssue(
            List<WorkbookIssue> issues, Map<String, String> edgeRow, int fallbackRowNo, String column, String message) {
        addIssue(issues, WF_EDGE_SHEET, edgeRow, fallbackRowNo, column, message);
    }

    // V4 / V18 — DSL refs 必须存在 & 必须是拓扑序前(ancestor)
    private static void validateDslUpstreamReferences(IndexedWorkflowGraph graph, List<WorkbookIssue> issues) {
        Map<String, Map<String, String>> byCode = graph.byCode();
        Map<String, Set<String>> ancestors =
                computeAncestors(byCode.keySet(), graph.activeOutgoing(), graph.activeStartCodes());
        for (Map.Entry<String, Map<String, String>> e : byCode.entrySet()) {
            Map<String, String> n = e.getValue();
            String params = n.get(COL_NODE_PARAMS);
            if (!EmptyValues.hasText(params)) {
                continue;
            }
            Set<String> ancSet = ancestors.getOrDefault(e.getKey(), Set.of());
            for (String ref : WorkflowGraphs.dslNodeReferences(params)) {
                if (!byCode.containsKey(ref)) {
                    addIssue(
                            issues,
                            WF_NODE_SHEET,
                            n,
                            FALLBACK_ROW_NO,
                            COL_NODE_PARAMS,
                            "node_params DSL references missing node: " + ref);
                    continue;
                }
                if (!ancSet.contains(ref)) {
                    addIssue(
                            issues,
                            WF_NODE_SHEET,
                            n,
                            FALLBACK_ROW_NO,
                            COL_NODE_PARAMS,
                            "node_params DSL can only reference upstream nodes; '"
                                    + ref
                                    + "' is not an ancestor of '"
                                    + e.getKey()
                                    + "'");
                }
            }
        }
    }

    /** 给每个节点算出可达的祖先集合。从每个 START 出发,沿 outgoing 边游走,把 source + source 的祖先并入 target 的祖先。 */
    private static Map<String, Set<String>> computeAncestors(
            Set<String> allCodes, Map<String, List<String>> outgoing, Set<String> startCodes) {
        Map<String, Set<String>> ancestors = new HashMap<>();
        for (String code : allCodes) {
            ancestors.put(code, new HashSet<>());
        }
        for (String s : startCodes) {
            walkAncestors(s, outgoing, ancestors, new HashSet<>());
        }
        return ancestors;
    }

    private static void walkAncestors(
            String node, Map<String, List<String>> outgoing, Map<String, Set<String>> ancestors, Set<String> visited) {
        if (!visited.add(node)) {
            return;
        }
        for (String next : outgoing.getOrDefault(node, List.of())) {
            Set<String> nextAnc = ancestors.get(next);
            if (nextAnc != null) {
                nextAnc.add(node);
                Set<String> nodeAnc = ancestors.get(node);
                if (nodeAnc != null) {
                    nextAnc.addAll(nodeAnc);
                }
            }
            walkAncestors(next, outgoing, ancestors, visited);
        }
    }

    private static final class WfGraphCtx {
        final List<Map<String, String>> nodes = new ArrayList<>();
        final List<Map<String, String>> edges = new ArrayList<>();
    }
}
