package io.github.pinpols.batch.console.domain.ops.view;

import java.time.Instant;

/**
 * event_outbox_retry 行投影（OutboxRetryLogMapper.selectByQuery，固定 12 列，snake_case 键）。
 *
 * <p>retry_policy 列在 SQL 中显式置 null（该表无此业务列），行类型按可空 String 承载。
 * next_retry_at 为 TIMESTAMPTZ 可空；trace_id 优先取重试行并回落至父 outbox_event。
 */
public record OutboxRetryLogRow(
        Long id,
        Long outboxEventId,
        String tenantId,
        String eventType,
        String eventKey,
        String traceId,
        String retryStatus,
        Integer retryCount,
        String retryPolicy,
        Instant nextRetryAt,
        Instant createdAt,
        Instant updatedAt) {}
