package io.github.pinpols.batch.orchestrator.application.service.workflow;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.constants.NodeOutputKeys;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.validation.WorkflowGraphs;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.EdgeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.NodeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.Violation;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowValidationResult.ValidationIssue;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;
import io.github.pinpols.batch.orchestrator.domain.workflow.CrossDayDependencySpec;
import io.github.pinpols.batch.orchestrator.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowNodeMapper;

/**
 * ADR-025 / WF-END-03 — Workflow 静态与启动准入校验器。
 *
 * <p>{@link #validate(Long)} 与 {@link #validate(List, List)} 用于 Orchestrator 启动/恢复/重跑准入与后台 reconciler 巡检：
 * 拓扑、起止唯一性、可执行节点数、度数表、网关角色、汇聚配置与条件边规则统一委托 {@link WorkflowTopologyValidator}，无旧版本豁免；同时保留 Orchestrator
 * 专属的 DSL 引用（V4）、跨日依赖（V6/V7）、WAIT Sensor 校验、JOB 定义存在性（JOB_REF_*）、输出契约（V5/V8/V12）与日历/时区一致性（V15）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowGraphValidator {

    private static final Pattern DSL_OUTPUT_KEY_REF = Pattern.compile("\\$\\.nodes\\.(\\w+)\\.output\\.(\\w+)");
    private static final TypeReference<List<CrossDayDependencySpec>> SPEC_LIST_TYPE = new TypeReference<>() {};
    private static final int MAX_RANGE_DAYS = 90;

    /**
     * 节点产出 {@code fileId} 的 orchestrator 侧局部常量。
     */
    private static final String KEY_FILE_ID = "fileId";

    private static final String CODE_TOPOLOGY_STRUCTURE = "V11";
    private static final String CODE_EDGE_REFERENCE = "V14";
    private static final String CODE_EDGE_CONDITION = "V17";
    private static final String EDGE_ARROW = " -> ";

    private static final Map<String, Set<String>> KNOWN_OUTPUT_CONTRACT_BY_JOB_TYPE = Map.of(
            "IMPORT",
                    Set.of(
                            KEY_FILE_ID,
                            "recordCount",
                            "parsedCount",
                            "validatedCount",
                            "skippedCount",
                            "bizDate",
                            NodeOutputKeys.INPUT_COUNT,
                            NodeOutputKeys.OUTPUT_COUNT),
            "EXPORT",
                    Set.of(
                            KEY_FILE_ID,
                            "objectName",
                            "recordCount",
                            "fileSizeBytes",
                            "checksumValue",
                            "bizDate",
                            "checksumType",
                            NodeOutputKeys.INPUT_COUNT,
                            NodeOutputKeys.OUTPUT_COUNT),
            "PROCESS",
                    Set.of(
                            "processedCount",
                            "stagedCount",
                            "publishedCount",
                            NodeOutputKeys.BATCH_KEY,
                            "highWaterMarkOut",
                            NodeOutputKeys.INPUT_COUNT,
                            NodeOutputKeys.OUTPUT_COUNT),
            "DISPATCH", Set.of(KEY_FILE_ID, "receiptCode", "receiptStatus", "externalRequestId", "channelCode"));

    private final WorkflowNodeMapper workflowNodeMapper;
    private final WorkflowEdgeMapper workflowEdgeMapper;
    private final JobDefinitionMapper jobDefinitionMapper;
    private final WorkflowWaitSensorSpecValidator waitSensorSpecValidator;

    public WorkflowValidationResult validate(Long workflowDefinitionId) {
        if (workflowDefinitionId == null) {
            return WorkflowValidationResult.clean();
        }
        return validate(
                workflowNodeMapper.selectAllByWorkflowDefinitionId(workflowDefinitionId),
                workflowEdgeMapper.selectAllByWorkflowDefinitionId(workflowDefinitionId));
    }

    /**
     * 校验运行态冻结图是否满足统一拓扑契约；缺失冻结图或解析失败时拒绝继续执行，禁止回退读取当前可变定义。
     */
    public void requireValidRunTopology(WorkflowRunEntity run) {
        if (run == null || !WorkflowLaunchSnapshotSupport.snapshotHasFrozenGraph(run.getExecutionSnapshot())) {
            throw BizException.of(ResultCode.BUSINESS_ERROR, "error.workflow.definition_invalid");
        }
        WorkflowRunExecutionSnapshot snapshot;
        try {
            snapshot = WorkflowRunExecutionSnapshot.from(run);
        } catch (BizException invalidSnapshot) {
            throw BizException.of(ResultCode.BUSINESS_ERROR, "error.workflow.definition_invalid");
        }
        if (snapshot == null) {
            throw BizException.of(ResultCode.BUSINESS_ERROR, "error.workflow.definition_invalid");
        }
        List<Violation> topologyViolations =
                WorkflowTopologyValidator.validate(toNodeSpecs(snapshot.nodes()), toEdgeSpecs(snapshot.edges()));
        if (!topologyViolations.isEmpty()) {
            throw BizException.of(ResultCode.BUSINESS_ERROR, "error.workflow.definition_invalid");
        }
    }

    /** 复用调用方在同一事务内已加载的节点与边，避免启动路径重复读取图定义。 */
    public WorkflowValidationResult validate(List<WorkflowNodeEntity> nodeRows, List<WorkflowEdgeEntity> edgeRows) {
        List<WorkflowNodeEntity> nodes = nullToEmpty(nodeRows);
        List<WorkflowEdgeEntity> edges = nullToEmpty(edgeRows);

        List<ValidationIssue> errors = new ArrayList<>();
        List<ValidationIssue> warnings = new ArrayList<>();

        List<Violation> topologyViolations = WorkflowTopologyValidator.validate(toNodeSpecs(nodes), toEdgeSpecs(edges));
        for (Violation violation : topologyViolations) {
            errors.add(toValidationIssue(violation));
        }

        Map<String, WorkflowNodeEntity> byCode = indexNodesByCode(nodes);
        validateDslNodeRefs(byCode, errors);
        validateDependencySpecifications(byCode, errors);

        Map<String, JobDefinitionView> jobDefByCode = loadJobDefinitions(byCode, errors);
        Set<String> optionalNodes = collectOptionalNodes(byCode);
        validateOutputContracts(byCode, jobDefByCode, optionalNodes, errors, warnings);
        validateCalendarTimezoneConsistency(byCode.values(), jobDefByCode, warnings);

        return WorkflowValidationResult.builder()
                .errors(errors)
                .warnings(warnings)
                .build();
    }

    private static List<NodeSpec> toNodeSpecs(List<WorkflowNodeEntity> nodes) {
        List<NodeSpec> specs = new ArrayList<>(nodes.size());
        for (WorkflowNodeEntity node : nodes) {
            if (node == null) {
                continue;
            }
            boolean enabled = !Boolean.FALSE.equals(node.getEnabled());
            specs.add(new NodeSpec(node.getNodeCode(), node.getNodeType(), node.getNodeParams(), enabled));
        }
        return specs;
    }

    private static List<EdgeSpec> toEdgeSpecs(List<WorkflowEdgeEntity> edges) {
        List<EdgeSpec> specs = new ArrayList<>(edges.size());
        for (int i = 0; i < edges.size(); i++) {
            WorkflowEdgeEntity edge = edges.get(i);
            if (edge == null) {
                continue;
            }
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

    private ValidationIssue toValidationIssue(Violation v) {
        return switch (v.code()) {
            case DUPLICATE_NODE_CODE -> issue("V13", "duplicate node_code", v.nodeCode());
            case EDGE_FROM_UNKNOWN ->
                issue(
                        CODE_EDGE_REFERENCE,
                        "edge from_node_code references missing node: " + v.fromNodeCode(),
                        v.fromNodeCode());
            case EDGE_TO_UNKNOWN ->
                issue(
                        CODE_EDGE_REFERENCE,
                        "edge to_node_code references missing node: " + v.toNodeCode(),
                        v.toNodeCode());
            case EDGE_FROM_DISABLED_NODE ->
                issue(
                        CODE_EDGE_REFERENCE,
                        "enabled edge references disabled source node: "
                                + v.fromNodeCode()
                                + EDGE_ARROW
                                + v.toNodeCode(),
                        v.fromNodeCode());
            case EDGE_TO_DISABLED_NODE ->
                issue(
                        CODE_EDGE_REFERENCE,
                        "enabled edge references disabled target node: "
                                + v.fromNodeCode()
                                + EDGE_ARROW
                                + v.toNodeCode(),
                        v.toNodeCode());
            case SELF_LOOP -> issue("V1", "self-loop edge", v.nodeCode());
            case CYCLE_DETECTED -> issue("V1", "topology cycle involving node " + v.nodeCode(), v.nodeCode());
            case UNREACHABLE_FROM_START -> issue("V2", "node unreachable from START", v.nodeCode());
            case CANNOT_REACH_END -> issue("V3", "node cannot reach END", v.nodeCode());
            case MISSING_START -> issue(CODE_TOPOLOGY_STRUCTURE, "workflow missing START node", null);
            case MULTIPLE_START ->
                issue(CODE_TOPOLOGY_STRUCTURE, "workflow has multiple START nodes: " + v.detail(), v.nodeCode());
            case START_DISABLED -> issue(CODE_TOPOLOGY_STRUCTURE, "START node must be enabled", v.nodeCode());
            case MISSING_END -> issue(CODE_TOPOLOGY_STRUCTURE, "workflow missing END node", null);
            case MULTIPLE_END ->
                issue(CODE_TOPOLOGY_STRUCTURE, "workflow has multiple END nodes: " + v.detail(), v.nodeCode());
            case END_DISABLED -> issue(CODE_TOPOLOGY_STRUCTURE, "END node must be enabled", v.nodeCode());
            case MISSING_EXECUTABLE_NODE ->
                issue(
                        CODE_TOPOLOGY_STRUCTURE,
                        "workflow must contain at least one enabled executable node (JOB/WAIT/TASK)",
                        null);
            case START_IN_DEGREE_INVALID ->
                issue(CODE_TOPOLOGY_STRUCTURE, "START node has incoming edges", v.nodeCode());
            case START_OUT_DEGREE_INVALID ->
                issue(CODE_TOPOLOGY_STRUCTURE, "START node must have exactly 1 outgoing active edge", v.nodeCode());
            case END_IN_DEGREE_INVALID ->
                issue(CODE_TOPOLOGY_STRUCTURE, "END node must have exactly 1 incoming active edge", v.nodeCode());
            case END_OUT_DEGREE_INVALID -> issue(CODE_TOPOLOGY_STRUCTURE, "END node has outgoing edges", v.nodeCode());
            case EXECUTABLE_IN_DEGREE_INVALID ->
                issue(
                        CODE_TOPOLOGY_STRUCTURE,
                        "executable node must have exactly 1 incoming active edge (use explicit join GATEWAY)",
                        v.nodeCode());
            case EXECUTABLE_OUT_DEGREE_INVALID ->
                issue(
                        CODE_TOPOLOGY_STRUCTURE,
                        "executable node must have at least 1 outgoing active edge",
                        v.nodeCode());
            case GATEWAY_HYBRID_FORBIDDEN ->
                issue(
                        CODE_TOPOLOGY_STRUCTURE,
                        "GATEWAY cannot both join (" + v.actual() + " in) and fork (" + v.expected() + " out)",
                        v.nodeCode());
            case GATEWAY_PASSTHROUGH_FORBIDDEN ->
                issue(CODE_TOPOLOGY_STRUCTURE, "GATEWAY cannot be a pass-through (1 in, 1 out)", v.nodeCode());
            case GATEWAY_DEGREE_INVALID ->
                issue(
                        CODE_TOPOLOGY_STRUCTURE,
                        "GATEWAY has invalid active degrees (in=" + v.actual() + ", out=" + v.expected() + ")",
                        v.nodeCode());
            case JOIN_MODE_REQUIRED ->
                issue("V9", "Join GATEWAY requires explicit joinMode (ALL, ANY, or N_OF)", v.nodeCode());
            case JOIN_MODE_INVALID ->
                issue("V9", "Node joinMode must be ALL, ANY or N_OF (found " + v.detail() + ")", v.nodeCode());
            case JOIN_MODE_FORBIDDEN_ON_NON_JOIN ->
                issue("V9", "Non-join node must not configure joinMode", v.nodeCode());
            case JOIN_THRESHOLD_FORBIDDEN_ON_NON_JOIN ->
                issue("V10", "Non-join node must not configure joinThreshold", v.nodeCode());
            case JOIN_THRESHOLD_INVALID ->
                issue(
                        "V10",
                        "Node join threshold " + v.actual() + " invalid for active incoming count " + v.expected(),
                        v.nodeCode());
            case CONDITION_EXPR_REQUIRED ->
                issue(
                        CODE_EDGE_CONDITION,
                        "CONDITION edge missing condition_expr: " + v.fromNodeCode() + EDGE_ARROW + v.toNodeCode(),
                        v.fromNodeCode());
            case CONDITION_EXPR_FORBIDDEN_ON_NON_CONDITION ->
                issue(
                        CODE_EDGE_CONDITION,
                        "non-CONDITION edge must not carry condition_expr: "
                                + v.fromNodeCode()
                                + EDGE_ARROW
                                + v.toNodeCode(),
                        v.fromNodeCode());
            case FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE ->
                issue(
                        CODE_EDGE_CONDITION,
                        "FAILURE edge is only allowed from executable nodes (JOB/WAIT/TASK): "
                                + v.fromNodeCode()
                                + EDGE_ARROW
                                + v.toNodeCode(),
                        v.fromNodeCode());
            case INVALID_NODE_TYPE ->
                issue(CODE_TOPOLOGY_STRUCTURE, "unsupported node_type: " + v.detail(), v.nodeCode());
            case INVALID_EDGE_TYPE ->
                issue(
                        CODE_EDGE_CONDITION,
                        "unsupported edge_type ("
                                + v.edgeType()
                                + "): "
                                + v.fromNodeCode()
                                + EDGE_ARROW
                                + v.toNodeCode(),
                        v.fromNodeCode());
        };
    }

    private void validateDependencySpecifications(
            Map<String, WorkflowNodeEntity> byCode, List<ValidationIssue> errors) {
        for (WorkflowNodeEntity n : byCode.values()) {
            if (Boolean.FALSE.equals(n.getEnabled())) {
                continue;
            }
            validateCrossDayDeps(n, errors);
            errors.addAll(waitSensorSpecValidator.validate(n));
        }
    }

    private void validateOutputContracts(
            Map<String, WorkflowNodeEntity> byCode,
            Map<String, JobDefinitionView> jobDefByCode,
            Set<String> optionalNodes,
            List<ValidationIssue> errors,
            List<ValidationIssue> warnings) {
        for (WorkflowNodeEntity n : byCode.values()) {
            if (Boolean.FALSE.equals(n.getEnabled())) {
                continue;
            }
            validateOutputContractRefs(n, byCode, jobDefByCode, optionalNodes, errors, warnings);
        }
    }

    private static <T> List<T> nullToEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }

    private Map<String, WorkflowNodeEntity> indexNodesByCode(List<WorkflowNodeEntity> nodes) {
        Map<String, WorkflowNodeEntity> byCode = new LinkedHashMap<>();
        for (WorkflowNodeEntity n : nodes) {
            if (n == null || !EmptyValues.hasText(n.getNodeCode())) continue;
            byCode.putIfAbsent(n.getNodeCode(), n);
        }
        return byCode;
    }

    private void validateDslNodeRefs(Map<String, WorkflowNodeEntity> byCode, List<ValidationIssue> errors) {
        for (WorkflowNodeEntity n : byCode.values()) {
            if (Boolean.FALSE.equals(n.getEnabled())) {
                continue;
            }
            for (String referenced : WorkflowGraphs.dslNodeReferences(n.getNodeParams())) {
                if (!byCode.containsKey(referenced)) {
                    errors.add(issue("V4", "node_params DSL references missing node: " + referenced, n.getNodeCode()));
                }
            }
        }
    }

    /** JOB 引用是运行准入条件；数据库查询失败必须传播，不能转为健康结果。 */
    private Map<String, JobDefinitionView> loadJobDefinitions(
            Map<String, WorkflowNodeEntity> nodes, List<ValidationIssue> errors) {
        Map<String, JobDefinitionView> result = new HashMap<>();
        List<WorkflowNodeEntity> candidateNodes = new ArrayList<>();
        Map<String, Set<String>> codesByTenant = new LinkedHashMap<>();
        for (WorkflowNodeEntity node : nodes.values()) {
            if (Boolean.FALSE.equals(node.getEnabled())) {
                continue;
            }
            String jobCode = node.getRelatedJobCode();
            boolean jobNode = WorkflowNodeType.JOB.code().equalsIgnoreCase(node.getNodeType());
            if (!EmptyValues.hasText(jobCode)) {
                if (jobNode) {
                    errors.add(issue("JOB_REF_MISSING", "JOB node missing related_job_code", node.getNodeCode()));
                }
                continue;
            }
            candidateNodes.add(node);
            codesByTenant
                    .computeIfAbsent(node.getTenantId(), ignored -> new LinkedHashSet<>())
                    .add(jobCode);
        }
        if (EmptyValues.isEmpty(codesByTenant)) {
            return result;
        }
        Map<String, JobDefinitionView> loadedByCode = new HashMap<>();
        for (Map.Entry<String, Set<String>> entry : codesByTenant.entrySet()) {
            List<JobDefinitionView> defs =
                    jobDefinitionMapper.selectByTenantAndCodesAndEnabled(entry.getKey(), entry.getValue(), true);
            if (defs == null) {
                continue;
            }
            for (JobDefinitionView def : defs) {
                if (def != null && def.jobCode() != null) {
                    loadedByCode.putIfAbsent(def.jobCode(), def);
                }
            }
        }
        for (WorkflowNodeEntity node : candidateNodes) {
            String jobCode = node.getRelatedJobCode();
            if (result.containsKey(jobCode)) {
                continue;
            }
            boolean jobNode = WorkflowNodeType.JOB.code().equalsIgnoreCase(node.getNodeType());
            JobDefinitionView def = loadedByCode.get(jobCode);
            boolean jobNodeDefinitionIsUnavailable = jobNode && (def == null || !Boolean.TRUE.equals(def.enabled()));
            if (jobNodeDefinitionIsUnavailable) {
                errors.add(issue(
                        "JOB_REF_NOT_FOUND", "JOB reference not found or disabled: " + jobCode, node.getNodeCode()));
            } else if (def != null) {
                result.put(jobCode, def);
            }
        }
        return result;
    }

    /**
     * ADR-025 V8：cross_day_dependencies 中任一 dep.scope=OPTIONAL 即视该节点本身为 OPTIONAL（输出可能 incomplete）。
     */
    private Set<String> collectOptionalNodes(Map<String, WorkflowNodeEntity> nodes) {
        Set<String> result = new HashSet<>();
        for (WorkflowNodeEntity node : nodes.values()) {
            String spec = node.getCrossDayDependencies();
            if (!EmptyValues.hasText(spec)) continue;
            try {
                List<CrossDayDependencySpec> deps = JsonUtils.fromJson(spec, SPEC_LIST_TYPE);
                if (deps == null) continue;
                for (CrossDayDependencySpec dep : deps) {
                    if (dep != null && "OPTIONAL".equalsIgnoreCase(dep.scope())) {
                        result.add(node.getNodeCode());
                        break;
                    }
                }
            } catch (Exception ignored) {
                // V6 已经报过 parse 失败，这里不重复
            }
        }
        return result;
    }

    private void validateOutputContractRefs(
            WorkflowNodeEntity node,
            Map<String, WorkflowNodeEntity> nodesByCode,
            Map<String, JobDefinitionView> jobDefByCode,
            Set<String> optionalNodes,
            List<ValidationIssue> errors,
            List<ValidationIssue> warnings) {
        if (!EmptyValues.hasText(node.getNodeParams())) return;
        Matcher m = DSL_OUTPUT_KEY_REF.matcher(node.getNodeParams());
        while (m.find()) {
            String referencedNodeCode = m.group(1);
            String outputKey = m.group(2);
            if (optionalNodes.contains(referencedNodeCode)) {
                errors.add(issue(
                        "V8",
                        "node_params references output of OPTIONAL upstream node "
                                + referencedNodeCode
                                + " (cross-day OPTIONAL → REQUIRED contagion)",
                        node.getNodeCode()));
            }
            WorkflowNodeEntity refNode = nodesByCode.get(referencedNodeCode);
            if (refNode == null) {
                continue;
            }
            JobDefinitionView refJobDef =
                    refNode.getRelatedJobCode() == null ? null : jobDefByCode.get(refNode.getRelatedJobCode());
            if (refJobDef == null) {
                continue;
            }
            Set<String> contract = KNOWN_OUTPUT_CONTRACT_BY_JOB_TYPE.get(
                    refJobDef.jobType() == null ? "" : refJobDef.jobType().toUpperCase(Locale.ROOT));
            if (contract == null) {
                continue;
            }
            if (!contract.contains(outputKey)) {
                String unknownOutputContractMessage = "DSL ref $.nodes."
                        + referencedNodeCode
                        + ".output."
                        + outputKey
                        + " not in known output contract for jobType="
                        + refJobDef.jobType();
                warnings.add(warning("V5", unknownOutputContractMessage, node.getNodeCode()));
            } else {
                String knownOutputContractMessage = "DSL ref $.nodes."
                        + referencedNodeCode
                        + ".output."
                        + outputKey
                        + " hits contract; type-check pending worker SPI";
                warnings.add(warning("V12", knownOutputContractMessage, node.getNodeCode()));
            }
        }
    }

    /** V15 — 同 workflow 多个节点引用的 job_definition.calendarCode / timezone 不一致 → WARN。 */
    private void validateCalendarTimezoneConsistency(
            Collection<WorkflowNodeEntity> nodes,
            Map<String, JobDefinitionView> jobDefByCode,
            List<ValidationIssue> warnings) {
        Set<String> calendars = new HashSet<>();
        Set<String> timezones = new HashSet<>();
        for (WorkflowNodeEntity node : nodes) {
            if (Boolean.FALSE.equals(node.getEnabled()) || !EmptyValues.hasText(node.getRelatedJobCode())) continue;
            JobDefinitionView def = jobDefByCode.get(node.getRelatedJobCode());
            if (def == null) continue;
            if (EmptyValues.hasText(def.calendarCode())) calendars.add(def.calendarCode());
            if (EmptyValues.hasText(def.timezone())) timezones.add(def.timezone());
        }
        if (calendars.size() > 1) {
            warnings.add(warning("V15", "workflow nodes reference jobs with mixed calendarCode: " + calendars, null));
        }
        if (timezones.size() > 1) {
            warnings.add(warning("V15", "workflow nodes reference jobs with mixed timezone: " + timezones, null));
        }
    }

    private ValidationIssue warning(String code, String message, String nodeCode) {
        return ValidationIssue.builder()
                .code(code)
                .severity(ValidationIssue.SEVERITY_WARN)
                .nodeCode(nodeCode)
                .message(message)
                .build();
    }

    private void validateCrossDayDeps(WorkflowNodeEntity node, List<ValidationIssue> errors) {
        String spec = node.getCrossDayDependencies();
        if (!EmptyValues.hasText(spec)) return;
        List<CrossDayDependencySpec> deps;
        try {
            deps = JsonUtils.fromJson(spec, SPEC_LIST_TYPE);
        } catch (Exception parseFailure) {
            String failureMessage = parseFailure.getMessage();
            String validationMessage = "cross_day_dependencies JSON parse failed: " + failureMessage;
            String nodeCode = node.getNodeCode();
            errors.add(issue("V6", validationMessage, nodeCode));
            return;
        }
        if (deps == null) return;
        for (CrossDayDependencySpec dep : deps) {
            if (dep == null) continue;
            if (!EmptyValues.hasText(dep.jobCode())) {
                errors.add(issue("V6", "cross_day_dep missing jobCode", node.getNodeCode()));
                continue;
            }
            if (!dep.hasSupportedStrategy() || !dep.hasValidVersionSelector()) {
                errors.add(issue("V6", "cross_day_dep has unsupported consume version strategy", node.getNodeCode()));
            }
            boolean dependencyScopeIsUnsupported = dep.scope() != null
                    && !CrossDayDependencySpec.SCOPE_REQUIRED.equalsIgnoreCase(dep.scope())
                    && !CrossDayDependencySpec.SCOPE_OPTIONAL.equalsIgnoreCase(dep.scope());
            if (dependencyScopeIsUnsupported) {
                errors.add(issue("V6", "cross_day_dep has unsupported scope", node.getNodeCode()));
            }
            if (EmptyValues.hasText(dep.bizDateRange())) {
                Integer days = parseRangeDays(dep.bizDateRange());
                if (days != null && days > MAX_RANGE_DAYS) {
                    String rangeLimitMessage =
                            "cross_day_dep range " + dep.bizDateRange() + " exceeds max " + MAX_RANGE_DAYS + " days";
                    errors.add(issue("V7", rangeLimitMessage, node.getNodeCode()));
                }
            }
        }
    }

    private Integer parseRangeDays(String rangeTag) {
        String trimmedRangeTag = rangeTag.trim();
        String tag = trimmedRangeTag.toUpperCase(Locale.ROOT);
        if (tag.startsWith("PREV_") && tag.endsWith("_BIZ_DAYS")) {
            String previousBusinessDayCount = tag.substring("PREV_".length());
            return parseLeadingInt(previousBusinessDayCount);
        }
        if (tag.startsWith("LAST_") && tag.endsWith("_WEEKS")) {
            String weekCount = tag.substring("LAST_".length());
            Integer weeks = parseLeadingInt(weekCount);
            return weeks == null ? null : weeks * 7;
        }
        return null;
    }

    private Integer parseLeadingInt(String text) {
        StringBuilder digits = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (Character.isDigit(c)) digits.append(c);
            else break;
        }
        if (digits.isEmpty()) return null;
        try {
            return Integer.parseInt(digits.toString());
        } catch (NumberFormatException nfe) {
            return null;
        }
    }

    private ValidationIssue issue(String code, String message, String nodeCode) {
        return ValidationIssue.builder()
                .code(code)
                .severity(ValidationIssue.SEVERITY_ERROR)
                .nodeCode(nodeCode)
                .message(message)
                .build();
    }
}
