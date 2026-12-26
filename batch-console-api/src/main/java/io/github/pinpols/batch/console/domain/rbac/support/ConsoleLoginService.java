package io.github.pinpols.batch.console.domain.rbac.support;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.Preconditions;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleLoginRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTotpService;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTrustedDeviceService;
import io.github.pinpols.batch.console.shared.security.ConsoleAuthMethod;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/**
 * 控制台登录服务：按用户名全局查找账号、校验密码并通过统一认证完成管道签发 JWT。
 *
 * <p>关键安全点：
 *
 * <ul>
 *   <li><b>用户名全局唯一</b>：tenantId 从 {@code ConsoleUserAccount} 记录读取，<b>不接受</b>客户端请求里指定 ——防止已知账号名 +
 *       任意租户猜测越权。
 *   <li><b>统一错误消息</b>：账号不存在 / 账号禁用 / 密码错误都抛同一个 {@code invalidCredentials} （{@code UNAUTHORIZED} +
 *       "invalid username or password"），不向客户端泄露"用户是否存在"—— 防用户枚举攻击。
 *   <li><b>统一完成签发</b>：已启用 TOTP 时先返回一次性 {@code MFA_REQUIRED} 挑战，不推进单会话版本；所有必需因子通过后再交由
 *       {@link ConsoleSessionCompletionService} 递增会话版本并签发 JWT。
 * </ul>
 */
@Service
public class ConsoleLoginService {

    public record MfaVerificationResult(
            ConsoleAuthTokenResponse tokenResponse, ConsoleTrustedDeviceService.IssuedDevice issuedDevice) {}

    private final ConsoleSessionCompletionService sessionCompletionService;
    private final ConsoleUserAccountServiceSupport userAccountService;
    private final ConsolePasswordHasher passwordHasher;
    private final LoginProtectionService loginProtectionService;
    private final ConsoleRequestMetadataResolver requestMetadataResolver;
    private final ObjectProvider<ConsoleTotpService> totpServiceProvider;
    private final ObjectProvider<ConsoleAuthChallengeStore> challengeStoreProvider;
    private final ObjectProvider<ConsoleTrustedDeviceService> trustedDeviceServiceProvider;

    @Autowired
    public ConsoleLoginService(
            ConsoleSessionCompletionService sessionCompletionService,
            ConsoleUserAccountServiceSupport userAccountService,
            ConsolePasswordHasher passwordHasher,
            LoginProtectionService loginProtectionService,
            ConsoleRequestMetadataResolver requestMetadataResolver,
            ObjectProvider<ConsoleTotpService> totpServiceProvider,
            ObjectProvider<ConsoleAuthChallengeStore> challengeStoreProvider,
            ObjectProvider<ConsoleTrustedDeviceService> trustedDeviceServiceProvider) {
        this.sessionCompletionService = sessionCompletionService;
        this.userAccountService = userAccountService;
        this.passwordHasher = passwordHasher;
        this.loginProtectionService = loginProtectionService;
        this.requestMetadataResolver = requestMetadataResolver;
        this.totpServiceProvider = totpServiceProvider;
        this.challengeStoreProvider = challengeStoreProvider;
        this.trustedDeviceServiceProvider = trustedDeviceServiceProvider;
    }

    /** 兼容既有非 Spring 单测构造器。 */
    public ConsoleLoginService(
            ConsoleJwtService jwtService,
            ConsoleSessionRegistry sessionRegistry,
            ConsoleUserAccountServiceSupport userAccountService,
            ConsolePasswordHasher passwordHasher,
            LoginProtectionService loginProtectionService,
            ConsoleRequestMetadataResolver requestMetadataResolver) {
        this(
                new ConsoleSessionCompletionService(jwtService, sessionRegistry),
                userAccountService,
                passwordHasher,
                loginProtectionService,
                requestMetadataResolver,
                null,
                null,
                null);
    }

    public ConsoleAuthTokenResponse login(ConsoleLoginRequest request) {
        return login(request, null, null);
    }

