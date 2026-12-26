package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.github.pinpols.batch.console.domain.rbac.support.ConsoleMenuRegistry.MenuGroup;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConsoleAuthProfileResponse(
        String username,
        String tenantId,
        Set<String> authorities,
        List<MenuGroup> menus,
        Set<String> capabilities,
        boolean mustChangePassword,
        Instant sessionCreatedAt,
        Instant authenticatedAt,
        Instant lastStrongAuthAt,
        Set<String> authMethods,
        String authLevel,
        Instant expiresAt) {

    public ConsoleAuthProfileResponse(
            String username,
            String tenantId,
            Set<String> authorities,
            List<MenuGroup> menus,
            Set<String> capabilities,
            boolean mustChangePassword) {
        this(
                username,
                tenantId,
                authorities,
                menus,
                capabilities,
                mustChangePassword,
                null,
                null,
                null,
                null,
                null,
                null);
    }
}
