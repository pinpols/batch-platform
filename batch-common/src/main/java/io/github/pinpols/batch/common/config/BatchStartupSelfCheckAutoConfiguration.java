package io.github.pinpols.batch.common.config;

import java.util.Arrays;
import java.util.stream.Collectors;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.pinpols.batch.common.health.BatchStartupSelfCheck;
import io.github.pinpols.batch.common.health.BatchStartupSelfCheckProperties;
import io.github.pinpols.batch.common.health.FlywayStartupChecker;
import io.github.pinpols.batch.common.health.StartupFlywayChecker;
import io.github.pinpols.batch.common.mapper.InformationSchemaMapper;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.micrometer.core.instrument.MeterRegistry;

@AutoConfiguration
@ConditionalOnProperty(
        prefix = "batch.startup-self-check",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@EnableConfigurationProperties({BatchStartupSelfCheckProperties.class, BatchFlywayProperties.class})
/** 按开关装配启动期基础设施与迁移自检。 */
public class BatchStartupSelfCheckAutoConfiguration {

    @Bean
    public BatchStartupSelfCheck batchStartupSelfCheck(
            InformationSchemaMapper informationSchemaMapper,
            BatchStartupSelfCheckProperties properties,
            ObjectProvider<StartupFlywayChecker> flywayCheckerProvider,
            ConfigurableApplicationContext applicationContext,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        return new BatchStartupSelfCheck(
                informationSchemaMapper, properties, flywayCheckerProvider, applicationContext, meterRegistryProvider);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(
            name = {"org.flywaydb.core.Flyway", "org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy"
            })
    static class FlywayStartupCheckConfiguration {

        @Bean
        StartupFlywayChecker startupFlywayChecker(ObjectProvider<Flyway> flywayProvider) {
            return new FlywayStartupChecker(flywayProvider);
        }

        @Bean
        @ConditionalOnMissingBean
        FlywayMigrationStrategy batchFlywayMigrationStrategy(BatchFlywayProperties properties) {
            return flyway -> executeFlywayStrategy(flyway, properties);
        }

        static void executeFlywayStrategy(Flyway flyway, BatchFlywayProperties properties) {
            String mode = properties.normalizedMode();
            if (BatchFlywayProperties.MODE_MIGRATE.equals(mode)) {
                flyway.migrate();
                return;
            }
            if (BatchFlywayProperties.MODE_VALIDATE_ONLY.equals(mode)) {
                flyway.validate();
                MigrationInfo[] pending = flyway.info().pending();
                if (EmptyValues.isNotEmpty(pending)) {
                    String versions = Arrays.stream(pending)
                            .map(info -> info.getVersion() == null ? info.getDescription() : "V" + info.getVersion())
                            .collect(Collectors.joining(", "));
                    throw new IllegalStateException("FATAL: batch.flyway.mode=validate-only detected "
                            + pending.length
                            + " pending Flyway migration(s): "
                            + versions
                            + "; run the standalone DB migration job before starting application pods");
                }
                return;
            }
            throw new IllegalStateException("FATAL: unsupported batch.flyway.mode='"
                    + properties.getMode()
                    + "' (expected 'migrate' or 'validate-only')");
        }
    }
}
