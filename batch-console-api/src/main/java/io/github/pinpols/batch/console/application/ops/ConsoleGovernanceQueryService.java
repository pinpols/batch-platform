package io.github.pinpols.batch.console.application.ops;

import static io.github.pinpols.batch.console.shared.query.ConsoleQuerySupport.*;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;

import io.github.pinpols.batch.common.dto.WorkerTaskCapabilityDto;
import io.github.pinpols.batch.common.enums.WorkerRegistryStatus;
import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.application.contract.query.ApprovalCommandQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.ApprovalTypeExclusions;
import io.github.pinpols.batch.console.application.contract.query.RetryScheduleQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.WorkerRegistryQueryRequest;
import io.github.pinpols.batch.console.config.ConsoleResourceSchedulerProperties;
import io.github.pinpols.batch.console.domain.governance.application.contract.query.DeadLetterQueryRequest;
import io.github.pinpols.batch.console.domain.governance.application.contract.response.ConsoleDeadLetterTaskResponse;
import io.github.pinpols.batch.console.domain.governance.entity.DeadLetterTaskEntity;
import io.github.pinpols.batch.console.domain.governance.mapper.DeadLetterTaskMapper;
import io.github.pinpols.batch.console.domain.governance.query.DeadLetterTaskQuery;
import io.github.pinpols.batch.console.domain.job.application.contract.query.PendingCatchUpQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleRetryScheduleResponse;
import io.github.pinpols.batch.console.domain.job.mapper.PendingCatchUpMapper;
import io.github.pinpols.batch.console.domain.job.query.PendingCatchUpQuery;
import io.github.pinpols.batch.console.domain.job.view.PendingCatchUpView;
import io.github.pinpols.batch.console.domain.ops.entity.ApprovalCommandEntity;
import io.github.pinpols.batch.console.domain.ops.entity.RetryScheduleEntity;
import io.github.pinpols.batch.console.domain.ops.mapper.ApprovalCommandMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.RetryScheduleMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.WorkerRegistryMapper;
import io.github.pinpols.batch.console.domain.ops.query.ApprovalCommandQuery;
import io.github.pinpols.batch.console.domain.ops.query.RetryScheduleQuery;
import io.github.pinpols.batch.console.domain.ops.query.WorkerRegistryQuery;
import io.github.pinpols.batch.console.domain.ops.view.WorkerRegistryView;
import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.rbac.view.TenantRow;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.view.ConsoleApprovalCommandResponse;
import io.github.pinpols.batch.console.shared.view.ConsolePendingCatchUpResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleWorkerRegistryResponse;
import io.github.pinpols.batch.console.support.persistence.TenantDatabaseContext;

/** 控制台治理与运维对象（死信、重试、待补跑、审批、Worker）只读查询服务。 */
@Service
@Transactional(readOnly = true)
public class ConsoleGovernanceQueryService {

    private static final int MAX_SHARED_FALLBACK_WORKERS = 200;

    private final TenantIdResolver tenantGuard;
    private final DeadLetterTaskMapper deadLetterTaskMapper;
    private final RetryScheduleMapper retryScheduleMapper;
    private final PendingCatchUpMapper pendingCatchUpMapper;
    private final ApprovalCommandMapper approvalCommandMapper;
    private final WorkerRegistryMapper workerRegistryMapper;
    private final LocalizedErrorRenderer localizedErrorRenderer;
    private final TenantMapper tenantMapper;
    private final TenantDatabaseContext tenantDatabaseContext;
    private final String sharedTenantFallback;

    public ConsoleGovernanceQueryService(
            TenantIdResolver tenantGuard,
            DeadLetterTaskMapper deadLetterTaskMapper,
            RetryScheduleMapper retryScheduleMapper,
            PendingCatchUpMapper pendingCatchUpMapper,
            ApprovalCommandMapper approvalCommandMapper,
            WorkerRegistryMapper workerRegistryMapper,
            LocalizedErrorRenderer localizedErrorRenderer,
            TenantMapper tenantMapper,
            TenantDatabaseContext tenantDatabaseContext) {
        this(
                tenantGuard,
                deadLetterTaskMapper,
                retryScheduleMapper,
                pendingCatchUpMapper,
                approvalCommandMapper,
                workerRegistryMapper,
                localizedErrorRenderer,
                tenantMapper,
                tenantDatabaseContext,
                new ConsoleResourceSchedulerProperties());
    }

