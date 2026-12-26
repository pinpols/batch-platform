package io.github.pinpols.batch.console.domain.audit.application.contract.response;

import java.time.Instant;

/** 个人中心展示的单条近期认证活动摘要。 */
public record ConsoleLoginHistoryItemResponse(
        Long id,
        String action,
        String result,
        String errorCode,
        String clientIp,
        String deviceLabel,
        Instant occurredAt) {}
