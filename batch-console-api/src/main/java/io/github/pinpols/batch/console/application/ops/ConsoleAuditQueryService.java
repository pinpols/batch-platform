package io.github.pinpols.batch.console.application.ops;

import static io.github.pinpols.batch.console.shared.query.ConsoleQuerySupport.*;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.persistence.entity.AlertEventEntity;
import io.github.pinpols.batch.common.utils.ConsoleTextSanitizer;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.common.utils.SensitiveEvidenceMasking;
import io.github.pinpols.batch.console.application.contract.query.AuditLogQueryRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.query.ConsoleAiAuditLogQueryRequest;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.AiAuditLogResponse;
import io.github.pinpols.batch.console.domain.audit.entity.ConsoleAiAuditLogEntity;
import io.github.pinpols.batch.console.domain.audit.mapper.AuditLogMapper;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiAuditLogMapper;
import io.github.pinpols.batch.console.domain.audit.query.AuditLogQuery;
import io.github.pinpols.batch.console.domain.audit.query.ConsoleAiAuditLogQuery;
import io.github.pinpols.batch.console.domain.audit.view.FileAuditLogRow;
import io.github.pinpols.batch.console.domain.notification.application.contract.query.AlertEventQueryRequest;
import io.github.pinpols.batch.console.domain.notification.application.contract.response.ConsoleAlertEventResponse;
import io.github.pinpols.batch.console.domain.notification.mapper.AlertEventMapper;
import io.github.pinpols.batch.console.domain.notification.query.AlertEventQuery;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.view.ConsoleAuditLogResponse;

