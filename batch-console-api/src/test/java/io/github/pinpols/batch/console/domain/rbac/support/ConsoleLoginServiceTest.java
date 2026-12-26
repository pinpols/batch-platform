package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleLoginRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTotpService;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTrustedDeviceService;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@ExtendWith(MockitoExtension.class)
@DisplayName("控制台登录服务:已初始化用户签发令牌, 口令错误或账号不存在时拒绝并隐藏原因")
class ConsoleLoginServiceTest {

    @Mock
    private ConsoleSessionRegistry sessionRegistry;

    @Mock
    private ConsoleJwtService jwtService;

    @Mock
    private ConsoleUserAccountServiceSupport userAccountService;

    @Mock
    private ConsolePasswordHasher passwordHasher;
    // 默认 mock:登录防护方法均 void/no-op,等效总开关关 → 既有用例行为不变。
    @Mock
    private LoginProtectionService loginProtectionService;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    private ConsoleLoginService loginService;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        loginService = new ConsoleLoginService(
                jwtService,
                sessionRegistry,
                userAccountService,
                passwordHasher,
                loginProtectionService,
                requestMetadataResolver);
    }

    @Test
    @DisplayName("登录成功:签发令牌并回填用户名, 租户与角色集合")
    void shouldIssueJwtForSeededUser() {
        ConsoleLoginRequest request = new ConsoleLoginRequest();
        request.setUsername("admin");
        request.setPassword("admin123");
        // 用户名全局唯一，按 username 查找，租户从账号记录中获取
        when(userAccountService.findByUsername("admin"))
                .thenReturn(Optional.of(new ConsoleUserAccount(
                        "default-tenant",
                        "admin",
                        "Console Admin",
                        ConsolePasswordHasherTest.SEED_ARGON2_ADMIN123,
                        Set.of("ROLE_ADMIN"),
                        true,
                        false)));
        when(passwordHasher.matches("admin123", ConsolePasswordHasherTest.SEED_ARGON2_ADMIN123))
                .thenReturn(true);
        when(sessionRegistry.nextSessionVersion("admin", "default-tenant")).thenReturn(7L);
        when(jwtService.issueToken(
                        org.mockito.ArgumentMatchers.argThat((ConsoleJwtService.TokenIssueSpec spec) -> spec != null
                                && "admin".equals(spec.username())
                                && "default-tenant".equals(spec.tenantId())
                                && Set.of("ROLE_ADMIN").equals(spec.authorities())
                                && spec.sessionVersion() == 7L
                                && Set.of("pwd").equals(spec.authMethods()))))
                .thenReturn(new ConsoleAuthTokenResponse(
                        "jwt",
                        "Bearer",
                        Instant.parse("2026-04-05T00:00:00Z"),
                        Instant.parse("2026-04-05T08:00:00Z"),
                        "admin",
                        "default-tenant",
                        Set.of("ROLE_ADMIN"),
                        false));

        var response = loginService.login(request);
        assertThat(response.username()).isEqualTo("admin");
        assertThat(response.tenantId()).isEqualTo("default-tenant");
        assertThat(response.authorities()).contains("ROLE_ADMIN");
    }

    @Test
    @DisplayName("口令错误:返回凭据无效错误, 不泄露账号是否存在")
    void shouldRejectWrongPassword() {
        ConsoleLoginRequest request = new ConsoleLoginRequest();
        request.setUsername("admin");
        request.setPassword("wrong");
        when(userAccountService.findByUsername("admin"))
                .thenReturn(Optional.of(new ConsoleUserAccount(
                        "default-tenant", "admin", "Console Admin", "hash", Set.of("ROLE_ADMIN"), true, false)));
        when(passwordHasher.matches("wrong", "hash")).thenReturn(false);

        assertThatThrownBy(() -> loginService.login(request))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("invalid_credentials");
    }

    @Test
    @DisplayName("账号不存在:同样返回凭据无效错误, 与口令错误不可区分")
    void shouldRejectUnknownUsername() {
        ConsoleLoginRequest request = new ConsoleLoginRequest();
        request.setUsername("nonexistent");
        request.setPassword("admin123");
        when(userAccountService.findByUsername("nonexistent")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> loginService.login(request))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("invalid_credentials");
    }

    @Test
    @DisplayName("MFA 挑战响应按账号策略显式返回 trustedDeviceEligible")
    @SuppressWarnings("unchecked")
    void shouldExposeTrustedDeviceEligibilityOnMfaChallenge() {
        ConsoleTotpService totpService = org.mockito.Mockito.mock(ConsoleTotpService.class);
        ConsoleAuthChallengeStore challengeStore = org.mockito.Mockito.mock(ConsoleAuthChallengeStore.class);
        ConsoleTrustedDeviceService trustedDeviceService = org.mockito.Mockito.mock(ConsoleTrustedDeviceService.class);
        ObjectProvider<ConsoleTotpService> totpProvider = org.mockito.Mockito.mock(ObjectProvider.class);
        ObjectProvider<ConsoleAuthChallengeStore> challengeProvider = org.mockito.Mockito.mock(ObjectProvider.class);
        ObjectProvider<ConsoleTrustedDeviceService> trustedProvider = org.mockito.Mockito.mock(ObjectProvider.class);
        when(totpProvider.getIfAvailable()).thenReturn(totpService);
        when(challengeProvider.getIfAvailable()).thenReturn(challengeStore);
        when(trustedProvider.getIfAvailable()).thenReturn(trustedDeviceService);

        ConsoleLoginService mfaLoginService = new ConsoleLoginService(
                new ConsoleSessionCompletionService(jwtService, sessionRegistry),
                userAccountService,
                passwordHasher,
                loginProtectionService,
                requestMetadataResolver,
                totpProvider,
                challengeProvider,
                trustedProvider);

        ConsoleUserAccount adminAccount =
                new ConsoleUserAccount("system", "admin", "Admin", "hash", Set.of("ROLE_ADMIN"), true, false);
        ConsoleUserAccount userAccount =
                new ConsoleUserAccount("t1", "alice", "Alice", "hash", Set.of("ROLE_TENANT_USER"), true, false);
        when(userAccountService.findByUsername("admin")).thenReturn(Optional.of(adminAccount));
        when(userAccountService.findByUsername("alice")).thenReturn(Optional.of(userAccount));
        when(passwordHasher.matches("pass", "hash")).thenReturn(true);
        when(totpService.isEnabledForUsername("admin")).thenReturn(true);
        when(totpService.isEnabledForUsername("alice")).thenReturn(true);
        when(trustedDeviceService.isAccountEligible(adminAccount)).thenReturn(false);
        when(trustedDeviceService.isAccountEligible(userAccount)).thenReturn(true);
        when(challengeStore.create(ConsoleAuthChallengeStore.Purpose.MFA_LOGIN, "mfa", "admin", "system", null, null))
                .thenReturn(new ConsoleAuthChallengeStore.StoredChallenge(
                        "chal-admin",
                        ConsoleAuthChallengeStore.Purpose.MFA_LOGIN,
                        "mfa",
                        "admin",
                        "system",
                        null,
                        null,
                        Instant.parse("2026-12-26T08:05:00Z")));
        when(challengeStore.create(ConsoleAuthChallengeStore.Purpose.MFA_LOGIN, "mfa", "alice", "t1", null, null))
                .thenReturn(new ConsoleAuthChallengeStore.StoredChallenge(
                        "chal-alice",
                        ConsoleAuthChallengeStore.Purpose.MFA_LOGIN,
                        "mfa",
                        "alice",
                        "t1",
                        null,
                        null,
                        Instant.parse("2026-12-26T08:05:00Z")));

        ConsoleLoginRequest adminReq = new ConsoleLoginRequest();
        adminReq.setUsername("admin");
        adminReq.setPassword("pass");
        ConsoleAuthTokenResponse adminResp = mfaLoginService.login(adminReq, null, "UA");
        assertThat(adminResp.authStatus()).isEqualTo(ConsoleAuthTokenResponse.STATUS_MFA_REQUIRED);
        assertThat(adminResp.trustedDeviceEligible()).isFalse();

        ConsoleLoginRequest userReq = new ConsoleLoginRequest();
        userReq.setUsername("alice");
        userReq.setPassword("pass");
        ConsoleAuthTokenResponse userResp = mfaLoginService.login(userReq, null, "UA");
        assertThat(userResp.authStatus()).isEqualTo(ConsoleAuthTokenResponse.STATUS_MFA_REQUIRED);
        assertThat(userResp.trustedDeviceEligible()).isTrue();
    }
}
