package io.github.pinpols.batch.console.infrastructure.workflow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.EdgeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.NodeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.Violation;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.workflow.application.WorkflowDefinitionService.DagValidationResult;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowNodeEntity;

/**
 * 负责已保存工作流的 DAG 诊断。
 *
 * <p>拓扑与度数规则统一委托 {@link WorkflowTopologyValidator}，并将结构违规与 JOB 引用检查转换为可供 Console 定位节点/边的结构化 findings；它不修改定义或发布事件。
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PUBLIC)
public final class WorkflowDefinitionDagInspector {

    private final JobDefinitionMapper jobDefinitionMapper;

    /** 发布入口复用诊断规则；草稿是否发布由拥有事务的调用方裁定。 */
    public void requireExecutableJobReferences(String tenantId, List<WorkflowNodeEntity> nodes) {
        List<DagValidationResult.Finding> findings = new ArrayList<>();
        validateJobNodeReferences(findings, tenantId, nodes);
        throwIfErrorFindings(findings);
    }

    /** 启用定义或开启调度前复核已保存拓扑与 JOB 引用，防止存量不合规定义绕过保存校验被直接启用。 */
    public void requireValidDag(String tenantId, List<WorkflowNodeEntity> nodes, List<WorkflowEdgeEntity> edges) {
        List<DagValidationResult.Finding> findings = inspect(tenantId, nodes, edges);
        throwIfErrorFindings(findings);
    }

    private static void throwIfErrorFindings(List<DagValidationResult.Finding> findings) {
        for (DagValidationResult.Finding finding : findings) {
            if (DagValidationResult.Finding.LEVEL_ERROR.equals(finding.level())) {
                throw BizException.of(
                        ResultCode.VALIDATION_ERROR, ResultCode.VALIDATION_ERROR.detailKey(), finding.message());
            }
        }
    }

    public List<DagValidationResult.Finding> inspect(
            String tenantId, List<WorkflowNodeEntity> nodes, List<WorkflowEdgeEntity> edges) {
        List<WorkflowNodeEntity> safeNodes = nodes == null ? List.of() : nodes;
        List<WorkflowEdgeEntity> safeEdges = edges == null ? List.of() : edges;

        List<DagValidationResult.Finding> findings = new ArrayList<>();
        List<Violation> violations = WorkflowTopologyValidator.validate(toNodeSpecs(safeNodes), toEdgeSpecs(safeEdges));
        for (Violation violation : violations) {
            findings.add(toFinding(violation));
        }
        validateJobNodeReferences(findings, tenantId, safeNodes);
        return findings;
    }

    // 仅对启用中的 JOB 节点校验关联 job_definition（禁用业务节点不参与执行，但禁用边界与悬空边已由拓扑内核阻断）。
    private void validateJobNodeReferences(
            List<DagValidationResult.Finding> findings, String tenantId, List<WorkflowNodeEntity> nodes) {
        List<WorkflowNodeEntity> enabledJobNodes = new ArrayList<>();
        Set<String> jobCodes = new LinkedHashSet<>();
        for (WorkflowNodeEntity node : nodes) {
            if (Boolean.FALSE.equals(node.getEnabled()) || !"JOB".equalsIgnoreCase(node.getNodeType())) {
                continue;
            }
            String jobCode = node.getRelatedJobCode();
            if (EmptyValues.isBlank(jobCode)) {
                findings.add(DagValidationResult.Finding.error(
                        "JOB_REF_MISSING",
                        "JOB node missing related_job_code: " + node.getNodeCode(),
                        node.getNodeCode(),
                        null));
                continue;
            }
            enabledJobNodes.add(node);
            jobCodes.add(jobCode);
        }
        if (EmptyValues.isEmpty(jobCodes)) {
            return;
        }
        Map<String, Boolean> enabledByCode = new HashMap<>();
        List<JobDefinitionMapper.JobDefinitionCodeStatus> statuses =
                jobDefinitionMapper.selectCodeStatusesByTenantAndJobCodes(tenantId, jobCodes);
        if (statuses != null) {
            for (JobDefinitionMapper.JobDefinitionCodeStatus status : statuses) {
                if (status != null && status.jobCode() != null) {
                    enabledByCode.put(status.jobCode(), status.enabled());
                }
            }
        }
        for (WorkflowNodeEntity node : enabledJobNodes) {
            String jobCode = node.getRelatedJobCode();
            if (!enabledByCode.containsKey(jobCode)) {
                findings.add(DagValidationResult.Finding.error(
                        "JOB_REF_NOT_FOUND",
                        "JOB node " + node.getNodeCode() + " references non-existent job_definition: " + jobCode,
                        node.getNodeCode(),
                        null));
                continue;
            }
            if (!Boolean.TRUE.equals(enabledByCode.get(jobCode))) {
                findings.add(DagValidationResult.Finding.error(
                        "JOB_REF_DISABLED",
                        "JOB node " + node.getNodeCode() + " references disabled job_definition: " + jobCode,
                        node.getNodeCode(),
                        null));
            }
        }
    }

    private static List<NodeSpec> toNodeSpecs(List<WorkflowNodeEntity> nodes) {
        List<NodeSpec> specs = new ArrayList<>(nodes.size());
        for (WorkflowNodeEntity node : nodes) {
            boolean enabled = !Boolean.FALSE.equals(node.getEnabled());
            specs.add(new NodeSpec(node.getNodeCode(), node.getNodeType(), node.getNodeParams(), enabled));
        }
        return specs;
    }

    private static List<EdgeSpec> toEdgeSpecs(List<WorkflowEdgeEntity> edges) {
        List<EdgeSpec> specs = new ArrayList<>(edges.size());
        for (int i = 0; i < edges.size(); i++) {
            WorkflowEdgeEntity edge = edges.get(i);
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

    private static DagValidationResult.Finding toFinding(Violation v) {
        String edgeId = edgeIdOf(v);
        return switch (v.code()) {
            case DUPLICATE_NODE_CODE ->
                DagValidationResult.Finding.error(
                        "DUPLICATE_NODE_CODE", "Duplicate node_code: " + v.nodeCode(), v.nodeCode(), null);
            case INVALID_NODE_TYPE ->
                DagValidationResult.Finding.error(
                        "INVALID_NODE_TYPE",
                        "Unsupported node_type '" + v.detail() + "' on node: " + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case INVALID_EDGE_TYPE ->
                DagValidationResult.Finding.error(
                        "INVALID_EDGE_TYPE",
                        "Unsupported edge_type '" + v.edgeType() + "' on edge: " + v.fromNodeCode() + " -> "
                                + v.toNodeCode(),
                        null,
                        edgeId);
            case MISSING_START -> DagValidationResult.Finding.error("MISSING_START", "Missing START node", null, null);
            case MULTIPLE_START ->
                DagValidationResult.Finding.error(
                        "MULTIPLE_START", "Multiple START nodes found: " + v.detail(), v.nodeCode(), null);
            case START_DISABLED ->
                DagValidationResult.Finding.error(
                        "START_DISABLED", "START node must be enabled: " + v.nodeCode(), v.nodeCode(), null);
            case MISSING_END -> DagValidationResult.Finding.error("MISSING_END", "Missing END node", null, null);
            case MULTIPLE_END ->
                DagValidationResult.Finding.error(
                        "MULTIPLE_END", "Multiple END nodes found: " + v.detail(), v.nodeCode(), null);
            case END_DISABLED ->
                DagValidationResult.Finding.error(
                        "END_DISABLED", "END node must be enabled: " + v.nodeCode(), v.nodeCode(), null);
            case MISSING_EXECUTABLE_NODE ->
                DagValidationResult.Finding.error(
                        "MISSING_EXECUTABLE_NODE",
                        "Workflow DAG must contain at least one enabled executable node (JOB/WAIT/TASK)",
                        null,
                        null);
            case EDGE_FROM_UNKNOWN ->
                DagValidationResult.Finding.error(
                        "EDGE_SOURCE_MISSING",
                        "Edge references non-existent source node: " + v.fromNodeCode(),
                        null,
                        edgeId);
            case EDGE_TO_UNKNOWN ->
                DagValidationResult.Finding.error(
                        "EDGE_TARGET_MISSING",
                        "Edge references non-existent target node: " + v.toNodeCode(),
                        null,
                        edgeId);
            case EDGE_FROM_DISABLED_NODE ->
                DagValidationResult.Finding.error(
                        "EDGE_SOURCE_DISABLED",
                        "Enabled edge references disabled source node: " + v.fromNodeCode() + " -> " + v.toNodeCode(),
                        v.fromNodeCode(),
                        edgeId);
            case EDGE_TO_DISABLED_NODE ->
                DagValidationResult.Finding.error(
                        "EDGE_TARGET_DISABLED",
                        "Enabled edge references disabled target node: " + v.fromNodeCode() + " -> " + v.toNodeCode(),
                        v.toNodeCode(),
                        edgeId);
            case CONDITION_EXPR_REQUIRED ->
                DagValidationResult.Finding.error(
                        "EDGE_CONDITION_MISSING_EXPR",
                        "CONDITION edge missing condition_expr: " + v.fromNodeCode() + " -> " + v.toNodeCode(),
                        null,
                        edgeId);
            case CONDITION_EXPR_FORBIDDEN_ON_NON_CONDITION ->
                DagValidationResult.Finding.error(
                        "EDGE_CONDITION_EXPR_FORBIDDEN",
                        "Non-CONDITION edge must not carry condition_expr: " + v.fromNodeCode() + " -> "
                                + v.toNodeCode(),
                        null,
                        edgeId);
            case FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE ->
                DagValidationResult.Finding.error(
                        "EDGE_FAILURE_SOURCE_INVALID",
                        "FAILURE edge is only allowed from executable nodes (JOB/WAIT/TASK): " + v.fromNodeCode()
                                + " -> " + v.toNodeCode(),
                        null,
                        edgeId);
            case SELF_LOOP ->
                DagValidationResult.Finding.error(
                        "CYCLE_DETECTED", "Self-loop detected on node: " + v.nodeCode(), v.nodeCode(), edgeId);
            case CYCLE_DETECTED ->
                DagValidationResult.Finding.error(
                        "CYCLE_DETECTED",
                        "Cycle detected in workflow DAG (node still has incoming edges)",
                        v.nodeCode(),
                        null);
            case UNREACHABLE_FROM_START ->
                DagValidationResult.Finding.error(
                        "UNREACHABLE_FROM_START", "Node not reachable from START: " + v.nodeCode(), v.nodeCode(), null);
            case CANNOT_REACH_END ->
                DagValidationResult.Finding.error(
                        "CANNOT_REACH_END", "Node cannot reach END: " + v.nodeCode(), v.nodeCode(), null);
            case START_IN_DEGREE_INVALID, START_OUT_DEGREE_INVALID ->
                DagValidationResult.Finding.error(
                        "START_DEGREE_INVALID",
                        "START node must have 0 incoming and 1 outgoing active edges: " + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case END_IN_DEGREE_INVALID, END_OUT_DEGREE_INVALID ->
                DagValidationResult.Finding.error(
                        "END_DEGREE_INVALID",
                        "END node must have 1 incoming and 0 outgoing active edges: " + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case EXECUTABLE_IN_DEGREE_INVALID, EXECUTABLE_OUT_DEGREE_INVALID ->
                DagValidationResult.Finding.error(
                        "EXECUTABLE_DEGREE_INVALID",
                        "Executable node must have 1 incoming and >=1 outgoing active edges: " + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case GATEWAY_HYBRID_FORBIDDEN ->
                DagValidationResult.Finding.error(
                        "GATEWAY_HYBRID_FORBIDDEN",
                        "GATEWAY cannot both join (" + v.actual() + " in) and fork (" + v.expected() + " out): "
                                + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case GATEWAY_PASSTHROUGH_FORBIDDEN ->
                DagValidationResult.Finding.error(
                        "GATEWAY_PASSTHROUGH_FORBIDDEN",
                        "GATEWAY cannot be a pass-through (1 in, 1 out): " + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case GATEWAY_DEGREE_INVALID ->
                DagValidationResult.Finding.error(
                        "GATEWAY_DEGREE_INVALID",
                        "GATEWAY has invalid degrees (in=" + v.actual() + ", out=" + v.expected() + "): "
                                + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case JOIN_MODE_REQUIRED ->
                DagValidationResult.Finding.error(
                        "GATEWAY_JOIN_MODE_REQUIRED",
                        "Join GATEWAY requires explicit joinMode (ALL, ANY, or N_OF): " + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case JOIN_MODE_INVALID ->
                DagValidationResult.Finding.error(
                        "GATEWAY_JOIN_MODE_INVALID",
                        "Join GATEWAY has invalid joinMode '" + v.detail() + "': " + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case JOIN_MODE_FORBIDDEN_ON_NON_JOIN, JOIN_THRESHOLD_FORBIDDEN_ON_NON_JOIN ->
                DagValidationResult.Finding.error(
                        "JOIN_CONFIG_FORBIDDEN_ON_NON_JOIN",
                        "Non-join node must not configure joinMode or joinThreshold: " + v.nodeCode(),
                        v.nodeCode(),
                        null);
            case JOIN_THRESHOLD_INVALID ->
                DagValidationResult.Finding.error(
                        "GATEWAY_JOIN_THRESHOLD_INVALID",
                        "Join GATEWAY N_OF threshold " + v.actual() + " out of range 1.." + v.expected() + ": "
                                + v.nodeCode(),
                        v.nodeCode(),
                        null);
        };
    }

    private static String edgeIdOf(Violation v) {
        if (v.fromNodeCode() == null && v.toNodeCode() == null) {
            return null;
        }
        return v.fromNodeCode() + "-" + v.toNodeCode() + "-" + v.edgeType();
    }
}
