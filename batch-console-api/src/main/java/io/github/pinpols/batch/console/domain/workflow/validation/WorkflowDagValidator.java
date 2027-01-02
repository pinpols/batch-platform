package io.github.pinpols.batch.console.domain.workflow.validation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.WorkflowEdgeType;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.EdgeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.NodeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.Violation;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest.EdgeItem;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest.NodeItem;

/**
 * Workflow DAG designer 全量替换的 BE 回退拓扑校验。
 *
 * <p>委托 {@link WorkflowTopologyValidator} 执行单入口/单出口/显式分叉汇聚拓扑与度数校验，并在其前后补充请求规模上限、已退役节点类型与 JOB 关联编码检查。
 */
@Component
@RequiredArgsConstructor
public class WorkflowDagValidator {

    /** 单流程作业节点上限（不含 START / END / GATEWAY / WAIT 等控制节点）。 */
    public static final int MAX_JOB_NODES = 300;

    /** 总节点数安全上限（为 300 个作业节点预留充足分叉/汇聚网关与边界节点空间，防恶意超大输入）。 */
    public static final int MAX_NODES = 650;

    /**
     * 校验全量替换请求的 DAG 拓扑 + 引用完整性（不限制存量 TASK 节点，供拓扑契约复用）。
     *
     * @param tenantId 已解析的租户 id(由 caller 走 tenantGuard 拿到)
     * @param request 完整的 (definition + nodes + edges)
     */
    public void validate(String tenantId, WorkflowDefinitionSaveRequest request) {
        validateInternal(request, null);
    }

    /**
     * 写入路径专用校验：仅允许保留 {@code retainedLegacyTaskCodes} 中的存量 TASK 节点，禁止新建或复制新增 TASK 节点。
     *
     * @param tenantId 已解析的租户 id
     * @param request 完整的 (definition + nodes + edges)
     * @param retainedLegacyTaskCodes 当前定义已持久化的存量 TASK 节点编码集合（新建时传空集）
     */
    public void validateForWrite(
            String tenantId, WorkflowDefinitionSaveRequest request, Set<String> retainedLegacyTaskCodes) {
        Set<String> allowedTaskCodes = retainedLegacyTaskCodes == null ? Set.of() : retainedLegacyTaskCodes;
        validateInternal(request, allowedTaskCodes);
    }

    private void validateInternal(WorkflowDefinitionSaveRequest request, Set<String> retainedLegacyTaskCodes) {
        List<NodeItem> nodes = request.getNodes() == null ? List.of() : request.getNodes();
        List<EdgeItem> edges = request.getEdges() == null ? List.of() : request.getEdges();

        long jobNodeCount = nodes.stream()
                .filter(n -> WorkflowNodeType.JOB.code().equalsIgnoreCase(n.getNodeType()))
                .count();
        if (jobNodeCount > MAX_JOB_NODES) {
            throw BizException.of(
                    ResultCode.VALIDATION_ERROR, "error.workflow.dag.too_many_job_nodes", jobNodeCount, MAX_JOB_NODES);
        }
        if (nodes.size() > MAX_NODES) {
            throw BizException.of(
                    ResultCode.VALIDATION_ERROR, "error.workflow.dag.too_many_nodes", nodes.size(), MAX_NODES);
        }

        validateRetiredNodeTypes(nodes, retainedLegacyTaskCodes);

        List<NodeSpec> nodeSpecs = toNodeSpecs(nodes);
        List<EdgeSpec> edgeSpecs = toEdgeSpecs(edges);
        List<Violation> violations = WorkflowTopologyValidator.validate(nodeSpecs, edgeSpecs);
        if (!violations.isEmpty()) {
            throw toBizException(violations.getFirst());
        }

        validateExecutableNonFailureOutgoing(nodeSpecs, edgeSpecs);
        validateJobReferences(nodes);
    }

