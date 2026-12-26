package io.github.pinpols.batch.console.domain.rbac.param;

import java.time.OffsetDateTime;

import lombok.Builder;

/** 撤销超出单账号配额上限的最旧活跃可信设备参数。 */
@Builder
public record ConsoleTrustedDeviceOverflowRevokeParam(
        String tenantId, long accountId, int keepCount, OffsetDateTime now, OffsetDateTime idleCutoff) {}
