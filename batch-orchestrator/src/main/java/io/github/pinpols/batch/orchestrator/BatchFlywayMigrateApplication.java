package io.github.pinpols.batch.orchestrator;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.output.MigrateResult;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import lombok.extern.slf4j.Slf4j;

/**
 * 独立平台库 Flyway 一次性迁移入口（BE-REL-1231）。
 *
 * <p>供 Compose 预迁移与 Kubernetes Helm pre-install/pre-upgrade Job 调用：仅加载属性绑定与
 * {@link FlywayAutoConfiguration}，不扫描业务组件，不启动 Web、Quartz、Kafka、Redis、S3、MyBatis
 * 或 {@code @Scheduled} 定时任务。执行 {@code migrate()}、{@code validate()} 与
 * {@code pending == 0} 校验后关闭上下文并明确以退出码 0/1 退出。
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@ImportAutoConfiguration({
    ConfigurationPropertiesAutoConfiguration.class,
    PropertyPlaceholderAutoConfiguration.class,
    FlywayAutoConfiguration.class
})
public class BatchFlywayMigrateApplication {

    public static void main(String[] args) {
        System.exit(execute(args));
    }

    static int execute(String... args) {
        return execute(BatchFlywayMigrateApplication.class, args);
    }

    static int execute(Class<?> primarySource, String... args) {
        SpringApplication application = createSpringApplication(primarySource);
        try (ConfigurableApplicationContext context = application.run(args)) {
            if (context.getBeanProvider(Flyway.class).getIfAvailable() == null) {
                log.error(
                        "FATAL: standalone Flyway bean was not initialized; ensure spring.flyway.enabled=true and datasource URL is configured");
                return 1;
            }
            return 0;
        } catch (Exception ex) {
            log.error("FATAL: standalone Flyway migration failed", ex);
            return 1;
        }
    }

    static SpringApplication createSpringApplication() {
        return createSpringApplication(BatchFlywayMigrateApplication.class);
    }

    static SpringApplication createSpringApplication(Class<?> primarySource) {
        SpringApplication application = new SpringApplication(primarySource);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setDefaultProperties(Map.of(
                "spring.main.web-application-type", "none",
                "spring.flyway.enabled", "true",
                "spring.flyway.url", "${spring.datasource.url}"));
        return application;
    }

    @Bean
    FlywayMigrationStrategy standaloneFlywayMigrationStrategy() {
        return BatchFlywayMigrateApplication::migrateAndVerify;
    }

    static void migrateAndVerify(Flyway flyway) {
        MigrateResult result = flyway.migrate();
        flyway.validate();
        MigrationInfo[] pending = flyway.info().pending();
        if (pending != null && pending.length > 0) {
            String versions = Arrays.stream(pending)
                    .map(info -> info.getVersion() == null ? info.getDescription() : "V" + info.getVersion())
                    .collect(Collectors.joining(", "));
            throw new IllegalStateException("FATAL: standalone Flyway migration finished with "
                    + pending.length
                    + " pending migration(s): "
                    + versions);
        }
        log.info(
                "Standalone Flyway migration and validation completed: migrationsExecuted={}, targetSchemaVersion={}",
                result == null ? 0 : result.migrationsExecuted,
                result == null ? null : result.targetSchemaVersion);
    }
}
