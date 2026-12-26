package io.github.pinpols.batch.console.domain.rbac.entity;

import java.time.Instant;

import lombok.Data;

@Data
public class ConsoleUserRecoveryCodeEntity {
    private Long id;
    private String tenantId;
    private Long accountId;
    private String codeHash;
    private Instant usedAt;
    private Instant createdAt;
}
