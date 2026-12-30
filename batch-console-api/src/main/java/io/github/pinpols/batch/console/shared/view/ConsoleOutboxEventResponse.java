package io.github.pinpols.batch.console.shared.view;

import java.time.Instant;

import lombok.Builder;

/** Outbox 事件主表只读响应（包含重试记录计数、最近重试态与服务端判定的可重投标记）。 */
@Builder
public record ConsoleOutboxEventResponse(
        Long id,
        String tenantId,
        String aggregateType,
        Long aggregateId,
        String eventType,
        String eventKey,
        String publishStatus,
        Integer publishAttempt,
        Instant nextPublishAt,
        String traceId,
        Integer priority,
        Integer retryRecordCount,
        String latestRetryStatus,
        Boolean republishable,
        Instant createdAt,
        Instant updatedAt) {}
