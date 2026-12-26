package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.shared.security.ConsoleAuthMethod;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.micrometer.core.instrument.MeterRegistry;

@DisplayName("统一认证完成服务：会话版本推进、认证等级与时间语义")
class ConsoleSessionCompletionServiceTest {

    @SuppressWarnings("unchecked")
    private ConsoleSessionRegistry createRegistry() {
        ConsoleSessionStore inMemoryStore = new ConsoleSessionStore() {
            private final Map<String, Long> versions = new ConcurrentHashMap<>();

            @Override
            public Long increment(String key) {
                return versions.merge(key, 1L, Long::sum);
            }

            @Override
            public void expire(String key, Duration ttl) {}

            @Override
            public String get(String key) {
                Long value = versions.get(key);
                return value == null ? null : String.valueOf(value);
            }

            @Override
            public void delete(String key) {
                versions.remove(key);
            }
        };
        ObjectProvider<MeterRegistry> meterProvider = mock(ObjectProvider.class);
        return new ConsoleSessionRegistry(inMemoryStore, new ConsoleSecurityProperties(), meterProvider);
    }

    private ConsoleJwtService createJwtService(ConsoleSessionRegistry registry) {
        ConsoleSecurityProperties props = new ConsoleSecurityProperties();
        props.setJwtSecret("stage-a-test-jwt-secret-with-more-than-32-chars!!");
        props.setSingleSessionEnabled(true);
        ConsoleJwtService jwtService = new ConsoleJwtService(props, registry, new MockEnvironment());
        jwtService.validateSecuritySecrets();
        return jwtService;
    }

    @Test
    @DisplayName("完成强认证时推进会话版本并写入认证方式、等级与时间")
    void shouldBumpSessionVersionAndEmbedAuthTimeAndAmrOnComplete() {
        ConsoleSessionRegistry registry = createRegistry();
        ConsoleJwtService jwtService = createJwtService(registry);
        ConsoleSessionCompletionService service = new ConsoleSessionCompletionService(jwtService, registry);

        ConsoleUserAccount account =
                new ConsoleUserAccount("t-1", "alice", "Alice", "hash", Set.of(ConsoleRoles.TENANT_ADMIN), true, true);
        Instant authTime = Instant.ofEpochSecond(1_766_700_000L);

        ConsoleAuthTokenResponse response = service.completeAuthentication(
                account, Set.of(ConsoleAuthMethod.PASSWORD.amr(), ConsoleAuthMethod.TOTP.amr()), authTime);

        assertThat(response.authStatus()).isEqualTo(ConsoleAuthTokenResponse.STATUS_AUTHENTICATED);
        assertThat(response.mustChangePassword()).isTrue();
        assertThat(response.sessionCreatedAt()).isNotNull();
        assertThat(response.authenticatedAt()).isEqualTo(authTime);
        assertThat(response.lastStrongAuthAt()).isEqualTo(authTime);
        assertThat(response.authLevel()).isEqualTo("STRONG");
        assertThat(response.authMethods()).containsExactlyInAnyOrder("pwd", "totp");
        assertThat(registry.currentSessionVersion("alice", "t-1")).isEqualTo(1L);

        ConsolePrincipal principal = jwtService.authenticate(response.accessToken());
        assertThat(principal.username()).isEqualTo("alice");
        assertThat(principal.tenantId()).isEqualTo("t-1");
        assertThat(principal.authenticatedAt()).isEqualTo(authTime);
        assertThat(principal.lastStrongAuthAt()).isEqualTo(authTime);
        assertThat(principal.authLevel().name()).isEqualTo("STRONG");
        assertThat(principal.authMethods()).containsExactlyInAnyOrder("pwd", "totp");
    }

    @Test
    @DisplayName("OIDC 缺少认证时间时不伪造 authenticatedAt 或强认证等级")
    void shouldNotFabricateAuthenticatedAtOrStrongAuthWhenOidcLacksAuthTime() {
        ConsoleSessionRegistry registry = createRegistry();
        ConsoleJwtService jwtService = createJwtService(registry);
        ConsoleSessionCompletionService service = new ConsoleSessionCompletionService(jwtService, registry);

        ConsoleUserAccount account =
                new ConsoleUserAccount("t-1", "carol", "Carol", "hash", Set.of(ConsoleRoles.TENANT_USER), true, false);

        ConsoleAuthTokenResponse response =
                service.completeAuthentication(account, Set.of(ConsoleAuthMethod.OIDC.amr()), null);

        assertThat(response.sessionCreatedAt()).isNotNull();
        assertThat(response.authenticatedAt()).isNull();
        assertThat(response.lastStrongAuthAt()).isNull();
        assertThat(response.authLevel()).isEqualTo("STANDARD");

        ConsolePrincipal principal = jwtService.authenticate(response.accessToken());
        assertThat(principal.authenticatedAt()).isNull();
        assertThat(principal.lastStrongAuthAt()).isNull();
        assertThat(principal.authLevel().name()).isEqualTo("STANDARD");
        assertThat(principal.authMethods()).containsExactly("oidc");
    }

    @Test
    @DisplayName("缺少 amr 的历史令牌解析为 UNKNOWN 而非密码认证")
    void shouldResolveLegacyTokenWithoutAmrToUnknownInsteadOfPassword() {
        ConsoleSessionRegistry registry = createRegistry();
        ConsoleJwtService jwtService = createJwtService(registry);
        long version = registry.nextSessionVersion("dave", "t-1");

        ConsoleAuthTokenResponse response = jwtService.issueToken("dave", "t-1", Set.of(ConsoleRoles.AUDITOR), version);

        ConsolePrincipal principal = jwtService.authenticate(response.accessToken());
        assertThat(principal.authMethods()).isEmpty();
        assertThat(principal.authLevel().name()).isEqualTo("UNKNOWN");
        assertThat(principal.authenticatedAt()).isNull();
        assertThat(principal.lastStrongAuthAt()).isNull();
    }

    @Test
    @DisplayName("已停用账号拒绝完成认证且不推进会话版本")
    void shouldRejectDisabledAccountWithoutBumpingSessionVersion() {
        ConsoleSessionRegistry registry = createRegistry();
        ConsoleJwtService jwtService = createJwtService(registry);
        ConsoleSessionCompletionService service = new ConsoleSessionCompletionService(jwtService, registry);

        ConsoleUserAccount disabled =
                new ConsoleUserAccount("t-1", "bob", "Bob", "hash", Set.of(ConsoleRoles.TENANT_USER), false, false);

        assertThatThrownBy(() -> service.completeAuthentication(
                        disabled, Set.of(ConsoleAuthMethod.PASSWORD.amr()), Instant.now()))
                .isInstanceOf(BizException.class);
        assertThat(registry.currentSessionVersion("bob", "t-1")).isEqualTo(0L);
    }
}