/** 控制台审计、AI 审计与告警事件只读查询服务。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ConsoleAuditQueryService {

    /**
     * AI 审计列表展示 prompt/response 预览与拒绝原因时的截断长度；
     * 写入侧同样截到 512 字符（console_ai_audit_log.refusal_reason 为 VARCHAR(512)，V11）。
     */
    private static final int AI_AUDIT_PREVIEW_DISPLAY_MAX_LENGTH = 512;

    private final TenantIdResolver tenantGuard;
    private final AuditLogMapper auditLogMapper;
    private final ConsoleAiAuditLogMapper consoleAiAuditLogMapper;
    private final AlertEventMapper alertEventMapper;
    private final BatchTimezoneProvider timezoneProvider;

    public PageResponse<ConsoleAuditLogResponse> auditLogs(AuditLogQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        AuditLogQuery query = buildAuditLogQuery(request, pageRequest);
        List<FileAuditLogRow> rows = auditLogMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toAuditLogResponse, FileAuditLogRow::id);
        }
        long total = auditLogMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toAuditLogResponse);
    }

    private AuditLogQuery buildAuditLogQuery(AuditLogQueryRequest request, PageRequest pageRequest) {
        AuditLogQuery query = new AuditLogQuery();
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        query.setTenantId(tenantId);
        query.setOperationType(request.getOperationType());
        query.setOperationResult(request.getOperationResult());
        query.setOperatorId(request.getOperatorId());
        String fileIdText = request.getFileId();
        Long fileId = parseLong(fileIdText, "fileId");
        query.setFileId(fileId);
        query.setTraceId(request.getTraceId());
        String fromTimeText = firstNonBlank(request.getFromTime(), request.getStartTime());
        ZoneId fromTimeZone = timezoneProvider.defaultZone();
        Instant fromTime = parseFlexibleInstant(fromTimeText, "fromTime", fromTimeZone);
        query.setFromTime(fromTime);
        String toTimeText = firstNonBlank(request.getToTime(), request.getEndTime());
        ZoneId toTimeZone = timezoneProvider.defaultZone();
        Instant toTime = parseFlexibleInstant(toTimeText, "toTime", toTimeZone);
        query.setToTime(toTime);
        query.setPageRequest(pageRequest);
        String cursor = request.getCursor();
        Long cursorId = decodeCursorId(cursor);
        query.setCursorId(cursorId);
        return query;
    }

    public PageResponse<ConsoleAuditLogResponse> executionLogs(AuditLogQueryRequest request) {
        return auditLogs(request);
    }

    public PageResponse<AiAuditLogResponse> aiAuditLogs(ConsoleAiAuditLogQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        ConsoleAiAuditLogQuery query = buildConsoleAiAuditLogQuery(request, pageRequest);
        List<ConsoleAiAuditLogEntity> rows = consoleAiAuditLogMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toAiAuditLogResponse, ConsoleAiAuditLogEntity::getId);
        }
        long total = consoleAiAuditLogMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toAiAuditLogResponse);
    }

    private ConsoleAiAuditLogQuery buildConsoleAiAuditLogQuery(
            ConsoleAiAuditLogQueryRequest request, PageRequest pageRequest) {
        String requestedTenantId = request.getTenantId();
        String tenantId = tenantGuard.resolveTenant(requestedTenantId);
        String sessionId = request.getSessionId();
        String operatorId = request.getOperatorId();
        String promptCategory = request.getPromptCategory();
        String promptDecision = request.getPromptDecision();
        String fromTimeText = request.getFromTime();
        Instant fromTime = parseInstant(fromTimeText, "fromTime");
        String toTimeText = request.getToTime();
        Instant toTime = parseInstant(toTimeText, "toTime");
        Long cursorId = decodeCursorId(request.getCursor());
        return new ConsoleAiAuditLogQuery(
                tenantId,
                sessionId,
                operatorId,
                promptCategory,
                promptDecision,
                fromTime,
                toTime,
                pageRequest,
                cursorId);
    }

    public PageResponse<ConsoleAlertEventResponse> alertEvents(AlertEventQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        AlertEventQuery query = buildAlertEventQuery(request, pageRequest, cursorMode);
        List<AlertEventEntity> rows = alertEventMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toAlertEventResponse, AlertEventEntity::getId);
        }
        long total = alertEventMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toAlertEventResponse);
    }

    private AlertEventQuery buildAlertEventQuery(
            AlertEventQueryRequest request, PageRequest pageRequest, boolean cursorMode) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        String severity = request.getSeverity();
        String status = request.getStatus();
        String alertType = request.getAlertType();
        String traceId = request.getTraceId();
        String startDateText = request.getStartDate();
        ZoneId startDateZone = timezoneProvider.defaultZone();
        Instant startDate = parseFlexibleInstant(startDateText, "startDate", startDateZone);
        String endDateText = request.getEndDate();
        ZoneId endDateZone = timezoneProvider.defaultZone();
        Instant endDate = parseFlexibleInstantEndOfDay(endDateText, "endDate", endDateZone);
        String cursor = request.getCursor();
        Long cursorId = decodeCursorId(cursor);
        return new AlertEventQuery(
                tenantId, severity, status, alertType, traceId, startDate, endDate, pageRequest, cursorId, cursorMode);
    }

    private ConsoleAuditLogResponse toAuditLogResponse(FileAuditLogRow row) {
        return ConsoleAuditLogResponse.builder()
                .id(row.id())
                .tenantId(row.tenantId())
                .fileId(row.fileId())
                .operationType(row.operationType())
                .operationResult(row.operationResult())
                .operatorType(row.operatorType())
                .operatorId(row.operatorId())
                .traceId(row.traceId())
                .evidenceRef(SensitiveEvidenceMasking.maskText(row.evidenceRef()))
                .detailSummary(SensitiveEvidenceMasking.maskJsonOrText(row.detailSummary()))
                .createdAt(row.createdAt())
                .build();
    }

    private AiAuditLogResponse toAiAuditLogResponse(ConsoleAiAuditLogEntity entity) {
        AiAuditLogResponse row = new AiAuditLogResponse();
        row.setId(entity.getId());
        row.setTenantId(entity.getTenantId());
        row.setRequestId(entity.getRequestId());
        row.setTraceId(entity.getTraceId());
        row.setSessionId(entity.getSessionId());
        row.setOperatorId(entity.getOperatorId());
        row.setPromptCategory(entity.getPromptCategory());
        row.setPromptDecision(entity.getPromptDecision());
        row.setModelName(entity.getModelName());
        String promptPreview = entity.getPromptPreview();
        String safePromptPreview = ConsoleTextSanitizer.safeDisplay(promptPreview, AI_AUDIT_PREVIEW_DISPLAY_MAX_LENGTH);
        row.setPromptPreview(safePromptPreview);
        String responsePreview = entity.getResponsePreview();
        String safeResponsePreview =
                ConsoleTextSanitizer.safeDisplay(responsePreview, AI_AUDIT_PREVIEW_DISPLAY_MAX_LENGTH);
        row.setResponsePreview(safeResponsePreview);
        String refusalReason = entity.getRefusalReason();
        String safeRefusalReason = ConsoleTextSanitizer.safeDisplay(refusalReason, AI_AUDIT_PREVIEW_DISPLAY_MAX_LENGTH);
        row.setRefusalReason(safeRefusalReason);
        row.setPromptTokens(entity.getPromptTokens());
        row.setCompletionTokens(entity.getCompletionTokens());
        row.setEstimatedCostUsd(entity.getEstimatedCostUsd());
        row.setCostStatus(entity.getCostStatus());
        row.setCreatedAt(entity.getCreatedAt());
        return row;
    }

    private ConsoleAlertEventResponse toAlertEventResponse(AlertEventEntity entity) {
        Long id = entity.getId();
        String tenantId = display(entity.getTenantId());
        String serviceName = display(entity.getServiceName());
        String alertType = display(entity.getAlertType());
        String severity = display(entity.getSeverity());
        String title = display(entity.getTitle());
        String detailJson = entity.getDetailJson();
        // detailJson 是结构化 JSON，客户端要解析出 jobInstanceId / workflowRunId 等跳转目标；
        // 只做敏感字段脱敏，不做 HTML 转义（转义会把引号变成实体导致 JSON.parse 失败），与审批 payloadJson 一致
        String displayDetailJson = SecretMasking.maskSensitiveJson(detailJson);
        String dedupFingerprint = display(entity.getDedupFingerprint());
        String traceId = display(entity.getTraceId());
        String status = display(entity.getStatus());
        return ConsoleAlertEventResponse.builder()
                .id(id)
                .tenantId(tenantId)
                .serviceName(serviceName)
                .alertType(alertType)
                .severity(severity)
                .title(title)
                .detailJson(displayDetailJson)
                .dedupFingerprint(dedupFingerprint)
                .occurrenceCount(entity.getOccurrenceCount())
                .firstSeenAt(entity.getFirstSeenAt())
                .lastSeenAt(entity.getLastSeenAt())
                .traceId(traceId)
                .status(status)
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
