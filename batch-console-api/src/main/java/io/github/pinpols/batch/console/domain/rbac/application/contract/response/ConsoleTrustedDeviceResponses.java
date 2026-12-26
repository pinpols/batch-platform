package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import java.time.Instant;
import java.util.List;

/** 可信设备管理 REST 响应模型。 */
public final class ConsoleTrustedDeviceResponses {

    private ConsoleTrustedDeviceResponses() {}

    public record DeviceSummary(
            long id,
            String deviceName,
            String lastIp,
            Instant createdAt,
            Instant lastUsedAt,
            Instant expiresAt,
            boolean currentDevice) {}

    public record DeviceList(boolean eligible, int maxDevices, int ttlDays, int idleDays, List<DeviceSummary> items) {}

    public record RevokeResult(int revokedCount, boolean currentDeviceCleared) {}
}
