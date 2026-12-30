package io.github.pinpols.batch.console.domain.ops.view;

import java.time.Instant;

/**
 * batch.outbox_event 只读列表行投影（ConsoleOutboxEventReadMapper.selectByQuery，固定 15 列）。
 *
 * <p>聚合事件当前发布状态及关联 {@code event_outbox_retry} 的条数与最近状态，用于无重试记录事件识别与核对补发。
 */
public record OutboxEventRow(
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
        Instant createdAt,
        Instant updatedAt) {}
