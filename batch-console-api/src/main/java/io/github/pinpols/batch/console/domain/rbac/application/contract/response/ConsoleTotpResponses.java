package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/** TOTP 绑定状态、初始化、确认与恢复码相关响应模型。 */
public final class ConsoleTotpResponses {

    private ConsoleTotpResponses() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Status(boolean enabled, Instant enrolledAt, int remainingRecoveryCodes) {}

    public record Setup(String secret, String otpauthUri, String issuer, String accountName) {}

    public record RecoveryCodes(boolean enabled, List<String> recoveryCodes) {}

    public record DisableResult(boolean disabled, boolean sessionsRevoked, boolean reauthenticationRequired) {}
}
