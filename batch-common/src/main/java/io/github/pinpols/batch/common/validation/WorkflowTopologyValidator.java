package io.github.pinpols.batch.common.validation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.pinpols.batch.common.enums.WorkflowEdgeType;
import io.github.pinpols.batch.common.enums.WorkflowJoinMode;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.model.WorkflowJoinThreshold;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;

/**
 * 工作流单入口、单出口与显式分叉汇聚拓扑校验内核（WF-END-03）。
 *
 * <p>纯内存、无 I/O，作为 Console 保存校验、已存定义诊断、Excel 配置包预检/提交与 Orchestrator 启动/巡检准入的唯一拓扑事实源，消除四入口口径漂移。
 */
public final class WorkflowTopologyValidator {

    private static final Set<String> VALID_NODE_TYPES = Set.of(
            WorkflowNodeType.START.code(),
            WorkflowNodeType.END.code(),
            WorkflowNodeType.JOB.code(),
            WorkflowNodeType.WAIT.code(),
            WorkflowNodeType.TASK.code(),
            WorkflowNodeType.GATEWAY.code());

    private static final Set<String> VALID_EDGE_TYPES = Set.of(
            WorkflowEdgeType.SUCCESS.code(),
            WorkflowEdgeType.FAILURE.code(),
            WorkflowEdgeType.CONDITION.code(),
            WorkflowEdgeType.ALWAYS.code());

    private static final Set<String> VALID_JOIN_MODES =
            Set.of(WorkflowJoinMode.ALL.code(), WorkflowJoinMode.ANY.code(), WorkflowJoinMode.N_OF.code());

    private static final Set<String> EXECUTABLE_NODE_TYPES =
            Set.of(WorkflowNodeType.JOB.code(), WorkflowNodeType.WAIT.code(), WorkflowNodeType.TASK.code());

    private WorkflowTopologyValidator() {}

    public record NodeSpec(String nodeCode, String nodeType, String nodeParams, boolean enabled) {}

    public record EdgeSpec(
            int index,
            String fromNodeCode,
            String toNodeCode,
            String edgeType,
            String conditionExpr,
            boolean enabled) {}

    public enum ViolationCode {
        DUPLICATE_NODE_CODE,
        INVALID_NODE_TYPE,
        INVALID_EDGE_TYPE,
        MISSING_START,
        MULTIPLE_START,
        START_DISABLED,
        MISSING_END,
        MULTIPLE_END,
        END_DISABLED,
        MISSING_EXECUTABLE_NODE,
        EDGE_FROM_UNKNOWN,
        EDGE_TO_UNKNOWN,
        EDGE_FROM_DISABLED_NODE,
        EDGE_TO_DISABLED_NODE,
        SELF_LOOP,
        CYCLE_DETECTED,
        UNREACHABLE_FROM_START,
        CANNOT_REACH_END,
        START_IN_DEGREE_INVALID,
        START_OUT_DEGREE_INVALID,
        END_IN_DEGREE_INVALID,
        END_OUT_DEGREE_INVALID,
        EXECUTABLE_IN_DEGREE_INVALID,
        EXECUTABLE_OUT_DEGREE_INVALID,
        GATEWAY_HYBRID_FORBIDDEN,
        GATEWAY_PASSTHROUGH_FORBIDDEN,
        GATEWAY_DEGREE_INVALID,
        JOIN_MODE_REQUIRED,
        JOIN_MODE_INVALID,
        JOIN_MODE_FORBIDDEN_ON_NON_JOIN,
        JOIN_THRESHOLD_FORBIDDEN_ON_NON_JOIN,
        JOIN_THRESHOLD_INVALID,
        CONDITION_EXPR_REQUIRED,
        CONDITION_EXPR_FORBIDDEN_ON_NON_CONDITION,
        FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE
    }

