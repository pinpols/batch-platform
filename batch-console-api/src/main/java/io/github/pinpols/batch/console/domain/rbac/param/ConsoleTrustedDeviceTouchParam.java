package io.github.pinpols.batch.console.domain.rbac.param;

import java.time.OffsetDateTime;

import lombok.Builder;

/** 刷新可信设备最近活跃时间与客户端信息的具名参数。 */
@Builder
public record ConsoleTrustedDeviceTouchParam(
        long id,
        String tenantId,
        long accountId,
        String lastIp,
        String userAgent,
        OffsetDateTime now,
        OffsetDateTime idleCutoff) {}
