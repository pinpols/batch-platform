package io.github.pinpols.batch.console.domain.rbac.param;

import lombok.Builder;

/** Passkey 凭证使用计数与备份状态更新参数。 */
@Builder
public record ConsolePasskeyUsageUpdateParam(
        long id, String tenantId, long accountId, long signCount, boolean backupState) {}