    public record Violation(
            ViolationCode code,
            String nodeCode,
            Integer edgeIndex,
            String fromNodeCode,
            String toNodeCode,
            String edgeType,
            int actual,
            int expected,
            String detail) {

        static Violation onNode(ViolationCode code, String nodeCode) {
            return new Violation(code, nodeCode, null, null, null, null, 0, 0, null);
        }

        static Violation onNode(ViolationCode code, String nodeCode, int actual, int expected, String detail) {
            return new Violation(code, nodeCode, null, null, null, null, actual, expected, detail);
        }

        static Violation onEdge(ViolationCode code, EdgeSpec edge) {
            return new Violation(
                    code, null, edge.index(), edge.fromNodeCode(), edge.toNodeCode(), edge.edgeType(), 0, 0, null);
        }

        static Violation onSelfLoop(EdgeSpec edge) {
            return new Violation(
                    ViolationCode.SELF_LOOP,
                    edge.fromNodeCode(),
                    edge.index(),
                    edge.fromNodeCode(),
                    edge.toNodeCode(),
                    edge.edgeType(),
                    0,
                    0,
                    null);
        }
    }

    /** 校验完整工作流图拓扑与度数契约，按固定顺序返回全部违规项。 */
    public static List<Violation> validate(List<NodeSpec> rawNodes, List<EdgeSpec> rawEdges) {
        List<NodeSpec> nodes = rawNodes == null ? List.of() : rawNodes;
        List<EdgeSpec> edges = rawEdges == null ? List.of() : rawEdges;
        List<Violation> violations = new ArrayList<>();

        IndexedNodes indexed = indexNodes(nodes, violations);
        validateBoundaries(indexed, violations);

        List<EdgeSpec> activeEdges = validateEdges(edges, indexed.byCode(), violations);
        ActiveGraph activeGraph = buildActiveGraph(indexed.byCode(), activeEdges);

        detectCycles(activeGraph, activeEdges, violations);
        validateReachability(indexed, activeGraph, violations);
        validateDegreesAndJoinConfig(activeGraph, violations);

        return violations;
    }

    private static IndexedNodes indexNodes(List<NodeSpec> nodes, List<Violation> violations) {
        Map<String, NodeSpec> byCode = new LinkedHashMap<>();
        List<NodeSpec> startNodes = new ArrayList<>();
        List<NodeSpec> endNodes = new ArrayList<>();
        for (NodeSpec node : nodes) {
            if (node == null || !EmptyValues.hasText(node.nodeCode())) {
                continue;
            }
            if (byCode.putIfAbsent(node.nodeCode(), node) != null) {
                violations.add(Violation.onNode(ViolationCode.DUPLICATE_NODE_CODE, node.nodeCode()));
                continue;
            }
            String type = normalizeUpper(node.nodeType());
            if (!VALID_NODE_TYPES.contains(type)) {
                violations.add(
                        Violation.onNode(ViolationCode.INVALID_NODE_TYPE, node.nodeCode(), 0, 0, node.nodeType()));
                continue;
            }
            if (WorkflowNodeType.START.code().equals(type)) {
                startNodes.add(node);
            } else if (WorkflowNodeType.END.code().equals(type)) {
                endNodes.add(node);
            }
        }
        return new IndexedNodes(byCode, startNodes, endNodes);
    }

