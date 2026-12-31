package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;

@DisplayName("Console JWT 双密钥平滑轮换验签（BE-REL-1231）")
class ConsoleJwtServiceDualSecretTest {

    private static final String OLD_SECRET = "old-production-jwt-secret-key-2026-01-abcdef123456";
    private static final String NEW_SECRET = "new-production-jwt-secret-key-2026-12-fedcba654321";

    @Test
    @DisplayName("轮换窗口内应接受旧密钥签发的令牌，移除旧密钥后拒绝旧令牌")
    void should_verify_previous_key_token_during_rotation_and_reject_after_removal() {
        ConsoleSessionRegistry sessionRegistry = mock(ConsoleSessionRegistry.class);
        when(sessionRegistry.currentSessionVersion("alice", "t1")).thenReturn(1L);
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");

        ConsoleSecurityProperties oldProps = new ConsoleSecurityProperties();
        oldProps.setJwtSecret(OLD_SECRET);
        oldProps.setSingleSessionEnabled(false);
        ConsoleJwtService oldService = new ConsoleJwtService(oldProps, sessionRegistry, env);
        oldService.validateSecuritySecrets();
        ConsoleAuthTokenResponse oldToken = oldService.issueToken("alice", "t1", Set.of("ROLE_ADMIN"), 1L);

        // 阶段 1：切主密钥为 NEW_SECRET，同时把 OLD_SECRET 放入 previousJwtSecrets
        ConsoleSecurityProperties rotatingProps = new ConsoleSecurityProperties();
        rotatingProps.setJwtSecret(NEW_SECRET);
        rotatingProps.setPreviousJwtSecrets(List.of(OLD_SECRET));
        rotatingProps.setSingleSessionEnabled(false);
        ConsoleJwtService rotatingService = new ConsoleJwtService(rotatingProps, sessionRegistry, env);
        rotatingService.validateSecuritySecrets();

        assertThat(rotatingService.authenticate(oldToken.accessToken()).username())
                .isEqualTo("alice");
        ConsoleAuthTokenResponse newToken = rotatingService.issueToken("alice", "t1", Set.of("ROLE_ADMIN"), 1L);
        assertThat(rotatingService.authenticate(newToken.accessToken()).username())
                .isEqualTo("alice");

        // 阶段 2：轮换完成移除 OLD_SECRET，旧令牌失效，新令牌仍有效
        ConsoleSecurityProperties finalProps = new ConsoleSecurityProperties();
        finalProps.setJwtSecret(NEW_SECRET);
        finalProps.setSingleSessionEnabled(false);
        ConsoleJwtService finalService = new ConsoleJwtService(finalProps, sessionRegistry, env);
        finalService.validateSecuritySecrets();

        assertThat(finalService.authenticate(newToken.accessToken()).username()).isEqualTo("alice");
        assertThatThrownBy(() -> finalService.authenticate(oldToken.accessToken()))
                .isInstanceOf(Exception.class);
    }

    @Test
    @DisplayName("生产 profile 下应拒绝过短的过渡期旧 JWT 密钥")
    void should_reject_weak_previous_jwt_secret_in_production() {
        ConsoleSessionRegistry sessionRegistry = mock(ConsoleSessionRegistry.class);
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");
        ConsoleSecurityProperties props = new ConsoleSecurityProperties();
        props.setJwtSecret(NEW_SECRET);
        props.setPreviousJwtSecrets(List.of("too-short-secret"));

        ConsoleJwtService service = new ConsoleJwtService(props, sessionRegistry, env);
        assertThatThrownBy(service::validateSecuritySecrets)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("previous-jwt-secrets[0]");
    }
}
