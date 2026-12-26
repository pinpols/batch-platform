package io.github.pinpols.batch.console.domain.rbac.entity;

import java.time.Instant;

import lombok.Data;

@Data
public class ConsoleUserPasskeyEntity {
    private Long id;
    private String tenantId;
    private Long accountId;
    private String userHandle;
    private String credentialId;
    private String publicKeySpki;
    private String keyAlgorithm;
    private long signCount;
    private String label;
    private String transports;
    private boolean backupEligible;
    private boolean backupState;
    private Instant createdAt;
    private Instant lastUsedAt;
}
