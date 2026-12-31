package io.github.pinpols.batch.common.config;

import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/**
 * 平台库 Flyway 启动期执行模式配置（{@code batch.flyway}，BE-REL-1231）。
 *
 * <ul>
 *   <li>{@code migrate}（默认，开发/测试环境）：启动时自动执行 {@code flyway.migrate()}。
 *   <li>{@code validate-only}（生产业务 Pod 推荐）：不执行任何 DDL 迁移，在 Quartz/Kafka 启动前同步执行
 *       {@code flyway.validate()} 与零待执行迁移（{@code pending == 0}）校验，任一不满足立即 fail-fast 中止启动。
 * </ul>
 */
@Data
@ConfigurationProperties(prefix = "batch.flyway")
public class BatchFlywayProperties {

    public static final String MODE_MIGRATE = "migrate";
    public static final String MODE_VALIDATE_ONLY = "validate-only";

    /** 启动期 Flyway 执行模式：{@code migrate} 或 {@code validate-only}。 */
    private String mode = MODE_MIGRATE;

    public String normalizedMode() {
        return mode == null ? MODE_MIGRATE : mode.trim().toLowerCase(Locale.ROOT);
    }
}
