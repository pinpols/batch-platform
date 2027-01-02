package io.github.pinpols.batch.console.application.ops;

import static io.github.pinpols.batch.console.shared.query.ConsoleQuerySupport.*;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.OutboxPublishStatus;
import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.utils.ConsoleTextSanitizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.application.contract.query.OutboxDeliveryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxEventQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxRetryLogQueryRequest;
import io.github.pinpols.batch.console.domain.ops.mapper.ConsoleOutboxEventReadMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxDeliveryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxRetryLogMapper;
import io.github.pinpols.batch.console.domain.ops.query.OutboxDeliveryLogCountQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxDeliveryLogQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxEventQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxRetryLogQuery;
import io.github.pinpols.batch.console.domain.ops.view.OutboxDeliveryLogRow;
import io.github.pinpols.batch.console.domain.ops.view.OutboxEventRow;
import io.github.pinpols.batch.console.domain.ops.view.OutboxRetryLogRow;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.view.ConsoleOutboxDeliveryLogResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOutboxEventResponse;
import io.github.pinpols.batch.console.shared.view.ConsoleOutboxRetryLogResponse;

/** 控制台 Outbox 事件、重试与投递日志只读查询服务。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ConsoleOutboxQueryService {

    private final TenantIdResolver tenantGuard;
    private final ConsoleOutboxEventReadMapper consoleOutboxEventReadMapper;
    private final OutboxRetryLogMapper outboxRetryLogMapper;
    private final OutboxDeliveryLogMapper outboxDeliveryLogMapper;
    private final LocalizedErrorRenderer localizedErrorRenderer;

    public PageResponse<ConsoleOutboxEventResponse> outboxEvents(OutboxEventQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        StatusFilter statusFilter = resolveStatusFilter(request.getPublishStatus(), request.getPublishStatuses());
        Long cursorId = decodeCursorId(request.getCursor());
        OutboxEventQuery query = OutboxEventQuery.builder()
                .tenantId(tenantId)
                .eventId(request.getEventId())
                .publishStatus(statusFilter.singleStatus())
                .publishStatuses(statusFilter.multiStatuses())
                .eventType(trimToNull(request.getEventType()))
                .eventKey(trimToNull(request.getEventKey()))
                .aggregateType(trimToNull(request.getAggregateType()))
                .aggregateId(request.getAggregateId())
                .traceId(trimToNull(request.getTraceId()))
                .keyword(trimToNull(request.getKeyword()))
                .hasRetryRecord(request.getHasRetryRecord())
                .pageRequest(pageRequest)
                .cursorId(cursorId)
                .build();
        List<OutboxEventRow> rows = consoleOutboxEventReadMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toOutboxEventResponse, OutboxEventRow::id);
        }
        long total = consoleOutboxEventReadMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toOutboxEventResponse);
    }

    public PageResponse<ConsoleOutboxRetryLogResponse> outboxRetries(OutboxRetryLogQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        StatusFilter statusFilter = resolveStatusFilter(request.getRetryStatus(), request.getRetryStatuses());
        Long cursorId = decodeCursorId(request.getCursor());
        OutboxRetryLogQuery query = OutboxRetryLogQuery.builder()
                .tenantId(tenantId)
                .outboxEventId(request.getOutboxEventId())
                .retryStatus(statusFilter.singleStatus())
                .retryStatuses(statusFilter.multiStatuses())
                .eventKey(trimToNull(request.getEventKey()))
                .eventType(trimToNull(request.getEventType()))
                .traceId(trimToNull(request.getTraceId()))
                .keyword(trimToNull(request.getKeyword()))
                .pageRequest(pageRequest)
                .cursorId(cursorId)
                .build();
        List<OutboxRetryLogRow> rows = outboxRetryLogMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toOutboxRetryResponse, OutboxRetryLogRow::id);
        }
        long total = outboxRetryLogMapper.countByQuery(query);
        return page(pageRequest, total, rows, this::toOutboxRetryResponse);
    }

    public PageResponse<ConsoleOutboxDeliveryLogResponse> outboxDeliveries(OutboxDeliveryLogQueryRequest request) {
        boolean cursorMode = request.getCursor() != null;
        PageRequest pageRequest = cursorMode
                ? new PageRequest(1, request.getPageSize())
                : new PageRequest(request.getPageNo(), request.getPageSize());
        OutboxDeliveryLogQuery query = buildOutboxDeliveryLogQuery(request, pageRequest);
        List<OutboxDeliveryLogRow> rows = outboxDeliveryLogMapper.selectByQuery(query);
        if (cursorMode) {
            return cursorPage(pageRequest, rows, this::toOutboxDeliveryResponse, OutboxDeliveryLogRow::id);
        }
        OutboxDeliveryLogCountQuery outboxDeliveryLogCountQuery = toOutboxDeliveryCountQuery(query);
        long total = outboxDeliveryLogMapper.countByQuery(outboxDeliveryLogCountQuery);
        return page(pageRequest, total, rows, this::toOutboxDeliveryResponse);
    }

    private OutboxDeliveryLogCountQuery toOutboxDeliveryCountQuery(OutboxDeliveryLogQuery query) {
        return OutboxDeliveryLogCountQuery.builder()
                .tenantId(query.tenantId())
                .outboxEventId(query.outboxEventId())
                .deliveryStatus(query.deliveryStatus())
                .deliveryStatuses(query.deliveryStatuses())
                .eventType(query.eventType())
                .eventKey(query.eventKey())
                .targetTopic(query.targetTopic())
                .traceId(query.traceId())
                .keyword(query.keyword())
                .pageRequest(query.pageRequest())
                .build();
    }

    private OutboxDeliveryLogQuery buildOutboxDeliveryLogQuery(
            OutboxDeliveryLogQueryRequest request, PageRequest pageRequest) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        StatusFilter statusFilter = resolveStatusFilter(request.getDeliveryStatus(), request.getDeliveryStatuses());
        Long cursorId = decodeCursorId(request.getCursor());
        return OutboxDeliveryLogQuery.builder()
                .tenantId(tenantId)
                .outboxEventId(request.getOutboxEventId())
                .deliveryStatus(statusFilter.singleStatus())
                .deliveryStatuses(statusFilter.multiStatuses())
                .eventType(trimToNull(request.getEventType()))
                .eventKey(trimToNull(request.getEventKey()))
                .targetTopic(trimToNull(request.getTargetTopic()))
                .traceId(trimToNull(request.getTraceId()))
                .keyword(trimToNull(request.getKeyword()))
                .pageRequest(pageRequest)
                .cursorId(cursorId)
                .build();
    }

    private record StatusFilter(String singleStatus, List<String> multiStatuses) {}

    private StatusFilter resolveStatusFilter(String singleRaw, String multiRaw) {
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

    private static String trimToNull(String raw) {
        if (EmptyValues.isBlank(raw)) {
            return null;
        }
        return raw.trim();
    }

    private List<String> parseCsvStatuses(String raw) {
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

    private ConsoleOutboxEventResponse toOutboxEventResponse(OutboxEventRow row) {
        String status = row.publishStatus();
        boolean republishable = OutboxPublishStatus.FAILED.code().equals(status)
                || OutboxPublishStatus.GIVE_UP.code().equals(status);
        int retryRecordCount = row.retryRecordCount() == null ? 0 : row.retryRecordCount();
        return ConsoleOutboxEventResponse.builder()
                .id(row.id())
                .tenantId(row.tenantId())
                .aggregateType(row.aggregateType())
                .aggregateId(row.aggregateId())
                .eventType(row.eventType())
                .eventKey(row.eventKey())
                .publishStatus(status)
                .publishAttempt(row.publishAttempt())
                .nextPublishAt(row.nextPublishAt())
                .traceId(row.traceId())
                .priority(row.priority())
                .retryRecordCount(retryRecordCount)
                .latestRetryStatus(row.latestRetryStatus())
                .republishable(republishable)
                .createdAt(row.createdAt())
                .updatedAt(row.updatedAt())
                .build();
    }

    private ConsoleOutboxRetryLogResponse toOutboxRetryResponse(OutboxRetryLogRow row) {
        return ConsoleOutboxRetryLogResponse.builder()
                .id(row.id())
                .outboxEventId(row.outboxEventId())
                .tenantId(row.tenantId())
                .eventType(row.eventType())
                .eventKey(row.eventKey())
                .traceId(row.traceId())
                .retryStatus(row.retryStatus())
                .retryCount(row.retryCount())
                .retryPolicy(row.retryPolicy())
                .nextRetryAt(row.nextRetryAt())
                .createdAt(row.createdAt())
                .updatedAt(row.updatedAt())
                .build();
    }

    private ConsoleOutboxDeliveryLogResponse toOutboxDeliveryResponse(OutboxDeliveryLogRow row) {
        String errorKey = row.errorKey();
        String displayableErrorArgs = SecretMasking.maskSensitiveJson(row.errorArgs());
        String fallbackErrorMessage = row.errorMessage();
        String renderedError = localizedErrorRenderer.render(errorKey, displayableErrorArgs, fallbackErrorMessage);
        String errorMessage = safeOutboxDeliveryError(renderedError);
        return ConsoleOutboxDeliveryLogResponse.builder()
                .id(row.id())
                .outboxEventId(row.outboxEventId())
                .tenantId(row.tenantId())
                .eventType(row.eventType())
                .eventKey(row.eventKey())
                .traceId(row.traceId())
                .deliveryStatus(row.deliveryStatus())
                .targetTopic(row.targetTopic())
                .deliveryAttempt(row.deliveryAttempt())
                .errorMessage(errorMessage)
                .createdAt(row.createdAt())
                .updatedAt(row.updatedAt())
                .build();
    }

    private static String safeOutboxDeliveryError(String value) {
        if (value == null) {
            return null;
        }
        String normalized = ConsoleTextSanitizer.normalize(HtmlUtils.htmlUnescape(value));
        if (!SwallowedExceptionLogger.containsCredentialSyntax(normalized)) {
            return value;
        }
        int maxLength = Math.max(4, normalized.length());
        return SwallowedExceptionLogger.safeMessage(normalized, maxLength);
    }
}
