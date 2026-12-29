package io.github.pinpols.batch.console.domain.rbac.service;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.console.config.ConsoleOidcProperties;
import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleLoginRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthCapabilitiesResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthProfileResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleLoginPublicKeyResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleJwtService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleLoginKeyPairService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleLoginService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleMenuRegistry;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSessionCompletionService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSessionRegistry;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleUserAccount;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleUserAccountServiceSupport;
import io.github.pinpols.batch.console.shared.security.ConsoleAuthMethod;
import io.github.pinpols.batch.console.shared.security.ConsoleCapabilityProvider;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/**
 * Console 认证应用层：登录 / 签发 token / 返回当前用户画像（含菜单）的 facade。
 *
 * <p>关键语义：
 *
 * <ul>
 *   <li><b>每次 issueToken 都递增 session version</b>（{@link ConsoleSessionRegistry#nextSessionVersion}）
 *       —— 新登录自动踢旧会话，同一账号无法多端并存（{@code singleSessionEnabled=true} 时生效）。
 *   <li><b>tenantId 解析顺序</b>：Principal.tenantId → request metadata → {@code defaultTenantId} 回退。
 *       前两个缺失时用默认租户而不是拒绝，兼容无 Principal 的边界场景（如 legacy header-only）。
 *   <li><b>authorities 收口</b>：仅接受四类正式角色。无角色或包含旧角色的会话直接拒绝，不做兼容映射。
 *   <li><b>profile 带菜单</b>：{@link ConsoleAuthProfileResponse} 除身份字段外还附带 {@link
 *       ConsoleMenuRegistry#filterByAuthorities} 过滤后的菜单树，前端不需再单独拉菜单接口。
 * </ul>
 */
@Service
public class ConsoleAuthApplicationService {

    private final ConsoleJwtService jwtService;
    private final ConsoleLoginService loginService;
    private final ConsoleLoginKeyPairService loginKeyPairService;
    private final ConsoleSessionRegistry sessionRegistry;
    private final ConsoleSessionCompletionService sessionCompletionService;
    private final ConsoleSecurityProperties securityProperties;
    private final ConsoleRequestMetadataResolver requestMetadataResolver;
    private final ConsoleMenuRegistry menuRegistry;
    private final ConsoleUserAccountServiceSupport userAccountService;
    private final List<ConsoleCapabilityProvider> capabilityProviders;
    private final ObjectProvider<ConsoleOidcProperties> oidcPropertiesProvider;

    @Autowired
    public ConsoleAuthApplicationService(
            ConsoleJwtService jwtService,
            ConsoleLoginService loginService,
            ConsoleLoginKeyPairService loginKeyPairService,
            ConsoleSessionRegistry sessionRegistry,
            ConsoleSessionCompletionService sessionCompletionService,
            ConsoleSecurityProperties securityProperties,
            ConsoleRequestMetadataResolver requestMetadataResolver,
            ConsoleMenuRegistry menuRegistry,
            ConsoleUserAccountServiceSupport userAccountService,
            List<ConsoleCapabilityProvider> capabilityProviders,
            ObjectProvider<ConsoleOidcProperties> oidcPropertiesProvider) {
        this.jwtService = jwtService;
        this.loginService = loginService;
        this.loginKeyPairService = loginKeyPairService;
        this.sessionRegistry = sessionRegistry;
        this.sessionCompletionService = sessionCompletionService;
        this.securityProperties = securityProperties;
        this.requestMetadataResolver = requestMetadataResolver;
        this.menuRegistry = menuRegistry;
        this.userAccountService = userAccountService;
        this.capabilityProviders = capabilityProviders;
        this.oidcPropertiesProvider = oidcPropertiesProvider;
    }

    /** 兼容既有非 Spring 单测的 9 参数构造器。 */
    public ConsoleAuthApplicationService(
            ConsoleJwtService jwtService,
            ConsoleLoginService loginService,
            ConsoleLoginKeyPairService loginKeyPairService,
            ConsoleSessionRegistry sessionRegistry,
            ConsoleSecurityProperties securityProperties,
            ConsoleRequestMetadataResolver requestMetadataResolver,
            ConsoleMenuRegistry menuRegistry,
            ConsoleUserAccountServiceSupport userAccountService,
            List<ConsoleCapabilityProvider> capabilityProviders) {
        this(
                jwtService,
                loginService,
                loginKeyPairService,
                sessionRegistry,
                new ConsoleSessionCompletionService(jwtService, sessionRegistry),
                securityProperties,
                requestMetadataResolver,
                menuRegistry,
                userAccountService,
                capabilityProviders,
                null);
    }

    public ConsoleAuthTokenResponse login(ConsoleLoginRequest request) {
        ConsoleLoginRequest resolved = resolveLoginRequest(request);
        return loginService.login(resolved);
    }

