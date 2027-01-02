package io.github.pinpols.batch.console.domain.workflow.infrastructure.query;

import static io.github.pinpols.batch.console.shared.query.ConsoleQuerySupport.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Nullables;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowDefinitionQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowEdgeQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowNodeQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowNodeRunQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowRunQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.query.WorkflowTopologyQueryRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowDefinitionResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowEdgeResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowNodeResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowNodeRunResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowRunResponse;
import io.github.pinpols.batch.console.domain.workflow.application.contract.response.ConsoleWorkflowTopologyResponse;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowDefinitionEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowEdgeEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.console.domain.workflow.entity.WorkflowNodeRunEntity;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowDefinitionMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowNodeMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowNodeRunMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowRunMapper;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowDefinitionQuery;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowEdgeQuery;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowNodeQuery;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowNodeRunQuery;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowRunQuery;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.query.TenantScope;

/** 工作流相关查询子服务。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ConsoleWorkflowQueryService {

    private final TenantIdResolver tenantGuard;
    private final WorkflowDefinitionMapper workflowDefinitionMapper;
    private final WorkflowNodeMapper workflowNodeMapper;
    private final WorkflowEdgeMapper workflowEdgeMapper;
    private final WorkflowRunMapper workflowRunMapper;
    private final WorkflowNodeRunMapper workflowNodeRunMapper;
    private final LocalizedErrorRenderer localizedErrorRenderer;

    public PageResponse<ConsoleWorkflowDefinitionResponse> workflowDefinitions(WorkflowDefinitionQueryRequest request) {
        PageRequest pageRequest = new PageRequest(request.getPageNo(), request.getPageSize());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        Boolean excludeSystemShell = request.getExcludeSystemShell();
        if (excludeSystemShell == null && request.getSingleJobWorkflow() == null) {
            excludeSystemShell = Boolean.TRUE;
        }
        WorkflowDefinitionQuery query = WorkflowDefinitionQuery.builder()
                .tenantId(tenantId)
                .workflowCode(trimToNull(request.getWorkflowCode()))
                .exactWorkflowCode(trimToNull(request.getExactWorkflowCode()))
                .workflowName(trimToNull(request.getWorkflowName()))
                .workflowType(trimToNull(request.getWorkflowType()))
                .relatedJobCode(trimToNull(request.getRelatedJobCode()))
                .singleJobWorkflow(request.getSingleJobWorkflow())
                .excludeSystemShell(excludeSystemShell)
                .version(request.getVersion())
                .enabled(request.getEnabled())
                .pageRequest(pageRequest)
                .build();
        List<WorkflowDefinitionEntity> rows = workflowDefinitionMapper.selectByQuery(query);
        long total = workflowDefinitionMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toWorkflowDefinitionResponse);
    }

    public PageResponse<ConsoleWorkflowNodeResponse> workflowNodes(WorkflowNodeQueryRequest request) {
        PageRequest pageRequest = new PageRequest(request.getPageNo(), request.getPageSize());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        String requiredTenantId = TenantScope.requireTenant(tenantId);
        WorkflowNodeQuery query = new WorkflowNodeQuery(
                requiredTenantId,
                request.getWorkflowDefinitionId(),
                request.getWorkflowCode(),
                request.getNodeCode(),
                request.getNodeType(),
                request.getEnabled(),
                pageRequest);
        List<WorkflowNodeEntity> rows = workflowNodeMapper.selectByQuery(query);
        long total = workflowNodeMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toWorkflowNodeResponse);
    }

    public PageResponse<ConsoleWorkflowEdgeResponse> workflowEdges(WorkflowEdgeQueryRequest request) {
        PageRequest pageRequest = new PageRequest(request.getPageNo(), request.getPageSize());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        String requiredTenantId = TenantScope.requireTenant(tenantId);
        WorkflowEdgeQuery query = new WorkflowEdgeQuery(
                requiredTenantId,
                request.getWorkflowDefinitionId(),
                request.getWorkflowCode(),
                request.getFromNodeCode(),
                request.getToNodeCode(),
                request.getEdgeType(),
                request.getEnabled(),
                pageRequest);
        List<WorkflowEdgeEntity> rows = workflowEdgeMapper.selectByQuery(query);
        long total = workflowEdgeMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toWorkflowEdgeResponse);
    }

    public PageResponse<ConsoleWorkflowRunResponse> workflowRuns(WorkflowRunQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        Long decodedCursorId = decodeCursorId(request.getCursor());
        StatusFilter statusFilter = resolveStatusFilter(request.getRunStatus(), request.getRunStatuses());
        LocalDate bizDate = parseLocalDate(trimToNull(request.getBizDate()), "bizDate");
        WorkflowRunQuery query = WorkflowRunQuery.builder()
                .tenantId(tenantId)
                .workflowDefinitionId(request.getWorkflowDefinitionId())
                .workflowCode(trimToNull(request.getWorkflowCode()))
                .relatedJobInstanceId(request.getRelatedJobInstanceId())
                .runStatus(statusFilter.singleStatus())
                .runStatuses(statusFilter.multiStatuses())
                .bizDate(bizDate)
                .currentNodeCode(trimToNull(request.getCurrentNodeCode()))
                .traceId(trimToNull(request.getTraceId()))
                .requestId(trimToNull(request.getRequestId()))
                .pageRequest(pageRequest)
                .cursorId(decodedCursorId)
                .build();
        List<WorkflowRunEntity> rows = workflowRunMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toWorkflowRunResponse, WorkflowRunEntity::getId);
        }
        long total = workflowRunMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toWorkflowRunResponse);
    }

    private record StatusFilter(String singleStatus, List<String> multiStatuses) {}

    private static StatusFilter resolveStatusFilter(String singleRaw, String multiRaw) {
        List<String> multi = parseCsvStatuses(multiRaw);
        if (EmptyValues.isNotEmpty(multi)) {
            return new StatusFilter(null, multi);
        }
        if (EmptyValues.isBlank(singleRaw)) {
            return new StatusFilter(null, List.of());
        }
        if (singleRaw.indexOf(',') >= 0) {
            return new StatusFilter(null, parseCsvStatuses(singleRaw));
        }
        return new StatusFilter(singleRaw.trim().toUpperCase(Locale.ROOT), List.of());
    }

    private static List<String> parseCsvStatuses(String raw) {
        if (EmptyValues.isBlank(raw)) {
            return List.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(EmptyValues::hasText)
                .map(s -> s.toUpperCase(Locale.ROOT))
                .distinct()
                .limit(10)
                .toList();
    }

    private static String trimToNull(String raw) {
        if (EmptyValues.isBlank(raw)) {
            return null;
        }
        return raw.trim();
    }

    public ConsoleWorkflowRunResponse workflowRun(String tenantId, Long id) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        WorkflowRunEntity entity = workflowRunMapper.selectById(resolvedTenantId, id);
        WorkflowRunEntity existingRun = requireNotNull(entity, "workflow run not found");
        return toWorkflowRunResponse(existingRun);
    }

    public PageResponse<ConsoleWorkflowNodeRunResponse> workflowNodeRuns(WorkflowNodeRunQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        Long decodedCursorId = decodeCursorId(request.getCursor());
        WorkflowNodeRunQuery query = new WorkflowNodeRunQuery(
                tenantId,
                request.getWorkflowRunId(),
                request.getNodeCode(),
                request.getNodeStatus(),
                request.getTraceId(),
                pageRequest,
                decodedCursorId,
                cursorMode);
        List<WorkflowNodeRunEntity> rows = workflowNodeRunMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toWorkflowNodeRunResponse, WorkflowNodeRunEntity::getId);
        }
        long total = workflowNodeRunMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toWorkflowNodeRunResponse);
    }

    public ConsoleWorkflowNodeRunResponse workflowNodeRun(String tenantId, Long id) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        WorkflowNodeRunEntity entity = workflowNodeRunMapper.selectById(resolvedTenantId, id);
        WorkflowNodeRunEntity existingNodeRun = requireNotNull(entity, "workflow node run not found");
        return toWorkflowNodeRunResponse(existingNodeRun);
    }

    public ConsoleWorkflowTopologyResponse workflowTopology(WorkflowTopologyQueryRequest request) {
        WorkflowDefinitionQuery.WorkflowDefinitionQueryBuilder definitionQueryBuilder =
                WorkflowDefinitionQuery.builder();
        String definitionTenantId = tenantGuard.resolveTenant(request.getTenantId());
        WorkflowDefinitionQuery definitionQuery = definitionQueryBuilder
                .tenantId(definitionTenantId)
                .workflowCode(request.getWorkflowCode())
                .version(request.getVersion())
                .enabled(true)
                .build();
        List<WorkflowDefinitionEntity> definitions = workflowDefinitionMapper.selectByQuery(definitionQuery);
        WorkflowDefinitionEntity selectedDefinition = definitions.isEmpty() ? null : definitions.get(0);
        if (selectedDefinition == null) {
            return new ConsoleWorkflowTopologyResponse(null, List.of(), List.of(), List.of(), List.of());
        }
        String nodeResolvedTenantId = tenantGuard.resolveTenant(request.getTenantId());
        String nodeTenantId = TenantScope.requireTenant(nodeResolvedTenantId);
        WorkflowNodeQuery nodeQuery = WorkflowNodeQuery.builder()
                .tenantId(nodeTenantId)
                .workflowDefinitionId(selectedDefinition.getId())
                .enabled(true)
                .build();
        List<WorkflowNodeEntity> nodes = workflowNodeMapper.selectByQuery(nodeQuery);
        String edgeResolvedTenantId = tenantGuard.resolveTenant(request.getTenantId());
        String edgeTenantId = TenantScope.requireTenant(edgeResolvedTenantId);
        WorkflowEdgeQuery edgeQuery = WorkflowEdgeQuery.builder()
                .tenantId(edgeTenantId)
                .workflowDefinitionId(selectedDefinition.getId())
                .enabled(true)
                .build();
        List<WorkflowEdgeEntity> edges = workflowEdgeMapper.selectByQuery(edgeQuery);
        TopologyRun topologyRun = loadTopologyRun(request, selectedDefinition);
        return assembleTopology(selectedDefinition, nodes, edges, topologyRun);
    }

    private TopologyRun loadTopologyRun(
            WorkflowTopologyQueryRequest request, WorkflowDefinitionEntity selectedDefinition) {
        List<WorkflowRunEntity> workflowRuns = List.of();
        List<WorkflowNodeRunEntity> nodeRuns = List.of();
        if (request.getWorkflowRunId() != null) {
            String runTenantId = TenantScope.requireTenant(tenantGuard.resolveTenant(request.getTenantId()));
            WorkflowRunEntity candidate = workflowRunMapper.selectById(runTenantId, request.getWorkflowRunId());
            WorkflowRunEntity run =
                    candidate != null && selectedDefinition.getId().equals(candidate.getWorkflowDefinitionId())
                            ? candidate
                            : null;
            if (run != null) {
                workflowRuns = List.of(run);
                WorkflowNodeRunQuery nodeRunQuery =
                        WorkflowNodeRunQuery.ofWorkflowRun(runTenantId, request.getWorkflowRunId());
                nodeRuns = workflowNodeRunMapper.selectByQuery(nodeRunQuery);
            }
        }
        return new TopologyRun(workflowRuns, nodeRuns);
    }

    private ConsoleWorkflowTopologyResponse assembleTopology(
            WorkflowDefinitionEntity selectedDefinition,
            List<WorkflowNodeEntity> nodes,
            List<WorkflowEdgeEntity> edges,
            TopologyRun topologyRun) {
        ConsoleWorkflowDefinitionResponse definitionResponse = toWorkflowDefinitionResponse(selectedDefinition);
        List<ConsoleWorkflowNodeResponse> nodeResponses =
                nodes.stream().map(this::toWorkflowNodeResponse).toList();
        List<ConsoleWorkflowEdgeResponse> edgeResponses =
                edges.stream().map(this::toWorkflowEdgeResponse).toList();
        List<ConsoleWorkflowRunResponse> workflowRunResponses = topologyRun.workflowRuns().stream()
                .map(this::toWorkflowRunResponse)
                .toList();
        List<ConsoleWorkflowNodeRunResponse> nodeRunResponses = topologyRun.nodeRuns().stream()
                .map(this::toWorkflowNodeRunResponse)
                .toList();
        return new ConsoleWorkflowTopologyResponse(
                definitionResponse, nodeResponses, edgeResponses, workflowRunResponses, nodeRunResponses);
    }

    private record TopologyRun(List<WorkflowRunEntity> workflowRuns, List<WorkflowNodeRunEntity> nodeRuns) {}

    private ConsoleWorkflowDefinitionResponse toWorkflowDefinitionResponse(WorkflowDefinitionEntity entity) {
        ConsoleWorkflowDefinitionResponse response = ConsoleWorkflowDefinitionResponse.builder()
                .id(entity.getId())
                .tenantId(display(entity.getTenantId()))
                .workflowCode(display(entity.getWorkflowCode()))
                .workflowName(display(entity.getWorkflowName()))
                .workflowType(display(entity.getWorkflowType()))
                .scheduleType(display(entity.getScheduleType()))
                .scheduleExpr(display(entity.getScheduleExpr()))
                .timezone(display(entity.getTimezone()))
                .triggerMode(display(entity.getTriggerMode()))
                .calendarCode(display(entity.getCalendarCode()))
                .dependsOnJobCode(display(entity.getDependsOnJobCode()))
                .version(entity.getVersion())
                .enabled(entity.getEnabled())
                .scheduleEnabled(entity.getScheduleEnabled())
                .maxActiveRunsPerBizDate(Nullables.coalesce(entity.getMaxActiveRunsPerBizDate(), 1))
                .description(display(entity.getDescription()))
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .singleJobDefinitionId(entity.getSingleJobDefinitionId())
                .build();
        return response;
    }

    private ConsoleWorkflowNodeResponse toWorkflowNodeResponse(WorkflowNodeEntity entity) {
        Long id = entity.getId();
        Long workflowDefinitionId = entity.getWorkflowDefinitionId();
        String nodeCode = display(entity.getNodeCode());
        String nodeName = display(entity.getNodeName());
        String nodeType = display(entity.getNodeType());
        String relatedJobCode = display(entity.getRelatedJobCode());
        String workerGroup = display(entity.getWorkerGroup());
        String windowCode = display(entity.getWindowCode());
        Integer nodeOrder = entity.getNodeOrder();
        String retryPolicy = display(entity.getRetryPolicy());
        Integer retryMaxCount = entity.getRetryMaxCount();
        Integer timeoutSeconds = entity.getTimeoutSeconds();
        String maskedNodeParams = SecretMasking.maskSensitiveJson(entity.getNodeParams());
        Boolean enabled = entity.getEnabled();
        Instant createdAt = entity.getCreatedAt();
        Instant updatedAt = entity.getUpdatedAt();
        String crossDayDependencies = display(entity.getCrossDayDependencies());
        Integer crossDayDependencyTimeoutSeconds = entity.getCrossDayDependencyTimeoutSeconds();
        return ConsoleWorkflowNodeResponse.builder()
                .id(id)
                .workflowDefinitionId(workflowDefinitionId)
                .nodeCode(nodeCode)
                .nodeName(nodeName)
                .nodeType(nodeType)
                .relatedJobCode(relatedJobCode)
                .workerGroup(workerGroup)
                .windowCode(windowCode)
                .nodeOrder(nodeOrder)
                .retryPolicy(retryPolicy)
                .retryMaxCount(retryMaxCount)
                .timeoutSeconds(timeoutSeconds)
                .nodeParams(maskedNodeParams)
                .enabled(enabled)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .crossDayDependencies(crossDayDependencies)
                .crossDayDependencyTimeoutSeconds(crossDayDependencyTimeoutSeconds)
                .build();
    }

    private ConsoleWorkflowEdgeResponse toWorkflowEdgeResponse(WorkflowEdgeEntity entity) {
        Long id = entity.getId();
        Long workflowDefinitionId = entity.getWorkflowDefinitionId();
        String fromNodeCode = display(entity.getFromNodeCode());
        String toNodeCode = display(entity.getToNodeCode());
        String edgeType = display(entity.getEdgeType());
        String conditionExpr = display(entity.getConditionExpr());
        Boolean enabled = entity.getEnabled();
        Instant createdAt = entity.getCreatedAt();
        Instant updatedAt = entity.getUpdatedAt();
        return new ConsoleWorkflowEdgeResponse(
                id,
                workflowDefinitionId,
                fromNodeCode,
                toNodeCode,
                edgeType,
                conditionExpr,
                enabled,
                createdAt,
                updatedAt);
    }

    private ConsoleWorkflowRunResponse toWorkflowRunResponse(WorkflowRunEntity entity) {
        Long id = entity.getId();
        String tenantId = display(entity.getTenantId());
        Long workflowDefinitionId = entity.getWorkflowDefinitionId();
        Long relatedJobInstanceId = entity.getRelatedJobInstanceId();
        LocalDate bizDate = entity.getBizDate();
        String runStatus = display(entity.getRunStatus());
        String currentNodeCode = display(entity.getCurrentNodeCode());
        String traceId = display(entity.getTraceId());
        Instant startedAt = entity.getStartedAt();
        Instant finishedAt = entity.getFinishedAt();
        Instant createdAt = entity.getCreatedAt();
        Instant updatedAt = entity.getUpdatedAt();
        return ConsoleWorkflowRunResponse.builder()
                .id(id)
                .tenantId(tenantId)
                .workflowDefinitionId(workflowDefinitionId)
                .relatedJobInstanceId(relatedJobInstanceId)
                .bizDate(bizDate)
                .runStatus(runStatus)
                .currentNodeCode(currentNodeCode)
                .traceId(traceId)
                .startedAt(startedAt)
                .finishedAt(finishedAt)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .build();
    }

    private ConsoleWorkflowNodeRunResponse toWorkflowNodeRunResponse(WorkflowNodeRunEntity entity) {
        // i18n 持久化:有 errorKey 时按当前 Locale 重渲染,否则透传 errorMessage(老 literal / 第三方异常)。
        String errorMessage = localizedErrorRenderer.render(entity);
        ConsoleWorkflowNodeRunResponse response = ConsoleWorkflowNodeRunResponse.builder()
                .id(entity.getId())
                .workflowRunId(entity.getWorkflowRunId())
                .jobInstanceId(entity.getJobInstanceId())
                .nodeCode(display(entity.getNodeCode()))
                .nodeType(display(entity.getNodeType()))
                .runSeq(entity.getRunSeq())
                .nodeStatus(display(entity.getNodeStatus()))
                .retryCount(entity.getRetryCount())
                .errorCode(display(entity.getErrorCode()))
                .errorMessage(display(errorMessage))
                .skipReasonCode(display(entity.getSkipReasonCode()))
                .skipReason(display(entity.getSkipReason()))
                .startedAt(entity.getStartedAt())
                .finishedAt(entity.getFinishedAt())
                .durationMs(entity.getDurationMs())
                .build();
        return response;
    }
}
