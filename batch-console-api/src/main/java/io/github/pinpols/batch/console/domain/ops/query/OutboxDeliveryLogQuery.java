package io.github.pinpols.batch.console.domain.ops.query;

import java.util.List;

import lombok.Builder;

import io.github.pinpols.batch.common.model.PageRequest;

@Builder
public record OutboxDeliveryLogQuery(
        String tenantId,
        String deliveryStatus,
        List<String> deliveryStatuses,
        String eventType,
        String eventKey,
        String targetTopic,
        String traceId,
        PageRequest pageRequest,
        Long cursorId) {}