    /** 按 nodeType 识别起止边界；禁用多余 START/END 不能绕过唯一性校验。 */
    private static void validateBoundaries(IndexedNodes indexed, List<Violation> violations) {
        List<NodeSpec> starts = indexed.startNodes();
        if (EmptyValues.isEmpty(starts)) {
            violations.add(Violation.onNode(ViolationCode.MISSING_START, null, 0, 1, null));
        } else if (starts.size() > 1) {
            String allStartCodes = joinNodeCodes(starts);
            for (int i = 1; i < starts.size(); i++) {
                violations.add(Violation.onNode(
                        ViolationCode.MULTIPLE_START, starts.get(i).nodeCode(), starts.size(), 1, allStartCodes));
            }
        }
        for (NodeSpec start : starts) {
            if (!start.enabled()) {
                violations.add(Violation.onNode(ViolationCode.START_DISABLED, start.nodeCode()));
            }
        }

        List<NodeSpec> ends = indexed.endNodes();
        if (EmptyValues.isEmpty(ends)) {
            violations.add(Violation.onNode(ViolationCode.MISSING_END, null, 0, 1, null));
        } else if (ends.size() > 1) {
            String allEndCodes = joinNodeCodes(ends);
            for (int i = 1; i < ends.size(); i++) {
                violations.add(Violation.onNode(
                        ViolationCode.MULTIPLE_END, ends.get(i).nodeCode(), ends.size(), 1, allEndCodes));
            }
        }
        for (NodeSpec end : ends) {
            if (!end.enabled()) {
                violations.add(Violation.onNode(ViolationCode.END_DISABLED, end.nodeCode()));
            }
        }
    }

    private static List<EdgeSpec> validateEdges(
            List<EdgeSpec> edges, Map<String, NodeSpec> byCode, List<Violation> violations) {
        List<EdgeSpec> activeEdges = new ArrayList<>();
        for (EdgeSpec edge : edges) {
            if (edge == null) {
                continue;
            }
            NodeSpec fromNode = EmptyValues.hasText(edge.fromNodeCode()) ? byCode.get(edge.fromNodeCode()) : null;
            NodeSpec toNode = EmptyValues.hasText(edge.toNodeCode()) ? byCode.get(edge.toNodeCode()) : null;
            if (fromNode == null) {
                violations.add(Violation.onEdge(ViolationCode.EDGE_FROM_UNKNOWN, edge));
            }
            if (toNode == null) {
                violations.add(Violation.onEdge(ViolationCode.EDGE_TO_UNKNOWN, edge));
            }
            validateEdgeConditionExpr(edge, fromNode, violations);
            if (fromNode == null || toNode == null || !edge.enabled()) {
                continue;
            }
            if (!fromNode.enabled()) {
                violations.add(Violation.onEdge(ViolationCode.EDGE_FROM_DISABLED_NODE, edge));
            }
            if (!toNode.enabled()) {
                violations.add(Violation.onEdge(ViolationCode.EDGE_TO_DISABLED_NODE, edge));
            }
            if (fromNode.enabled() && toNode.enabled()) {
                activeEdges.add(edge);
            }
        }
        return activeEdges;
    }

    private static void validateEdgeConditionExpr(EdgeSpec edge, NodeSpec fromNode, List<Violation> violations) {
        String edgeType = normalizeUpper(edge.edgeType());
        if (EmptyValues.hasText(edgeType) && !VALID_EDGE_TYPES.contains(edgeType)) {
            violations.add(Violation.onEdge(ViolationCode.INVALID_EDGE_TYPE, edge));
        }
        if (fromNode != null
                && WorkflowEdgeType.FAILURE.code().equals(edgeType)
                && !EXECUTABLE_NODE_TYPES.contains(normalizeUpper(fromNode.nodeType()))) {
            violations.add(Violation.onEdge(ViolationCode.FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE, edge));
        }
        boolean hasExpr = EmptyValues.hasText(edge.conditionExpr());
        if (WorkflowEdgeType.CONDITION.code().equals(edgeType)) {
            if (!hasExpr) {
                violations.add(Violation.onEdge(ViolationCode.CONDITION_EXPR_REQUIRED, edge));
            }
        } else if (hasExpr) {
            violations.add(Violation.onEdge(ViolationCode.CONDITION_EXPR_FORBIDDEN_ON_NON_CONDITION, edge));
        }
    }