    private void validateExecutableNonFailureOutgoing(List<NodeSpec> nodes, List<EdgeSpec> edges) {
        Map<String, Integer> nonFailureOut = new LinkedHashMap<>();
        for (EdgeSpec edge : edges) {
            if (!edge.enabled()) {
                continue;
            }
            String edgeType =
                    edge.edgeType() == null ? "" : edge.edgeType().trim().toUpperCase(Locale.ROOT);
            if (!WorkflowEdgeType.FAILURE.code().equals(edgeType)) {
                nonFailureOut.merge(edge.fromNodeCode(), 1, Integer::sum);
            }
        }
        for (NodeSpec node : nodes) {
            if (!node.enabled()) {
                continue;
            }
            String type = node.nodeType() == null ? "" : node.nodeType().trim().toUpperCase(Locale.ROOT);
            boolean executable = WorkflowNodeType.JOB.code().equals(type)
                    || WorkflowNodeType.WAIT.code().equals(type)
                    || WorkflowNodeType.TASK.code().equals(type);
            if (executable && nonFailureOut.getOrDefault(node.nodeCode(), 0) < 1) {
                throw BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.executable_requires_non_failure_outgoing",
                        node.nodeCode());
            }
        }
    }

    private void validateRetiredNodeTypes(List<NodeItem> nodes, Set<String> retainedLegacyTaskCodes) {
        for (NodeItem node : nodes) {
            String type = node.getNodeType();
            if ("APPROVAL".equalsIgnoreCase(type)) {
                throw BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.common.invalid_argument_detail",
                        "workflow APPROVAL nodes are not supported");
            }
            if ("FILE_STEP".equalsIgnoreCase(type)) {
                throw BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.file_step_retired", node.getNodeCode());
            }
            boolean isNewTaskNode = retainedLegacyTaskCodes != null
                    && WorkflowNodeType.TASK.code().equalsIgnoreCase(type)
                    && !retainedLegacyTaskCodes.contains(node.getNodeCode());
            if (isNewTaskNode) {
                throw BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.task_retired", node.getNodeCode());
            }
        }
    }

    private void validateJobReferences(List<NodeItem> nodes) {
        for (NodeItem node : nodes) {
            if (!WorkflowNodeType.JOB.code().equalsIgnoreCase(node.getNodeType())) {
                continue;
            }
            if (EmptyValues.isBlank(node.getRelatedJobCode())) {
                throw BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.job_related_code_missing", node.getNodeCode());
            }
        }
    }

    private static List<NodeSpec> toNodeSpecs(List<NodeItem> nodes) {
        List<NodeSpec> specs = new ArrayList<>(nodes.size());
        for (NodeItem node : nodes) {
            boolean enabled = !Boolean.FALSE.equals(node.getEnabled());
            specs.add(new NodeSpec(node.getNodeCode(), node.getNodeType(), node.getNodeParams(), enabled));
        }
        return specs;
    }

    private static List<EdgeSpec> toEdgeSpecs(List<EdgeItem> edges) {
        List<EdgeSpec> specs = new ArrayList<>(edges.size());
        for (int i = 0; i < edges.size(); i++) {
            EdgeItem edge = edges.get(i);
            boolean enabled = !Boolean.FALSE.equals(edge.getEnabled());
            specs.add(new EdgeSpec(
                    i,
                    edge.getFromNodeCode(),
                    edge.getToNodeCode(),
                    edge.getEdgeType(),
                    edge.getConditionExpr(),
                    enabled));
        }
        return specs;
    }

    private static BizException toBizException(Violation violation) {
        return switch (violation.code()) {
            case DUPLICATE_NODE_CODE ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.duplicate_node_code", violation.nodeCode());
            case INVALID_NODE_TYPE ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.invalid_node_type",
                        violation.nodeCode(),
                        violation.detail());
            case INVALID_EDGE_TYPE ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.invalid_edge_type",
                        violation.fromNodeCode(),
                        violation.toNodeCode(),
                        violation.edgeType());
            case MISSING_START ->
                BizException.of(ResultCode.VALIDATION_ERROR, "error.workflow.dag.start_count_invalid", 0);
            case MULTIPLE_START ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.start_count_invalid", violation.actual());
            case START_DISABLED ->
                BizException.of(ResultCode.VALIDATION_ERROR, "error.workflow.dag.start_disabled", violation.nodeCode());
            case MISSING_END -> BizException.of(ResultCode.VALIDATION_ERROR, "error.workflow.dag.missing_end");
            case MULTIPLE_END ->
                BizException.of(ResultCode.VALIDATION_ERROR, "error.workflow.dag.multiple_end", violation.actual());
            case END_DISABLED ->
                BizException.of(ResultCode.VALIDATION_ERROR, "error.workflow.dag.end_disabled", violation.nodeCode());
            case MISSING_EXECUTABLE_NODE ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.common.invalid_argument_detail",
                        "workflow DAG must contain at least one executable node (JOB/TASK/WAIT)");
            case EDGE_FROM_UNKNOWN ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.edge_from_unknown",
                        violation.fromNodeCode(),
                        violation.toNodeCode());
            case EDGE_TO_UNKNOWN ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.edge_to_unknown",
                        violation.fromNodeCode(),
                        violation.toNodeCode());
            case EDGE_FROM_DISABLED_NODE ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.edge_from_disabled_node",
                        violation.fromNodeCode(),
                        violation.toNodeCode());
            case EDGE_TO_DISABLED_NODE ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.edge_to_disabled_node",
                        violation.fromNodeCode(),
                        violation.toNodeCode());
            case CONDITION_EXPR_REQUIRED ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.condition_expr_required",
                        violation.fromNodeCode(),
                        violation.toNodeCode());
            case CONDITION_EXPR_FORBIDDEN_ON_NON_CONDITION ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.condition_expr_forbidden_on_non_condition",
                        violation.fromNodeCode(),
                        violation.toNodeCode());
            case FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.failure_edge_forbidden_from_non_executable",
                        violation.fromNodeCode(),
                        violation.toNodeCode());
            case SELF_LOOP, CYCLE_DETECTED ->
                BizException.of(ResultCode.VALIDATION_ERROR, "error.workflow.dag.cycle_detected", violation.nodeCode());
            case UNREACHABLE_FROM_START ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.node_unreachable", violation.nodeCode());
            case CANNOT_REACH_END ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.node_cannot_reach_end", violation.nodeCode());
            case START_IN_DEGREE_INVALID, START_OUT_DEGREE_INVALID ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.start_degree_invalid", violation.nodeCode());
            case END_IN_DEGREE_INVALID, END_OUT_DEGREE_INVALID ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR, "error.workflow.dag.end_degree_invalid", violation.nodeCode());
            case EXECUTABLE_IN_DEGREE_INVALID, EXECUTABLE_OUT_DEGREE_INVALID ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.executable_degree_invalid",
                        violation.nodeCode());
            case GATEWAY_HYBRID_FORBIDDEN ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.gateway_hybrid_forbidden",
                        violation.nodeCode(),
                        violation.actual(),
                        violation.expected());
            case GATEWAY_PASSTHROUGH_FORBIDDEN ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.gateway_passthrough_forbidden",
                        violation.nodeCode());
            case GATEWAY_DEGREE_INVALID ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.gateway_degree_invalid",
                        violation.nodeCode(),
                        violation.actual(),
                        violation.expected());
            case JOIN_MODE_REQUIRED, JOIN_MODE_INVALID ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.gateway_join_mode_missing",
                        violation.nodeCode());
            case JOIN_MODE_FORBIDDEN_ON_NON_JOIN, JOIN_THRESHOLD_FORBIDDEN_ON_NON_JOIN ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.join_config_forbidden_on_non_join",
                        violation.nodeCode());
            case JOIN_THRESHOLD_INVALID ->
                BizException.of(
                        ResultCode.VALIDATION_ERROR,
                        "error.workflow.dag.gateway_join_threshold_invalid",
                        violation.nodeCode(),
                        violation.actual(),
                        violation.expected());
        };
    }
}
