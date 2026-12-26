package io.github.pinpols.batch.console.domain.rbac.application.contract.request;

import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** WebAuthn Passkey 注册、登录与管理请求模型。 */
public final class ConsolePasskeyRequests {

    private ConsolePasskeyRequests() {}

    public record RegisterVerify(
            @NotBlank @Size(max = 128) String challengeId,
            @NotBlank @Size(max = 512) String credentialId,
            @NotBlank String clientDataJson,
            @NotBlank String authenticatorData,
            @NotBlank String publicKeySpki,
            Integer publicKeyAlgorithm,
            @NotBlank @Size(min = 1, max = 128) String label,
            List<String> transports) {}

    public record LoginOptions(@Size(max = 128) String username) {}

    public record LoginVerify(
            @NotBlank @Size(max = 128) String challengeId,
            @NotBlank @Size(max = 512) String credentialId,
            @NotBlank String clientDataJson,
            @NotBlank String authenticatorData,
            @NotBlank String signature) {}

    public record Rename(@NotBlank @Size(min = 1, max = 128) String label) {}
}