    private static ActiveGraph buildActiveGraph(Map<String, NodeSpec> byCode, List<EdgeSpec> activeEdges) {
        List<NodeSpec> activeNodes = new ArrayList<>();
        Map<String, List<String>> outgoing = new LinkedHashMap<>();
        Map<String, List<String>> incoming = new LinkedHashMap<>();
        Map<String, Integer> inDegree = new LinkedHashMap<>();
        Map<String, Integer> outDegree = new LinkedHashMap<>();
        for (NodeSpec node : byCode.values()) {
            if (!node.enabled()) {
                continue;
            }
            activeNodes.add(node);
            outgoing.put(node.nodeCode(), new ArrayList<>());
            incoming.put(node.nodeCode(), new ArrayList<>());
            inDegree.put(node.nodeCode(), 0);
            outDegree.put(node.nodeCode(), 0);
        }
        for (EdgeSpec edge : activeEdges) {
            outgoing.get(edge.fromNodeCode()).add(edge.toNodeCode());
            incoming.get(edge.toNodeCode()).add(edge.fromNodeCode());
            outDegree.merge(edge.fromNodeCode(), 1, Integer::sum);
            inDegree.merge(edge.toNodeCode(), 1, Integer::sum);
        }
        return new ActiveGraph(activeNodes, outgoing, incoming, inDegree, outDegree);
    }

    private static void detectCycles(ActiveGraph activeGraph, List<EdgeSpec> activeEdges, List<Violation> violations) {
        Set<String> selfLoopNodes = new HashSet<>();
        for (EdgeSpec edge : activeEdges) {
            if (edge.fromNodeCode().equals(edge.toNodeCode())) {
                selfLoopNodes.add(edge.fromNodeCode());
                violations.add(Violation.onSelfLoop(edge));
            }
        }

        Map<String, Integer> remainingInDegree = new LinkedHashMap<>(activeGraph.inDegree());
        Deque<String> queue = new ArrayDeque<>();
        for (Map.Entry<String, Integer> entry : remainingInDegree.entrySet()) {
            if (entry.getValue() == 0) {
                queue.add(entry.getKey());
            }
        }
        int visited = 0;
        while (EmptyValues.isNotEmpty(queue)) {
            String current = queue.poll();
            visited++;
            for (String next : activeGraph.outgoing().getOrDefault(current, List.of())) {
                int updated = remainingInDegree.get(next) - 1;
                remainingInDegree.put(next, updated);
                if (updated == 0) {
                    queue.add(next);
                }
            }
        }
        if (visited < remainingInDegree.size()) {
            for (Map.Entry<String, Integer> entry : remainingInDegree.entrySet()) {
                if (entry.getValue() > 0 && !selfLoopNodes.contains(entry.getKey())) {
                    violations.add(Violation.onNode(ViolationCode.CYCLE_DETECTED, entry.getKey()));
                }
            }
        }
    }

    /** 即使存量定义存在多个 END，仍沿全部启用 END 做反向可达性，确保死路节点能被完整诊断。 */
    private static void validateReachability(
            IndexedNodes indexed, ActiveGraph activeGraph, List<Violation> violations) {
        List<String> activeStartCodes = new ArrayList<>();
        for (NodeSpec start : indexed.startNodes()) {
            if (start.enabled()) {
                activeStartCodes.add(start.nodeCode());
            }
        }
        if (EmptyValues.isNotEmpty(activeStartCodes)) {
            Set<String> reachableFromStart = WorkflowGraphs.reachableFrom(activeStartCodes, activeGraph.outgoing());
            for (NodeSpec node : activeGraph.nodes()) {
                if (!reachableFromStart.contains(node.nodeCode())) {
                    violations.add(Violation.onNode(ViolationCode.UNREACHABLE_FROM_START, node.nodeCode()));
                }
            }
        }

        List<String> activeEndCodes = new ArrayList<>();
        for (NodeSpec end : indexed.endNodes()) {
            if (end.enabled()) {
                activeEndCodes.add(end.nodeCode());
            }
        }
        if (EmptyValues.isNotEmpty(activeEndCodes)) {
            Set<String> reachableToEnd = WorkflowGraphs.reachableFrom(activeEndCodes, activeGraph.incoming());
            for (NodeSpec node : activeGraph.nodes()) {
                if (!reachableToEnd.contains(node.nodeCode())) {
                    violations.add(Violation.onNode(ViolationCode.CANNOT_REACH_END, node.nodeCode()));
                }
            }
        }
    }

