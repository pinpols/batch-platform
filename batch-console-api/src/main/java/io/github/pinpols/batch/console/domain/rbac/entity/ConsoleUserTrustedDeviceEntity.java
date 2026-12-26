package io.github.pinpols.batch.console.domain.rbac.entity;

import java.time.OffsetDateTime;

import lombok.Data;

/** {@code batch.console_user_trusted_device} 实体。 */
@Data
public class ConsoleUserTrustedDeviceEntity {

    private Long id;
    private String tenantId;
    private Long accountId;
    private String deviceTokenHash;
    private String deviceName;
    private String userAgent;
    private String lastIp;
    private OffsetDateTime createdAt;
    private OffsetDateTime lastUsedAt;
    private OffsetDateTime expiresAt;
    private OffsetDateTime revokedAt;
}
