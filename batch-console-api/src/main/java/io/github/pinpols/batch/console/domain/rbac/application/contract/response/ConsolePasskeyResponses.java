package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/** WebAuthn Passkey 注册、登录与凭证列表响应模型。 */
public final class ConsolePasskeyResponses {

    private ConsolePasskeyResponses() {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Summary(
            long id,
            String label,
            List<String> transports,
            boolean backupEligible,
            boolean backupState,
            Instant createdAt,
            Instant lastUsedAt) {}

    public record RegisterOptions(
            String challengeId,
            String challenge,
            String rpId,
            String rpName,
            String userHandle,
            String username,
            String displayName,
            List<String> excludeCredentialIds,
            long timeoutMs) {}

    public record LoginOptions(
            String challengeId, String challenge, String rpId, List<String> allowCredentialIds, long timeoutMs) {}
}
