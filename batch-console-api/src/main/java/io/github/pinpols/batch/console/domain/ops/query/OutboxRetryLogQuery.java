package io.github.pinpols.batch.console.domain.ops.query;

import java.util.List;

import lombok.Builder;

import io.github.pinpols.batch.common.model.PageRequest;

@Builder
public record OutboxRetryLogQuery(
        String tenantId,
        Long outboxEventId,
        String retryStatus,
        List<String> retryStatuses,
        String eventKey,
        String eventType,
        String traceId,
        String keyword,
        PageRequest pageRequest,
        Long cursorId) {}