    public ConsoleAuthTokenResponse login(ConsoleLoginRequest request, String trustedDeviceToken, String userAgent) {
        Preconditions.require(request != null, "login request is required");
        Preconditions.requireText(request.getUsername(), "username is required");
        Preconditions.requireText(request.getPassword(), "password is required");
        String username = request.getUsername();
        String clientIp = resolveClientIp();
        // 风控第一关:失败计数达阈值则要求验证码(不通过抛 CAPTCHA_REQUIRED);总开关关时静默放行。
        loginProtectionService.assertCaptchaSatisfied(username, clientIp, request.getCaptchaToken());
        // 用户名全局唯一，直接按 username 查找，租户从账号记录中获取
        Optional<ConsoleUserAccount> found = userAccountService.findByUsername(username);
        boolean credentialsValid = found.isPresent()
                && found.get().enabled()
                && passwordHasher.matches(request.getPassword(), found.get().passwordHash());
        if (!credentialsValid) {
            // 记失败 + 渐进退避(总开关关时 no-op),再抛统一的 invalid credentials(防用户枚举)。
            loginProtectionService.onLoginFailure(username, clientIp);
            throw invalidCredentials();
        }
        ConsoleUserAccount account = found.get();
        ConsoleTotpService totpService = totpServiceProvider == null ? null : totpServiceProvider.getIfAvailable();
        ConsoleAuthChallengeStore challengeStore =
                challengeStoreProvider == null ? null : challengeStoreProvider.getIfAvailable();
        if (totpService != null && challengeStore != null && totpService.isEnabledForUsername(account.username())) {
            ConsoleTrustedDeviceService trustedDeviceService =
                    trustedDeviceServiceProvider == null ? null : trustedDeviceServiceProvider.getIfAvailable();
            if (trustedDeviceService != null
                    && trustedDeviceService.verifyAndTouchTrustedDevice(
                            account, trustedDeviceToken, clientIp, userAgent)) {
                // 可信设备命中且符合角色策略：免重复输入 TOTP，认证等级按 STANDARD 记录（非强认证）
                loginProtectionService.onLoginSuccess(username);
                Set<String> trustedMethods =
                        Set.of(ConsoleAuthMethod.PASSWORD.amr(), ConsoleAuthMethod.TRUSTED_DEVICE.amr());
                Instant authenticatedAt = BatchDateTimeSupport.utcNow();
                return sessionCompletionService.completeAuthentication(account, trustedMethods, authenticatedAt);
            }
            // 严禁在 MFA 完成前递增 sessionVersion 或清旧会话，签发短时原子挑战等待二步校验
            Instant now = BatchDateTimeSupport.utcNow();
            ConsoleAuthChallengeStore.StoredChallenge challenge = challengeStore.create(
                    ConsoleAuthChallengeStore.Purpose.MFA_LOGIN,
                    "mfa",
                    account.username(),
                    account.tenantId(),
                    null,
                    null);
            boolean trustedDeviceEligible =
                    trustedDeviceService != null && trustedDeviceService.isAccountEligible(account);
            return ConsoleAuthTokenResponse.mfaRequired(
                    challenge.challengeId(),
                    account.username(),
                    account.tenantId(),
                    now,
                    challenge.expiresAt(),
                    trustedDeviceEligible);
        }
        loginProtectionService.onLoginSuccess(username);
        Set<String> passwordMethods = Set.of(ConsoleAuthMethod.PASSWORD.amr());
        Instant authenticatedAt = BatchDateTimeSupport.utcNow();
        return sessionCompletionService.completeAuthentication(account, passwordMethods, authenticatedAt);
    }

    /** 原子消费 MFA 登录挑战，校验 TOTP/恢复码后统一完成会话签发。 */
    public ConsoleAuthTokenResponse verifyMfaLogin(String challengeId, String code) {
        return verifyMfaLoginWithDevice(challengeId, code, false, null, null).tokenResponse();
    }

    /** 原子消费 MFA 登录挑战，校验通过后按需签发可信设备凭据并完成会话签发。 */
    public MfaVerificationResult verifyMfaLoginWithDevice(
            String challengeId, String code, boolean trustDevice, String deviceName, String userAgent) {
        ConsoleTotpService totpService = totpServiceProvider == null ? null : totpServiceProvider.getIfAvailable();
        ConsoleAuthChallengeStore challengeStore =
                challengeStoreProvider == null ? null : challengeStoreProvider.getIfAvailable();
        if (totpService == null || challengeStore == null || !totpService.isFeatureEnabled()) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.auth.totp_disabled");
        }
        ConsoleAuthChallengeStore.StoredChallenge challenge = challengeStore
                .consume(challengeId, ConsoleAuthChallengeStore.Purpose.MFA_LOGIN)
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.mfa_challenge_expired"));
        ConsoleUserAccount account = userAccountService
                .findByUsername(challenge.username())
                .filter(ConsoleUserAccount::enabled)
                .filter(user -> challenge.tenantId().equals(user.tenantId()))
                .orElseThrow(this::invalidCredentials);
        ConsoleAuthMethod secondFactor;
        try {
            secondFactor = totpService.verifyFactorForLogin(account.username(), code);
        } catch (BizException ex) {
            // MFA 动态码/恢复码失败同样计入账号风控，触发跨挑战渐进退避与人机验证保护
            loginProtectionService.onLoginFailure(account.username(), resolveClientIp());
            throw ex;
        }
        loginProtectionService.onLoginSuccess(account.username());
        ConsoleTrustedDeviceService.IssuedDevice issuedDevice = null;
        if (trustDevice && trustedDeviceServiceProvider != null) {
            ConsoleTrustedDeviceService trustedDeviceService = trustedDeviceServiceProvider.getIfAvailable();
            if (trustedDeviceService != null) {
                issuedDevice = trustedDeviceService
                        .issueTrustedDevice(account, deviceName, resolveClientIp(), userAgent)
                        .orElse(null);
            }
        }
        ConsoleAuthTokenResponse tokenResponse = sessionCompletionService.completeAuthentication(
                account, Set.of(ConsoleAuthMethod.PASSWORD.amr(), secondFactor.amr()), BatchDateTimeSupport.utcNow());
        return new MfaVerificationResult(tokenResponse, issuedDevice);
    }

    /** 从 request metadata 取客户端 IP(已按 trust-forwarded-headers 解析);非 Servlet 上下文回退空串。 */
    private String resolveClientIp() {
        ConsoleRequestMetadata metadata = requestMetadataResolver.current();
        String ip = metadata == null ? null : metadata.clientIp();
        return ip == null ? "" : ip;
    }

    private BizException invalidCredentials() {
        return BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials");
    }
}