    public ConsoleAuthTokenResponse login(ConsoleLoginRequest request, String trustedDeviceToken, String userAgent) {
        ConsoleLoginRequest resolved = resolveLoginRequest(request);
        return loginService.login(resolved, trustedDeviceToken, userAgent);
    }

    public ConsoleAuthTokenResponse verifyMfaLogin(String challengeId, String code) {
        return loginService.verifyMfaLogin(challengeId, code);
    }

    public ConsoleLoginService.MfaVerificationResult verifyMfaLoginWithDevice(
            String challengeId, String code, boolean trustDevice, String deviceName, String userAgent) {
        return loginService.verifyMfaLoginWithDevice(challengeId, code, trustDevice, deviceName, userAgent);
    }

    /** 在认证用例入口解密登录凭据，并执行加密登录策略。 */
    private ConsoleLoginRequest resolveLoginRequest(ConsoleLoginRequest request) {
        if (request == null) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.auth.invalid_credentials");
        }
        if (request.isEncrypted()) {
            String plaintext =
                    loginKeyPairService.decrypt(request.getEncryptedKey(), request.getIv(), request.getCiphertext());
            ConsoleLoginRequest decoded = JsonUtils.fromJson(plaintext, ConsoleLoginRequest.class);
            if (decoded == null) {
                throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.encryption_failed");
            }
            if (decoded.getCaptchaToken() == null) {
                decoded.setCaptchaToken(request.getCaptchaToken());
            }
            return decoded;
        }
        if (securityProperties.getLoginEncryption().isRequired()) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.encryption_required");
        }
        return request;
    }

    /** 按登录加密配置提供公钥；关闭加密时拒绝该用例。 */
    public ConsoleLoginPublicKeyResponse loginPublicKey() {
        if (!securityProperties.getLoginEncryption().isEnabled()) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.auth.encryption_unavailable");
        }
        return new ConsoleLoginPublicKeyResponse(
                "RSA-OAEP-256", loginKeyPairService.publicKeyPem(), loginKeyPairService.fingerprint());
    }

    /** 返回当前环境启用的统一认证能力矩阵，供登录页与个人中心安全设置发现。 */
    public ConsoleAuthCapabilitiesResponse authCapabilities() {
        ConsoleOidcProperties oidcProperties =
                oidcPropertiesProvider == null ? null : oidcPropertiesProvider.getIfAvailable();
        boolean oidcEnabled = oidcProperties != null && oidcProperties.isEnabled();
        String oidcRegistrationId = oidcEnabled ? oidcProperties.getRegistrationId() : null;
        ConsoleSecurityProperties.AuthCapabilities caps = securityProperties.getAuthCapabilities();
        return new ConsoleAuthCapabilitiesResponse(
                true,
                oidcEnabled,
                oidcRegistrationId,
                caps != null && caps.isPasskeyEnabled(),
                caps != null && caps.isTotpEnabled(),
                caps != null && caps.isTrustedDeviceEnabled());
    }

    /**
     * 普通换票先回查数据库有效账号，拒绝已禁用/已删除/跨租户失配主体，并以最新角色签发令牌；
     * 同时透传既有会话创建时间、实际认证时间与最近强认证时间，绝不刷新强认证时间。
     */
    public ConsoleAuthTokenResponse issueToken(Authentication authentication) {
        String username = username(authentication);
        String tenantId = tenantId(authentication);
        if (EmptyValues.isBlank(username) || EmptyValues.isBlank(tenantId)) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials");
        }
        ConsoleUserAccount account = userAccountService
                .findByUsername(username)
                .filter(ConsoleUserAccount::enabled)
                .filter(user -> tenantId.equals(user.tenantId()))
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials"));
        Set<String> resolvedAuthorities = account.authorities();
        if (!ConsoleRoles.isFormalRoleSet(resolvedAuthorities)) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials");
        }
        long sessionVersion = sessionRegistry.nextSessionVersion(account.username(), account.tenantId());
        ConsolePrincipal principal = consolePrincipal(authentication);
        Instant sessionCreatedAt = principal == null ? null : principal.sessionCreatedAt();
        Instant authenticatedAt = principal == null ? null : principal.authenticatedAt();
        Instant lastStrongAuthAt = principal == null ? null : principal.lastStrongAuthAt();
        Set<String> authMethods = principal == null ? Set.of() : principal.authMethods();
        ConsoleJwtService.TokenIssueSpec tokenIssueSpec = new ConsoleJwtService.TokenIssueSpec(
                account.username(),
                account.tenantId(),
                resolvedAuthorities,
                sessionVersion,
                sessionCreatedAt,
                authenticatedAt,
                lastStrongAuthAt,
                authMethods);
        return jwtService.issueToken(tokenIssueSpec);
    }

    /** OIDC 只负责证明外部身份；签发平台会话时仍重新读取本地账号状态和角色，并走统一完成管道。 */
    public ConsoleAuthTokenResponse issueToken(ConsolePrincipal principal) {
        if (principal == null || !ConsoleRoles.isFormalRoleSet(principal.authorities())) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials");
        }
        ConsoleUserAccount account = userAccountService
                .findByUsername(principal.username())
                .filter(ConsoleUserAccount::enabled)
                .filter(user -> principal.tenantId().equals(user.tenantId()))
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials"));
        Set<String> methods = EmptyValues.isEmpty(principal.authMethods())
                ? Set.of(ConsoleAuthMethod.OIDC.amr())
                : principal.authMethods();
        // OIDC 若 IdP 未提供 auth_time，则 authenticatedAt 保持 null，不把回调时间伪造为刚刚完成身份验证。
        return sessionCompletionService.completeAuthentication(account, methods, principal.authenticatedAt());
    }

    public ConsoleAuthProfileResponse profile(Authentication authentication) {
        Set<String> auths = authorities(authentication);
        String username = username(authentication);
        String resolvedTenantId = tenantId(authentication);
        List<ConsoleMenuRegistry.MenuGroup> menus = menuRegistry.filterByAuthorities(auths);
        Set<String> profileCapabilities = capabilities(username, auths);
        boolean passwordChangeRequired = mustChangePassword(username);
        ConsolePrincipal principal = consolePrincipal(authentication);
        Instant sessionCreatedAt = principal == null ? null : principal.sessionCreatedAt();
        Instant authenticatedAt = principal == null ? null : principal.authenticatedAt();
        Instant lastStrongAuthAt = principal == null ? null : principal.lastStrongAuthAt();
        Set<String> authMethods = principal == null ? Set.of() : principal.authMethods();
        String authLevel = principal == null || principal.authLevel() == null
                ? null
                : principal.authLevel().name();
        Instant expiresAt = principal == null ? null : principal.expiresAt();
        return new ConsoleAuthProfileResponse(
                username,
                resolvedTenantId,
                auths,
                menus,
                profileCapabilities,
                passwordChangeRequired,
                sessionCreatedAt,
                authenticatedAt,
                lastStrongAuthAt,
                EmptyValues.isEmpty(authMethods) ? null : authMethods,
                authLevel,
                expiresAt);
    }

    private ConsolePrincipal consolePrincipal(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof ConsolePrincipal principal) {
            return principal;
        }
        return null;
    }

    private Set<String> capabilities(String username, Set<String> authorities) {
        Set<String> resolved = new LinkedHashSet<>();
        for (ConsoleCapabilityProvider provider : capabilityProviders) {
            resolved.addAll(provider.resolveCapabilities(username, authorities));
        }
        return Set.copyOf(resolved);
    }

    private boolean mustChangePassword(String username) {
        return username != null
                && userAccountService
                        .findByUsername(username)
                        .map(ConsoleUserAccount::mustChangePassword)
                        .orElse(false);
    }

    private String username(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof ConsolePrincipal principal) {
            return principal.username();
        }
        if (authentication != null && authentication.getPrincipal() instanceof UserDetails userDetails) {
            return userDetails.getUsername();
        }
        return authentication == null ? null : authentication.getName();
    }

    private String tenantId(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof ConsolePrincipal principal) {
            return principal.tenantId();
        }
        // N-3：requestMetadataResolver.current() 在非 Servlet 上下文（@Async / 后台任务）可能
        // 返回全 null 字段的 mock metadata；对 null 的链式调用会 NPE。这里整段防御。
        ConsoleRequestMetadata metadata = requestMetadataResolver.current();
        String resolved = metadata == null ? null : metadata.tenantId();
        return EmptyValues.isBlank(resolved) ? securityProperties.getDefaultTenantId() : resolved;
    }

    // S2259 无法识别 EmptyValues 的空值契约及下方 instanceof 守卫。
    private Set<String> authorities(Authentication authentication) {
        Set<String> resolved = new LinkedHashSet<>();
        boolean hasConsolePrincipal =
                authentication != null && authentication.getPrincipal() instanceof ConsolePrincipal;
        if (hasConsolePrincipal) {
            ConsolePrincipal principal = (ConsolePrincipal) authentication.getPrincipal();
            resolved.addAll(principal.authorities());
        } else if (authentication != null) {
            for (GrantedAuthority grantedAuthority : authentication.getAuthorities()) {
                resolved.add(grantedAuthority.getAuthority());
            }
        }
        if (EmptyValues.isEmpty(resolved) && !hasConsolePrincipal) {
            resolved.clear();
            resolved.addAll(securityProperties.getDefaultAuthorities());
        }
        if (!ConsoleRoles.isFormalRoleSet(resolved)) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.console_jwt.invalid");
        }
        return resolved;
    }
}
