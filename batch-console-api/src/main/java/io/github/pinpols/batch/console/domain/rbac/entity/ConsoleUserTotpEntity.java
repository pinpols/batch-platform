package io.github.pinpols.batch.console.domain.rbac.entity;

import java.time.Instant;

import lombok.Data;

@Data
public class ConsoleUserTotpEntity {
    private Long accountId;
    private String tenantId;
    private String secretEncrypted;
    private boolean enabled;
    private Long lastUsedStep;
    private Instant enrolledAt;
    private Instant updatedAt;
}
