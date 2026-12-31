package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("平台库 Flyway 启动期执行模式策略（BE-REL-1231）")
class BatchFlywayMigrationStrategyTest {

    @Test
    @DisplayName("migrate 模式应执行 flyway.migrate()")
    void should_run_migrate_when_mode_is_migrate() {
        Flyway flyway = mock(Flyway.class);
        BatchFlywayProperties props = new BatchFlywayProperties();
        props.setMode("migrate");

        BatchStartupSelfCheckAutoConfiguration.FlywayStartupCheckConfiguration.executeFlywayStrategy(flyway, props);

        verify(flyway).migrate();
        verify(flyway, never()).validate();
    }

    @Test
    @DisplayName("validate-only 模式无待执行迁移时应仅校验并通过")
    void should_validate_and_pass_when_validate_only_has_no_pending() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService infoService = mock(MigrationInfoService.class);
        when(flyway.info()).thenReturn(infoService);
        when(infoService.pending()).thenReturn(new MigrationInfo[0]);

        BatchFlywayProperties props = new BatchFlywayProperties();
        props.setMode("validate-only");

        BatchStartupSelfCheckAutoConfiguration.FlywayStartupCheckConfiguration.executeFlywayStrategy(flyway, props);

        verify(flyway, never()).migrate();
        verify(flyway).validate();
        verify(infoService).pending();
    }

    @Test
    @DisplayName("validate-only 模式检测到待执行迁移时应同步 fail-fast 抛错")
    void should_fail_fast_when_validate_only_detects_pending_migrations() {
        Flyway flyway = mock(Flyway.class);
        MigrationInfoService infoService = mock(MigrationInfoService.class);
        MigrationInfo pending = mock(MigrationInfo.class);
        when(pending.getVersion()).thenReturn(MigrationVersion.fromVersion("407"));
        when(flyway.info()).thenReturn(infoService);
        when(infoService.pending()).thenReturn(new MigrationInfo[] {pending});

        BatchFlywayProperties props = new BatchFlywayProperties();
        props.setMode("validate-only");

        assertThatThrownBy(() ->
                        BatchStartupSelfCheckAutoConfiguration.FlywayStartupCheckConfiguration.executeFlywayStrategy(
                                flyway, props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pending Flyway migration(s): V407");
        verify(flyway, never()).migrate();
        verify(flyway).validate();
    }

    @Test
    @DisplayName("未知执行模式应 fail-closed 拒绝启动")
    void should_fail_closed_when_mode_is_unsupported() {
        Flyway flyway = mock(Flyway.class);
        BatchFlywayProperties props = new BatchFlywayProperties();
        props.setMode("invalid-mode");

        assertThatThrownBy(() ->
                        BatchStartupSelfCheckAutoConfiguration.FlywayStartupCheckConfiguration.executeFlywayStrategy(
                                flyway, props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("unsupported batch.flyway.mode");
        verify(flyway, never()).migrate();
    }
}