    @Autowired
    public ConsoleGovernanceQueryService(
            TenantIdResolver tenantGuard,
            DeadLetterTaskMapper deadLetterTaskMapper,
            RetryScheduleMapper retryScheduleMapper,
            PendingCatchUpMapper pendingCatchUpMapper,
            ApprovalCommandMapper approvalCommandMapper,
            WorkerRegistryMapper workerRegistryMapper,
            LocalizedErrorRenderer localizedErrorRenderer,
            TenantMapper tenantMapper,
            TenantDatabaseContext tenantDatabaseContext,
            ConsoleResourceSchedulerProperties resourceSchedulerProperties) {
        this.tenantGuard = tenantGuard;
        this.deadLetterTaskMapper = deadLetterTaskMapper;
        this.retryScheduleMapper = retryScheduleMapper;
        this.pendingCatchUpMapper = pendingCatchUpMapper;
        this.approvalCommandMapper = approvalCommandMapper;
        this.workerRegistryMapper = workerRegistryMapper;
        this.localizedErrorRenderer = localizedErrorRenderer;
        this.tenantMapper = tenantMapper;
        this.tenantDatabaseContext = tenantDatabaseContext;
        String sharedTenantFallback =
                resourceSchedulerProperties == null ? "" : resourceSchedulerProperties.getSharedTenantFallback();
        this.sharedTenantFallback = sharedTenantFallback == null ? "" : sharedTenantFallback.trim();
    }

