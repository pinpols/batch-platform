package io.github.pinpols.batch.console.domain.rbac.support;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

import org.springframework.stereotype.Service;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.shared.security.ConsoleAuthLevel;

/**
 * 统一认证完成管道：仅在账号所需全部认证因子通过后调用。
 *
 * <p>集中负责账号状态与正式角色复核、递增单会话版本号（避免 MFA 中间态误踢旧会话）及签发带
 * {@code sessionCreatedAt}/{@code authTime}/{@code lastStrongAuthAt}/{@code amr}/{@code authLevel} 的 JWT。
 */
@Service
public class ConsoleSessionCompletionService {

    private final ConsoleJwtService jwtService;
    private final ConsoleSessionRegistry sessionRegistry;

    public ConsoleSessionCompletionService(ConsoleJwtService jwtService, ConsoleSessionRegistry sessionRegistry) {
        this.jwtService = jwtService;
        this.sessionRegistry = sessionRegistry;
    }

    /**
     * 完成登录并签发平台会话。
     *
     * @param authenticatedAt 实际身份验证时间；OIDC 若 IdP 未提供 {@code auth_time} 时允许为 {@code null}，不伪造为回调时间。
     */
    public ConsoleAuthTokenResponse completeAuthentication(
            ConsoleUserAccount account, Set<String> authMethods, Instant authenticatedAt) {
        if (account == null || !account.enabled() || !ConsoleRoles.isFormalRoleSet(account.authorities())) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials");
        }
        String username = account.username();
        String tenantId = account.tenantId();
        long sessionVersion = sessionRegistry.nextSessionVersion(username, tenantId);
        Instant sessionCreatedAt = BatchDateTimeSupport.utcNow();
        Set<String> resolvedMethods = EmptyValues.isEmpty(authMethods) ? Set.of() : new LinkedHashSet<>(authMethods);
        ConsoleAuthLevel authLevel = ConsoleAuthLevel.fromAuthMethods(resolvedMethods);
        Instant lastStrongAuthAt = (authLevel == ConsoleAuthLevel.STRONG) ? authenticatedAt : null;
        ConsoleJwtService.TokenIssueSpec spec = new ConsoleJwtService.TokenIssueSpec(
                username,
                tenantId,
                new LinkedHashSet<>(account.authorities()),
                sessionVersion,
                sessionCreatedAt,
                authenticatedAt,
                lastStrongAuthAt,
                resolvedMethods);
        ConsoleAuthTokenResponse token = jwtService.issueToken(spec);
        return token.withMustChangePassword(account.mustChangePassword());
    }
}
