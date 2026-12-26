package io.github.pinpols.batch.console.shared.security;

import java.time.Instant;
import java.util.Set;

/**
 * 控制台认证后的最小身份载荷。
 *
 * <p>严格区分会话创建时间（{@code sessionCreatedAt}）、实际身份验证时间（{@code authenticatedAt}）与最近强认证时间（{@code
 * lastStrongAuthAt}），缺失信息保持 null/空集合而不伪造。
 */
public record ConsolePrincipal(
        String username,
        String tenantId,
        Set<String> authorities,
        Instant sessionCreatedAt,
        Instant authenticatedAt,
        Instant lastStrongAuthAt,
        Set<String> authMethods,
        ConsoleAuthLevel authLevel,
        Instant expiresAt) {

    public ConsolePrincipal {
        authorities = authorities == null ? Set.of() : Set.copyOf(authorities);
        authMethods = authMethods == null ? Set.of() : Set.copyOf(authMethods);
        authLevel = authLevel == null ? ConsoleAuthLevel.fromAuthMethods(authMethods) : authLevel;
    }

    public ConsolePrincipal(String username, String tenantId, Set<String> authorities) {
        this(username, tenantId, authorities, null, null, null, Set.of(), ConsoleAuthLevel.UNKNOWN, null);
    }

    public ConsolePrincipal(
            String username,
            String tenantId,
            Set<String> authorities,
            Instant authenticatedAt,
            Set<String> authMethods) {
        this(
                username,
                tenantId,
                authorities,
                null,
                authenticatedAt,
                null,
                authMethods,
                ConsoleAuthLevel.fromAuthMethods(authMethods),
                null);
    }
}
