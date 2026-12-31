package io.github.pinpols.batch.orchestrator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

import io.github.pinpols.batch.common.config.BatchStartupSelfCheckAutoConfiguration;
import io.github.pinpols.batch.common.mapper.InformationSchemaMapper;

@DisplayName("独立平台库 Flyway 迁移入口（BatchFlywayMigrateApplication）")
class BatchFlywayMigrateApplicationTest {

    @Test
    @DisplayName("migrateAndVerify 应按顺序执行 migrate -> validate -> pending==0 校验")
    void should_migrate_validate_and_verify_zero_pending() {
        Flyway flyway = mock(Flyway.class);
        MigrateResult result = new MigrateResult("11.0.0", "batch_platform", "batch", "POSTGRESQL");
        result.migrationsExecuted = 2;
        result.targetSchemaVersion = "12";
        MigrationInfoService infoService = mock(MigrationInfoService.class);
        when(flyway.migrate()).thenReturn(result);
        when(flyway.info()).thenReturn(infoService);
        when(infoService.pending()).thenReturn(new MigrationInfo[0]);

        BatchFlywayMigrateApplication.migrateAndVerify(flyway);

        InOrder order = inOrder(flyway, infoService);
        order.verify(flyway).migrate();
        order.verify(flyway).validate();
        order.verify(flyway).info();
        order.verify(infoService).pending();
    }

    @Test
    @DisplayName("migrate 后仍有 pending 迁移时应抛出 IllegalStateException")
    void should_fail_when_pending_migrations_remain_after_migrate() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService infoService = mock(MigrationInfoService.class);
        MigrationInfo pending = mock(MigrationInfo.class);
        when(pending.getVersion()).thenReturn(MigrationVersion.fromVersion("13"));
        when(flyway.info()).thenReturn(infoService);
        when(infoService.pending()).thenReturn(new MigrationInfo[] {pending});

