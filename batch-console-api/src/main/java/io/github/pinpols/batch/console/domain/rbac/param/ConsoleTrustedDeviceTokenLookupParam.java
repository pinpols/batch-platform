package io.github.pinpols.batch.console.domain.rbac.param;

import java.time.OffsetDateTime;

import lombok.Builder;

/** 按令牌哈希查询有效可信设备的具名参数。 */
@Builder
public record ConsoleTrustedDeviceTokenLookupParam(
        String tokenHash, String tenantId, long accountId, OffsetDateTime now, OffsetDateTime idleCutoff) {}
