package io.github.pinpols.batch.console.domain.ops.query;

import java.util.List;

import lombok.Builder;

import io.github.pinpols.batch.common.model.PageRequest;

/** 绑定一次countByQuery操作；字段可空性、筛选与状态条件沿用原映射语句和上游校验。 */
@Builder
public record OutboxDeliveryLogCountQuery(
        String tenantId,
        Long outboxEventId,
        String deliveryStatus,
        List<String> deliveryStatuses,
        String eventType,
        String eventKey,
        String targetTopic,
        String traceId,
        String keyword,
        PageRequest pageRequest) {}