        assertThatThrownBy(() -> BatchFlywayMigrateApplication.migrateAndVerify(flyway))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pending migration(s): V13");
    }

    @Test
    @DisplayName("migrate 或 validate 异常时应向上传播")
    void should_propagate_flyway_exception() {
        Flyway flyway = mock(Flyway.class);
        doThrow(new FlywayException("checksum mismatch")).when(flyway).validate();

        assertThatThrownBy(() -> BatchFlywayMigrateApplication.migrateAndVerify(flyway))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("checksum mismatch");
    }

    @Test
    @DisplayName("成功执行迁移后应返回退出码 0，且不启动任何调度器、Web、Kafka 或 Redis Bean")
    void should_exit_zero_on_success_without_starting_schedulers_or_runtime_beans() {
        StubFlywayContext.shouldFail = false;

        int exitCode = BatchFlywayMigrateApplication.execute(StubFlywayContext.class, "--spring.flyway.enabled=true");

        assertThat(exitCode).isZero();

        try (ConfigurableApplicationContext context = BatchFlywayMigrateApplication.createSpringApplication(
                        StubFlywayContext.class)
                .run("--spring.flyway.enabled=true")) {
            assertThat(context.getBeanProvider(Flyway.class).getIfAvailable()).isNotNull();
            assertThat(context.getBeanNamesForType(ScheduledAnnotationBeanPostProcessor.class))
                    .isEmpty();
            assertThat(context.getBeanNamesForType(BatchOrchestratorApplication.class))
                    .isEmpty();
            assertThat(context.getBeanNamesForAnnotation(
                            org.springframework.scheduling.annotation.EnableScheduling.class))
                    .isEmpty();
            assertThat(context.containsBean("kafkaTemplate")).isFalse();
            assertThat(context.containsBean("producerFactory")).isFalse();
        }
    }

    @Test
    @DisplayName("迁移失败时应返回非零退出码 1")
    void should_exit_non_zero_when_migration_fails() {
        StubFlywayContext.shouldFail = true;

        int exitCode = BatchFlywayMigrateApplication.execute(StubFlywayContext.class, "--spring.flyway.enabled=true");

        assertThat(exitCode).isEqualTo(1);
    }

    @Test
    @DisplayName("spring.flyway.enabled=false 时应 fail-closed 返回退出码 1")
    void should_exit_non_zero_when_flyway_is_disabled() {
        int exitCode = BatchFlywayMigrateApplication.execute("--spring.flyway.enabled=false");

        assertThat(exitCode).isEqualTo(1);
    }

    @Test
    @DisplayName("正常 Orchestrator 扫描在 prod + validate-only 下不被独立迁移或测试 Stub 污染，且有待迁移时拒绝执行 DDL")
    void should_not_pollute_normal_orchestrator_scan_and_preserve_validate_only_strategy() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BatchStartupSelfCheckAutoConfiguration.class))
                .withUserConfiguration(SimulatedNormalOrchestratorScanConfiguration.class)
                .withBean(InformationSchemaMapper.class, () -> mock(InformationSchemaMapper.class))
                .withPropertyValues("spring.profiles.active=prod", "batch.flyway.mode=validate-only")
                .run(context -> {
                    assertThat(context).doesNotHaveBean("standaloneFlywayMigrationStrategy");
                    assertThat(context).doesNotHaveBean("batchFlywayMigrateApplication");
                    assertThat(context).doesNotHaveBean("stubFlyway");
                    assertThat(context).doesNotHaveBean("stubFlywayInitializer");
                    assertThat(context).hasBean("batchFlywayMigrationStrategy");
                    assertThat(context.getBeansOfType(FlywayMigrationStrategy.class))
                            .containsOnlyKeys("batchFlywayMigrationStrategy");

                    FlywayMigrationStrategy strategy = context.getBean(FlywayMigrationStrategy.class);
                    Flyway flyway = mock(Flyway.class);
                    MigrationInfoService infoService = mock(MigrationInfoService.class);
                    MigrationInfo pending = mock(MigrationInfo.class);
                    when(pending.getVersion()).thenReturn(MigrationVersion.fromVersion("99"));
                    when(flyway.info()).thenReturn(infoService);
                    when(infoService.pending()).thenReturn(new MigrationInfo[] {pending});

                    assertThatThrownBy(() -> strategy.migrate(flyway))
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("validate-only")
                            .hasMessageContaining("V99");
                    verify(flyway).validate();
                    verify(flyway, never()).migrate();
                });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @ComponentScan(
            basePackageClasses = BatchFlywayMigrateApplication.class,
            excludeFilters = {
                @ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class),
                @ComponentScan.Filter(type = FilterType.CUSTOM, classes = AutoConfigurationExcludeFilter.class),
                @ComponentScan.Filter(
                        type = FilterType.REGEX,
                        pattern = "io\\.github\\.pinpols\\.batch\\.orchestrator\\.(?!BatchFlywayMigrateApplication).*")
            })
    static class SimulatedNormalOrchestratorScanConfiguration {}

    @TestConfiguration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = BatchFlywayMigrateApplication.STANDALONE_MIGRATE_PROPERTY, havingValue = "true")
    @Import(BatchFlywayMigrateApplication.StandaloneMigrationConfiguration.class)
    static class StubFlywayContext {

        private static volatile boolean shouldFail;

        @Bean
        Flyway stubFlyway() {
            Flyway flyway = mock(Flyway.class);
            MigrationInfoService infoService = mock(MigrationInfoService.class);
            when(flyway.info()).thenReturn(infoService);
            when(infoService.pending()).thenReturn(new MigrationInfo[0]);
            if (shouldFail) {
                when(flyway.migrate()).thenThrow(new FlywayException("simulated migration failure"));
            } else {
                MigrateResult result = new MigrateResult("11.0.0", "batch_platform", "batch", "POSTGRESQL");
                result.migrationsExecuted = 1;
                result.targetSchemaVersion = "12";
                when(flyway.migrate()).thenReturn(result);
            }
            return flyway;
        }

        @Bean
        FlywayMigrationInitializer stubFlywayInitializer(Flyway flyway, FlywayMigrationStrategy strategy) {
            return new FlywayMigrationInitializer(flyway, strategy);
        }
    }
}
