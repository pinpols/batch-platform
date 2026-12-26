package io.github.pinpols.batch.console.domain.rbac.application.contract.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** TOTP 管理与 MFA 登录二步验证请求模型。 */
public final class ConsoleTotpRequests {

    private ConsoleTotpRequests() {}

    public record Confirm(@NotBlank @Size(min = 6, max = 12) String code) {}

    public record Disable(
            @NotBlank @Size(max = 256) String currentPassword,
            @NotBlank @Size(min = 6, max = 32) String code) {}

    public record RegenerateRecovery(
            @NotBlank @Size(max = 256) String currentPassword) {}

    public record VerifyMfaLogin(
            @NotBlank @Size(max = 128) String challengeId,
            @NotBlank @Size(min = 6, max = 32) String code,
            Boolean trustDevice,
            @Size(max = 128) String deviceName) {

        public VerifyMfaLogin(String challengeId, String code) {
            this(challengeId, code, Boolean.FALSE, null);
        }
    }
}
