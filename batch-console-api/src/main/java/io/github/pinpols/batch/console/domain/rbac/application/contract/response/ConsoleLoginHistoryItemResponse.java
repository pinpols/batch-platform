package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import java.time.Instant;

/** 当前登录用户近期认证活动明细（只读，含方式、设备摘要、IP、时间与结果，不含敏感凭据）。 */
public record ConsoleLoginHistoryItemResponse(
        long id,
        String action,
        String result,
        String errorCode,
        String clientIp,
        String deviceLabel,
        Instant occurredAt) {}
