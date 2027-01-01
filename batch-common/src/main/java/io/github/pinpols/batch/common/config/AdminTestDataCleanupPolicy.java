package io.github.pinpols.batch.common.config;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.core.env.Environment;

/**
 * 测试数据清理能力的环境策略：正向 profile 白名单 + 显式配置开关双重 fail-closed。
 *
 * <p>不使用 {@code !prod} 等负向排除，避免非标环境名（自定义、空 profile、prod 的变体）被误放行。
 */
public final class AdminTestDataCleanupPolicy {

    public static final String ENABLED_PROPERTY = "batch.admin.test-data-cleanup.enabled";
    public static final Set<String> ALLOWED_PROFILES = Set.of("local", "dev", "test", "e2e");
    /** 任意命中即一票否决，防止 prod/staging 与 local/test 等混合 profile 绕过白名单；共享 Staging 同样禁用。 */
    public static final Set<String> DENIED_PROFILES =
            Set.of("prod", "production", "staging", "uat", "preprod", "pre-prod", "pre-production");

    private AdminTestDataCleanupPolicy() {}

    public static boolean isAllowed(Environment environment) {
        if (environment == null || !Boolean.parseBoolean(environment.getProperty(ENABLED_PROPERTY, "false"))) {
            return false;
        }
        List<String> profiles = Arrays.stream(environment.getActiveProfiles())
                .filter(profile -> profile != null)
                .map(profile -> profile.trim().toLowerCase(Locale.ROOT))
                .toList();
        boolean denied = profiles.stream().anyMatch(DENIED_PROFILES::contains);
        if (denied) {
            return false;
        }
        return profiles.stream().anyMatch(ALLOWED_PROFILES::contains);
    }
}
