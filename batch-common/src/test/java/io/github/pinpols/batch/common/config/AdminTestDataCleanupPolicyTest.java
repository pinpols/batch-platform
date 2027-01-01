package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.mock.env.MockEnvironment;

@DisplayName("测试数据清理环境策略与装配条件：正向白名单与显式开关双重 fail-closed")
class AdminTestDataCleanupPolicyTest {

    @Test
    @DisplayName("环境为空或未显式开启开关时拒绝启用清理能力")
    void shouldDeny_whenEnvironmentNullOrSwitchDisabled() {
        assertThat(AdminTestDataCleanupPolicy.isAllowed(null)).isFalse();

        MockEnvironment disabledEnv = new MockEnvironment();
        disabledEnv.setActiveProfiles("test");
        assertThat(AdminTestDataCleanupPolicy.isAllowed(disabledEnv)).isFalse();

        disabledEnv.setProperty(AdminTestDataCleanupPolicy.ENABLED_PROPERTY, "false");
        assertThat(AdminTestDataCleanupPolicy.isAllowed(disabledEnv)).isFalse();
    }

    @Test
    @DisplayName("命中生产类拒绝 profile（即使混入白名单 profile）时一票否决")
    void shouldDeny_whenDeniedProfilePresentEvenWithAllowedProfile() {
        for (String denied : AdminTestDataCleanupPolicy.DENIED_PROFILES) {
            MockEnvironment env = new MockEnvironment();
            env.setProperty(AdminTestDataCleanupPolicy.ENABLED_PROPERTY, "true");
            env.setActiveProfiles("local", denied.toUpperCase());
            assertThat(AdminTestDataCleanupPolicy.isAllowed(env))
                    .as("profile %s must be denied", denied)
                    .isFalse();
        }
    }

    @Test
    @DisplayName("无 active profile 或非白名单自定义 profile 即使开启开关也拒绝")
    void shouldDeny_whenNoProfileOrUnknownProfile() {
        MockEnvironment emptyProfiles = new MockEnvironment();
        emptyProfiles.setProperty(AdminTestDataCleanupPolicy.ENABLED_PROPERTY, "true");
        assertThat(AdminTestDataCleanupPolicy.isAllowed(emptyProfiles)).isFalse();

        MockEnvironment unknownProfile = new MockEnvironment();
        unknownProfile.setProperty(AdminTestDataCleanupPolicy.ENABLED_PROPERTY, "true");
        unknownProfile.setActiveProfiles("custom-env");
        assertThat(AdminTestDataCleanupPolicy.isAllowed(unknownProfile)).isFalse();
    }

    @Test
    @DisplayName("白名单 profile 且显式开启开关时放行，Condition 委托策略结果一致")
    void shouldAllow_whenAllowedProfileAndExplicitlyEnabled() {
        AdminTestDataCleanupCondition condition = new AdminTestDataCleanupCondition();
        AnnotatedTypeMetadata metadata = mock(AnnotatedTypeMetadata.class);

        for (String allowed : AdminTestDataCleanupPolicy.ALLOWED_PROFILES) {
            MockEnvironment env = new MockEnvironment();
            env.setProperty(AdminTestDataCleanupPolicy.ENABLED_PROPERTY, "true");
            env.setActiveProfiles(" " + allowed.toUpperCase() + " ");

            ConditionContext ctx = mock(ConditionContext.class);
            when(ctx.getEnvironment()).thenReturn(env);

            assertThat(AdminTestDataCleanupPolicy.isAllowed(env)).isTrue();
            assertThat(condition.matches(ctx, metadata)).isTrue();
        }

        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setProperty(AdminTestDataCleanupPolicy.ENABLED_PROPERTY, "true");
        prodEnv.setActiveProfiles("prod");
        ConditionContext prodCtx = mock(ConditionContext.class);
        when(prodCtx.getEnvironment()).thenReturn(prodEnv);
        assertThat(condition.matches(prodCtx, metadata)).isFalse();
    }
}