    private static void validateDegreesAndJoinConfig(ActiveGraph activeGraph, List<Violation> violations) {
        int activeExecutableCount = 0;
        for (NodeSpec node : activeGraph.nodes()) {
            String code = node.nodeCode();
            String type = normalizeUpper(node.nodeType());
            int inDeg = activeGraph.inDegree().getOrDefault(code, 0);
            int outDeg = activeGraph.outDegree().getOrDefault(code, 0);
            if (WorkflowNodeType.START.code().equals(type)) {
                validateStartDegrees(node, inDeg, outDeg, violations);
            } else if (WorkflowNodeType.END.code().equals(type)) {
                validateEndDegrees(node, inDeg, outDeg, violations);
            } else if (EXECUTABLE_NODE_TYPES.contains(type)) {
                activeExecutableCount++;
                validateExecutableDegrees(node, inDeg, outDeg, violations);
            } else if (WorkflowNodeType.GATEWAY.code().equals(type)) {
                validateGatewayDegreesAndJoin(node, inDeg, outDeg, violations);
            } else {
                forbidJoinConfig(node, violations);
            }
        }
        if (activeExecutableCount == 0) {
            violations.add(Violation.onNode(ViolationCode.MISSING_EXECUTABLE_NODE, null, 0, 1, null));
        }
    }

    private static void validateStartDegrees(NodeSpec node, int inDeg, int outDeg, List<Violation> violations) {
        if (inDeg != 0) {
            violations.add(Violation.onNode(ViolationCode.START_IN_DEGREE_INVALID, node.nodeCode(), inDeg, 0, null));
        }
        if (outDeg != 1) {
            violations.add(Violation.onNode(ViolationCode.START_OUT_DEGREE_INVALID, node.nodeCode(), outDeg, 1, null));
        }
        forbidJoinConfig(node, violations);
    }

    private static void validateEndDegrees(NodeSpec node, int inDeg, int outDeg, List<Violation> violations) {
        if (inDeg != 1) {
            violations.add(Violation.onNode(ViolationCode.END_IN_DEGREE_INVALID, node.nodeCode(), inDeg, 1, null));
        }
        if (outDeg != 0) {
            violations.add(Violation.onNode(ViolationCode.END_OUT_DEGREE_INVALID, node.nodeCode(), outDeg, 0, null));
        }
        forbidJoinConfig(node, violations);
    }

    private static void validateExecutableDegrees(NodeSpec node, int inDeg, int outDeg, List<Violation> violations) {
        if (inDeg != 1) {
            violations.add(
                    Violation.onNode(ViolationCode.EXECUTABLE_IN_DEGREE_INVALID, node.nodeCode(), inDeg, 1, null));
        }
        if (outDeg < 1) {
            violations.add(
                    Violation.onNode(ViolationCode.EXECUTABLE_OUT_DEGREE_INVALID, node.nodeCode(), outDeg, 1, null));
        }
        forbidJoinConfig(node, violations);
    }

