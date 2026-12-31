package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("内部共享密钥双密钥平滑轮换校验（BE-REL-1231）")
class BatchSecurityPropertiesDualSecretTest {

    @Test
    @DisplayName("应同时接受主密钥与过渡期旧密钥，清空旧密钥后立即失效")
    void should_match_primary_and_previous_secrets_during_rotation() {
        BatchSecurityProperties props = new BatchSecurityProperties();
        props.setInternalSecret("prod-primary-secret-2026-abcdef");
        props.setPreviousInternalSecrets(List.of("prod-previous-secret-2026-123456"));

        assertThat(props.matchesInternalSecret("prod-primary-secret-2026-abcdef"))
                .isTrue();
        assertThat(props.matchesInternalSecret("prod-previous-secret-2026-123456"))
                .isTrue();
        assertThat(props.matchesInternalSecret("wrong-secret-000000000000000000"))
                .isFalse();
        assertThat(props.matchesInternalSecret("")).isFalse();
        assertThat(props.matchesInternalSecret(null)).isFalse();

        // 轮换窗口结束后清空旧密钥，旧密钥立即失效
        props.setPreviousInternalSecrets(List.of());
        assertThat(props.matchesInternalSecret("prod-previous-secret-2026-123456"))
                .isFalse();
    }

    @Test
    @DisplayName("生产 profile 下应拒绝过短或占位符过渡期旧密钥")
    void should_reject_weak_previous_internal_secret_in_production() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("spring.datasource.password", "unit-test-db-fixture-aaaaaaaaaaaaaaaa");
        env.setActiveProfiles("prod");
        BatchSecurityProperties props = new BatchSecurityProperties();
        props.setEnvironment(env);
        props.setInternalSecret("prod-primary-secret-2026-abcdef");
        props.setPreviousInternalSecrets(List.of("short"));

        assertThatThrownBy(props::validateSecuritySettings)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("previous-internal-secrets[0]");
    }
}
