package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import java.time.Instant;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.pinpols.batch.console.shared.audit.AuditActionOverridable;

/**
 * 登录 / 换 token 响应。
 *
 * <p>P1-1 (pre-launch audit 2026-05-18)：{@code accessToken} 仅在 controller 内部用于构造 HttpOnly
 * cookie,响应到客户端前必须 {@link #withoutToken()} 抹除,否则 JS 可读 body → 抵消 cookie 防 XSS。{@link
 * JsonInclude.Include#NON_NULL} 保证抹除后字段不出现在 JSON。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConsoleAuthTokenResponse(
        String accessToken,
        String tokenType,
        Instant issuedAt,
        Instant expiresAt,
        String username,
        String tenantId,
        Set<String> authorities,
        boolean mustChangePassword,
        String authStatus,
        Instant sessionCreatedAt,
        Instant authenticatedAt,
        Instant lastStrongAuthAt,
        Set<String> authMethods,
        String authLevel,
        String challengeId,
        Boolean trustedDeviceEligible)
        implements AuditActionOverridable {

    public static final String STATUS_AUTHENTICATED = "AUTHENTICATED";
    public static final String STATUS_MFA_REQUIRED = "MFA_REQUIRED";
    public static final String STATUS_MFA_ENROLLMENT_REQUIRED = "MFA_ENROLLMENT_REQUIRED";
    public static final String STATUS_PASSWORD_CHANGE_REQUIRED = "PASSWORD_CHANGE_REQUIRED";
    public static final String STATUS_STEP_UP_REQUIRED = "STEP_UP_REQUIRED";

    public ConsoleAuthTokenResponse(
            String accessToken,
            String tokenType,
            Instant issuedAt,
            Instant expiresAt,
            String username,
            String tenantId,
            Set<String> authorities,
            boolean mustChangePassword) {
        this(
                accessToken,
                tokenType,
                issuedAt,
                expiresAt,
                username,
                tenantId,
                authorities,
                mustChangePassword,
                STATUS_AUTHENTICATED,
                issuedAt,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    public ConsoleAuthTokenResponse(
            String accessToken,
            String tokenType,
            Instant issuedAt,
            Instant expiresAt,
            String username,
            String tenantId,
            Set<String> authorities,
            boolean mustChangePassword,
            String authStatus,
            Instant sessionCreatedAt,
            Instant authenticatedAt,
            Instant lastStrongAuthAt,
            Set<String> authMethods,
            String authLevel) {
        this(
                accessToken,
                tokenType,
                issuedAt,
                expiresAt,
                username,
                tenantId,
                authorities,
                mustChangePassword,
                authStatus,
                sessionCreatedAt,
                authenticatedAt,
                lastStrongAuthAt,
                authMethods,
                authLevel,
                null,
                null);
    }

    public ConsoleAuthTokenResponse(
            String accessToken,
            String tokenType,
            Instant issuedAt,
            Instant expiresAt,
            String username,
            String tenantId,
            Set<String> authorities,
            boolean mustChangePassword,
            String authStatus,
            Instant sessionCreatedAt,
            Instant authenticatedAt,
            Instant lastStrongAuthAt,
            Set<String> authMethods,
            String authLevel,
            String challengeId) {
        this(
                accessToken,
                tokenType,
                issuedAt,
                expiresAt,
                username,
                tenantId,
                authorities,
                mustChangePassword,
                authStatus,
                sessionCreatedAt,
                authenticatedAt,
                lastStrongAuthAt,
                authMethods,
                authLevel,
                challengeId,
                null);
    }

    /** 密码校验通过但需要完成 MFA 二步验证时返回；不签发令牌，不写 Cookie，不推进单会话版本。 */
    public static ConsoleAuthTokenResponse mfaRequired(
            String challengeId, String username, String tenantId, Instant issuedAt, Instant expiresAt) {
        return mfaRequired(challengeId, username, tenantId, issuedAt, expiresAt, false);
    }

    /** 密码校验通过但需要完成 MFA 二步验证时返回，并显式告知该账号是否允许签发可信设备。 */
    public static ConsoleAuthTokenResponse mfaRequired(
            String challengeId,
            String username,
            String tenantId,
            Instant issuedAt,
            Instant expiresAt,
            boolean trustedDeviceEligible) {
        return new ConsoleAuthTokenResponse(
                null,
                "Bearer",
                issuedAt,
                expiresAt,
                username,
                tenantId,
                Set.of(),
                false,
                STATUS_MFA_REQUIRED,
                null,
                null,
                null,
                null,
                null,
                challengeId,
                trustedDeviceEligible);
    }

    /** 抹掉 accessToken 字段,用于 controller 在写完 cookie 后返回给客户端的安全版本。 */
    public ConsoleAuthTokenResponse withoutToken() {
        return new ConsoleAuthTokenResponse(
                null,
                tokenType,
                issuedAt,
                expiresAt,
                username,
                tenantId,
                authorities,
                mustChangePassword,
                authStatus,
                sessionCreatedAt,
                authenticatedAt,
                lastStrongAuthAt,
                authMethods,
                authLevel,
                challengeId,
                trustedDeviceEligible);
    }

    /** 标注「建议更新密码」提示标志,保留其余字段。 */
    public ConsoleAuthTokenResponse withMustChangePassword(boolean flag) {
        return new ConsoleAuthTokenResponse(
                accessToken,
                tokenType,
                issuedAt,
                expiresAt,
                username,
                tenantId,
                authorities,
                flag,
                authStatus,
                sessionCreatedAt,
                authenticatedAt,
                lastStrongAuthAt,
                authMethods,
                authLevel,
                challengeId,
                trustedDeviceEligible);
    }

    @Override
    public String resolveAuditAction(String defaultAction) {
        if ("auth.login".equals(defaultAction)) {
            if (STATUS_MFA_REQUIRED.equals(authStatus)) {
                return "auth.login.mfa_challenge";
            }
            if (authStatus != null && !STATUS_AUTHENTICATED.equals(authStatus)) {
                return "auth.login.challenge";
            }
        }
        return defaultAction;
    }

    @Override
    public String resolveAuditOperatorId() {
        return username;
    }

    @Override
    public String resolveAuditTenantId() {
        return tenantId;
    }
}