    private static void validateGatewayDegreesAndJoin(
            NodeSpec node, int inDeg, int outDeg, List<Violation> violations) {
        boolean isFork = inDeg == 1 && outDeg >= 2;
        boolean isJoin = inDeg >= 2 && outDeg == 1;
        boolean isHybrid = inDeg >= 2 && outDeg >= 2;
        boolean isPassthrough = inDeg == 1 && outDeg == 1;
        if (isFork) {
            forbidJoinConfig(node, violations);
            return;
        }
        if (isJoin) {
            requireValidJoinConfig(node, inDeg, violations);
            return;
        }
        if (isHybrid) {
            violations.add(
                    Violation.onNode(ViolationCode.GATEWAY_HYBRID_FORBIDDEN, node.nodeCode(), inDeg, outDeg, null));
            return;
        }
        if (isPassthrough) {
            violations.add(Violation.onNode(
                    ViolationCode.GATEWAY_PASSTHROUGH_FORBIDDEN, node.nodeCode(), inDeg, outDeg, null));
            forbidJoinConfig(node, violations);
            return;
        }
        violations.add(Violation.onNode(ViolationCode.GATEWAY_DEGREE_INVALID, node.nodeCode(), inDeg, outDeg, null));
        if (inDeg < 2) {
            forbidJoinConfig(node, violations);
        }
    }

    private static void forbidJoinConfig(NodeSpec node, List<Violation> violations) {
        Map<?, ?> params = parseNodeParams(node.nodeParams());
        if (hasConfiguredValue(params.get("joinMode"))) {
            violations.add(Violation.onNode(ViolationCode.JOIN_MODE_FORBIDDEN_ON_NON_JOIN, node.nodeCode()));
        }
        if (hasConfiguredValue(params.get("joinThreshold"))) {
            violations.add(Violation.onNode(ViolationCode.JOIN_THRESHOLD_FORBIDDEN_ON_NON_JOIN, node.nodeCode()));
        }
    }

    private static void requireValidJoinConfig(NodeSpec node, int inDeg, List<Violation> violations) {
        Map<?, ?> params = parseNodeParams(node.nodeParams());
        Object rawMode = params.get("joinMode");
        if (!hasConfiguredValue(rawMode)) {
            violations.add(Violation.onNode(ViolationCode.JOIN_MODE_REQUIRED, node.nodeCode()));
            return;
        }
        String joinMode = normalizeUpper(rawMode.toString());
        if (!VALID_JOIN_MODES.contains(joinMode)) {
            violations.add(Violation.onNode(ViolationCode.JOIN_MODE_INVALID, node.nodeCode(), 0, 0, joinMode));
            return;
        }
        if (!WorkflowJoinMode.N_OF.code().equals(joinMode)) {
            return;
        }
        Integer parsed = WorkflowJoinThreshold.parse(params.get("joinThreshold"));
        int threshold = parsed == null ? -1 : parsed;
        if (threshold < 1 || threshold > inDeg) {
            violations.add(
                    Violation.onNode(ViolationCode.JOIN_THRESHOLD_INVALID, node.nodeCode(), threshold, inDeg, null));
        }
    }

    private static boolean hasConfiguredValue(Object value) {
        return value != null && EmptyValues.hasText(value.toString());
    }

    private static Map<?, ?> parseNodeParams(String nodeParams) {
        if (!EmptyValues.hasText(nodeParams)) {
            return Map.of();
        }
        try {
            Map<?, ?> parsed = JsonUtils.fromJson(nodeParams, Map.class);
            return parsed == null ? Map.of() : parsed;
        } catch (IllegalArgumentException ignored) {
            return Map.of();
        }
    }

    private static String normalizeUpper(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String joinNodeCodes(List<NodeSpec> nodes) {
        List<String> codes = new ArrayList<>(nodes.size());
        for (NodeSpec node : nodes) {
            codes.add(node.nodeCode());
        }
        return codes.toString();
    }

    private record IndexedNodes(Map<String, NodeSpec> byCode, List<NodeSpec> startNodes, List<NodeSpec> endNodes) {}

    private record ActiveGraph(
            List<NodeSpec> nodes,
            Map<String, List<String>> outgoing,
            Map<String, List<String>> incoming,
            Map<String, Integer> inDegree,
            Map<String, Integer> outDegree) {}
}