    public PageResponse<ConsoleDeadLetterTaskResponse> deadLetters(DeadLetterQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        String requestedTenantId = request.getTenantId();
        String tenantId = tenantGuard.resolveTenant(requestedTenantId);
        String sourceType = request.getSourceType();
        Long sourceId = parseLong(request.getSourceId(), "sourceId");
        String keyword = request.getKeyword();
        String replayStatus = request.getReplayStatus();
        String traceId = request.getTraceId();
        Long cursorId = decodeCursorId(request.getCursor());
        DeadLetterTaskQuery query = new DeadLetterTaskQuery(
                tenantId, sourceType, sourceId, keyword, replayStatus, traceId, pageRequest, cursorId);
        List<DeadLetterTaskEntity> rows = deadLetterTaskMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toDeadLetterTaskResponse, DeadLetterTaskEntity::getId);
        }
        long total = deadLetterTaskMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toDeadLetterTaskResponse);
    }

    public ConsoleDeadLetterTaskResponse deadLetter(String requestTenantId, Long id) {
        String tenantId = tenantGuard.resolveTenant(requestTenantId);
        DeadLetterTaskEntity entity = deadLetterTaskMapper.selectById(tenantId, id);
        DeadLetterTaskEntity existing = requireNotNull(entity, "dead letter task not found");
        return toDeadLetterTaskResponse(existing);
    }

    public PageResponse<ConsoleRetryScheduleResponse> retries(RetryScheduleQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        String requestedTenantId = request.getTenantId();
        String tenantId = tenantGuard.resolveTenant(requestedTenantId);
        String relatedType = request.getRelatedType();
        Long relatedId = parseLong(request.getRelatedId(), "relatedId");
        String retryPolicy = request.getRetryPolicy();
        String retryStatus = request.getRetryStatus();
        Long cursorId = decodeCursorId(request.getCursor());
        RetryScheduleQuery query = new RetryScheduleQuery(
                tenantId, relatedType, relatedId, retryPolicy, retryStatus, pageRequest, cursorId, cursorMode);
        List<RetryScheduleEntity> rows = retryScheduleMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toRetryScheduleResponse, RetryScheduleEntity::getId);
        }
        long total = retryScheduleMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toRetryScheduleResponse);
    }

    public PageResponse<ConsolePendingCatchUpResponse> pendingCatchUps(PendingCatchUpQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        String requestedTenantId = request.getTenantId();
        String tenantId = tenantGuard.resolveTenant(requestedTenantId);
        String workflowCode = request.getWorkflowCode();
        String requestId = request.getRequestId();
        String bizDate = request.getBizDate();
        String keyword = request.getKeyword();
        Long cursorId = decodeCursorId(request.getCursor());
        PendingCatchUpQuery query =
                new PendingCatchUpQuery(tenantId, workflowCode, requestId, bizDate, keyword, pageRequest, cursorId);
        List<PendingCatchUpView> rows = pendingCatchUpMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toPendingCatchUpResponse, PendingCatchUpView::getId);
        }
        long total = pendingCatchUpMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toPendingCatchUpResponse);
    }

    public PageResponse<ConsoleWorkerRegistryResponse> workers(WorkerRegistryQueryRequest request) {
        PageRequest pageRequest = new PageRequest(request.getPageNo(), request.getPageSize());
        String requestedTenantId = request.getTenantId();
        String tenantId = tenantGuard.resolveTenant(requestedTenantId);
        String workerGroup = request.getWorkerGroup();
        String status = request.getStatus();
        WorkerRegistryQuery query = new WorkerRegistryQuery(tenantId, workerGroup, status, pageRequest);
        List<WorkerRegistryView> dedicatedRows = workerRegistryMapper.selectByQuery(query);
        long dedicatedTotal = workerRegistryMapper.countByQuery(query);

        String fallbackTenant = resolveActiveSharedFallbackTenant(tenantId, status);
        if (EmptyValues.isBlank(fallbackTenant)) {
            return page(pageRequest, dedicatedTotal, dedicatedRows, row -> toWorkerRegistryResponse(row, false));
        }

        return workersWithSharedFallback(
                pageRequest, tenantId, fallbackTenant, workerGroup, dedicatedRows, dedicatedTotal);
    }

    private String resolveActiveSharedFallbackTenant(String tenantId, String statusFilter) {
        if (EmptyValues.isBlank(sharedTenantFallback) || sharedTenantFallback.equals(tenantId)) {
            return null;
        }
        // 共享池只承接 ONLINE Worker 回退；当显式筛选 OFFLINE / DRAINING 等非 ONLINE 状态时不混入共享池。
        if (EmptyValues.hasText(statusFilter)
                && !WorkerRegistryStatus.ONLINE.code().equalsIgnoreCase(statusFilter.trim())) {
            return null;
        }
        if (tenantMapper != null) {
            TenantRow tenant = tenantMapper.selectByTenantId(tenantId);
            if (tenant != null && Boolean.FALSE.equals(tenant.allowSharedWorkerFallback())) {
                return null;
            }
        }
        return sharedTenantFallback;
    }

    private PageResponse<ConsoleWorkerRegistryResponse> workersWithSharedFallback(
            PageRequest pageRequest,
            String tenantId,
            String fallbackTenant,
            String workerGroup,
            List<WorkerRegistryView> dedicatedRows,
            long dedicatedTotal) {
        WorkerRegistryQuery sharedCountQuery = new WorkerRegistryQuery(
                fallbackTenant, workerGroup, WorkerRegistryStatus.ONLINE.code(), new PageRequest(1, 1));
        long sharedTotal;
        List<WorkerRegistryView> sharedSlice = List.of();
        if (tenantDatabaseContext != null) {
            tenantDatabaseContext.bind(fallbackTenant);
        }
        try {
            sharedTotal = workerRegistryMapper.countByQuery(sharedCountQuery);
            int remaining = pageRequest.pageSize() - dedicatedRows.size();
            if (sharedTotal > 0 && remaining > 0) {
                long offset = (long) (pageRequest.pageNo() - 1) * pageRequest.pageSize();
                int sharedOffset = (int) Math.max(0L, offset - dedicatedTotal);
                int fetchSize = (int) Math.min(MAX_SHARED_FALLBACK_WORKERS, sharedTotal);
                if (sharedOffset < fetchSize) {
                    WorkerRegistryQuery sharedQuery = new WorkerRegistryQuery(
                            fallbackTenant,
                            workerGroup,
                            WorkerRegistryStatus.ONLINE.code(),
                            new PageRequest(1, fetchSize));
                    List<WorkerRegistryView> allShared = workerRegistryMapper.selectByQuery(sharedQuery);
                    int end = Math.min(allShared.size(), sharedOffset + remaining);
                    if (sharedOffset < end) {
                        sharedSlice = allShared.subList(sharedOffset, end);
                    }
                }
            }
        } finally {
            if (tenantDatabaseContext != null) {
                tenantDatabaseContext.bind(tenantId);
            }
        }
        List<ConsoleWorkerRegistryResponse> merged = new ArrayList<>(dedicatedRows.size() + sharedSlice.size());
        for (WorkerRegistryView row : dedicatedRows) {
            merged.add(toWorkerRegistryResponse(row, false));
        }
        for (WorkerRegistryView row : sharedSlice) {
            merged.add(toWorkerRegistryResponse(row, true));
        }
        return new PageResponse<>(dedicatedTotal + sharedTotal, pageRequest.pageNo(), pageRequest.pageSize(), merged);
    }

    public PageResponse<ConsoleApprovalCommandResponse> approvals(ApprovalCommandQueryRequest request) {
        PageRequest pageRequest = new PageRequest(request.getPageNo(), request.getPageSize());
        ApprovalCommandQuery query = new ApprovalCommandQuery();
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        query.setTenantId(tenantId);
        query.setApprovalNo(request.getApprovalNo());
        query.setApprovalType(request.getApprovalType());
        query.setExcludeApprovalTypes(ApprovalTypeExclusions.parse(request.getExcludeApprovalTypes()));
        query.setActionType(request.getActionType());
        query.setApprovalStatus(request.getApprovalStatus());
        query.setRequesterId(request.getRequesterId());
        query.setKeyword(request.getKeyword());
        query.setPageRequest(pageRequest);
        List<ApprovalCommandEntity> rows = approvalCommandMapper.selectByQuery(query);
        long total = approvalCommandMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toApprovalResponse);
    }

    private ConsoleDeadLetterTaskResponse toDeadLetterTaskResponse(DeadLetterTaskEntity entity) {
        String tenantId = display(entity.getTenantId());
        String sourceType = display(entity.getSourceType());
        String deadLetterReason = display(entity.getDeadLetterReason());
        String errorClass = display(entity.getErrorClass());
        String payloadRef = display(entity.getPayloadRef());
        String replayStatus = display(entity.getReplayStatus());
        String lastReplayResult = display(entity.getLastReplayResult());
        String traceId = display(entity.getTraceId());
        return ConsoleDeadLetterTaskResponse.builder()
                .id(entity.getId())
                .tenantId(tenantId)
                .sourceType(sourceType)
                .sourceId(entity.getSourceId())
                .deadLetterReason(deadLetterReason)
                .errorClass(errorClass)
                .payloadRef(payloadRef)
                .replayStatus(replayStatus)
                .replayCount(entity.getReplayCount())
                .lastReplayAt(entity.getLastReplayAt())
                .lastReplayResult(lastReplayResult)
                .traceId(traceId)
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }

    private ConsoleRetryScheduleResponse toRetryScheduleResponse(RetryScheduleEntity entity) {
        String lastErrorMessage = localizedErrorRenderer.render(
                entity.getLastErrorKey(), entity.getLastErrorArgs(), entity.getLastErrorMessage());
        String tenantId = display(entity.getTenantId());
        String relatedType = display(entity.getRelatedType());
        String retryPolicy = display(entity.getRetryPolicy());
        String retryStatus = display(entity.getRetryStatus());
        String dedupKey = display(entity.getDedupKey());
        String lastErrorCode = display(entity.getLastErrorCode());
        String displayLastErrorMessage = display(lastErrorMessage);
        return ConsoleRetryScheduleResponse.builder()
                .id(entity.getId())
                .tenantId(tenantId)
                .relatedType(relatedType)
                .relatedId(entity.getRelatedId())
                .retryPolicy(retryPolicy)
                .retryCount(entity.getRetryCount())
                .maxRetryCount(entity.getMaxRetryCount())
                .nextRetryAt(entity.getNextRetryAt())
                .retryStatus(retryStatus)
                .dedupKey(dedupKey)
                .lastErrorCode(lastErrorCode)
                .lastErrorMessage(displayLastErrorMessage)
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }

    private ConsolePendingCatchUpResponse toPendingCatchUpResponse(PendingCatchUpView entity) {
        String tenantId = display(entity.getTenantId());
        String requestId = display(entity.getRequestId());
        String workflowCode = display(entity.getWorkflowCode());
        String requestStatus = display(entity.getRequestStatus());
        String traceId = display(entity.getTraceId());
        return ConsolePendingCatchUpResponse.builder()
                .id(entity.getId())
                .tenantId(tenantId)
                .requestId(requestId)
                .workflowCode(workflowCode)
                .bizDate(entity.getBizDate())
                .requestStatus(requestStatus)
                .traceId(traceId)
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .approvalNo(entity.getApprovalNo())
                .approvalStatus(entity.getApprovalStatus())
                .build();
    }

    private ConsoleWorkerRegistryResponse toWorkerRegistryResponse(WorkerRegistryView entity, boolean sharedFallback) {
        String tenantId = display(entity.getTenantId());
        String workerCode = display(entity.getWorkerCode());
        String workerGroup = display(entity.getWorkerGroup());
        String status = display(entity.getStatus());
        String taskCapabilitiesJson = entity.getTaskCapabilitiesJson();
        List<WorkerTaskCapabilityDto> taskCapabilities = taskCapabilitiesJson == null
                ? List.of()
                : JsonUtils.fromJson(taskCapabilitiesJson, new TypeReference<List<WorkerTaskCapabilityDto>>() {});
        return ConsoleWorkerRegistryResponse.builder()
                .id(entity.getId())
                .tenantId(tenantId)
                .workerCode(workerCode)
                .workerGroup(workerGroup)
                .capabilityTags(entity.getCapabilityTagsJson())
                .resourceTag(entity.getResourceTag())
                .status(status)
                .heartbeatAt(entity.getHeartbeatAt())
                .currentLoad(null)
                .drainStartedAt(entity.getDrainStartedAt())
                .drainDeadlineAt(entity.getDrainDeadlineAt())
                .port(entity.getPort())
                .taskCapabilities(taskCapabilities)
                .sharedFallback(sharedFallback)
                .build();
    }

    private ConsoleApprovalCommandResponse toApprovalResponse(ApprovalCommandEntity entity) {
        String rawPayloadJson = entity.getPayloadJson();
        String maskedPayloadJson = SecretMasking.maskSensitiveJson(rawPayloadJson);
        Long id = entity.getId();
        String tenantId = display(entity.getTenantId());
        String approvalNo = display(entity.getApprovalNo());
        String approvalType = display(entity.getApprovalType());
        String actionType = display(entity.getActionType());
        String targetType = display(entity.getTargetType());
        String targetId = display(entity.getTargetId());
        String approvalStatus = display(entity.getApprovalStatus());
        String requesterId = display(entity.getRequesterId());
        String approverId = display(entity.getApproverId());
        String rejectionReason = display(entity.getRejectionReason());
        String approvalReason = display(entity.getApprovalReason());
        String sourceTraceId = display(entity.getSourceTraceId());
        String sourceIdempotencyKey = display(entity.getSourceIdempotencyKey());
        return ConsoleApprovalCommandResponse.builder()
                .id(id)
                .tenantId(tenantId)
                .approvalNo(approvalNo)
                .approvalType(approvalType)
                .actionType(actionType)
                .targetType(targetType)
                .targetId(targetId)
                .payloadJson(maskedPayloadJson)
                .approvalStatus(approvalStatus)
                .requesterId(requesterId)
                .approverId(approverId)
                .rejectionReason(rejectionReason)
                .approvalReason(approvalReason)
                .sourceTraceId(sourceTraceId)
                .sourceIdempotencyKey(sourceIdempotencyKey)
                .approvedAt(entity.getApprovedAt())
                .executedAt(entity.getExecutedAt())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
