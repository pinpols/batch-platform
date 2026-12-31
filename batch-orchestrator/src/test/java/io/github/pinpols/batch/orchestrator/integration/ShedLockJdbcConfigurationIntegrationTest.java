package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.common.config.MeteredLockProvider;
import io.github.pinpols.batch.common.config.ShedLockProviderFactory;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.orchestrator.BatchOrchestratorApplication;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;
import io.github.pinpols.batch.testing.TestPostgresContainers;

import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;

@SpringBootTest(
        classes = BatchOrchestratorApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "batch.shedlock.provider=jdbc")
@DisplayName("ShedLock JDBC 切换: 完整 Orchestrator 上下文装配与互斥语义")
class ShedLockJdbcConfigurationIntegrationTest extends AbstractIntegrationTest {

    private final LockProvider lockProvider;

    @Autowired
    ShedLockJdbcConfigurationIntegrationTest(LockProvider lockProvider) {
        this.lockProvider = lockProvider;
    }

    @Test
    @DisplayName("provider=jdbc 时装配 JDBC 提供者且同名锁保持互斥")
    void shouldSwitchToJdbcProviderAndKeepMutualExclusion() {
        assertThat(lockProvider)
                .isInstanceOfSatisfying(
                        MeteredLockProvider.class,
                        provider -> assertThat(provider.providerType()).isEqualTo("jdbc"));

        String lockName = "it-jdbc-provider-switch-" + System.nanoTime();
        LockConfiguration lockConfiguration =
                new LockConfiguration(BatchDateTimeSupport.utcNow(), lockName, Duration.ofSeconds(5), Duration.ZERO);
        Optional<SimpleLock> first = lockProvider.lock(lockConfiguration);
        Optional<SimpleLock> second = lockProvider.lock(lockConfiguration);

        assertThat(first).isPresent();
        assertThat(second).isEmpty();
        first.ifPresent(SimpleLock::unlock);
        Optional<SimpleLock> reacquired = lockProvider.lock(lockConfiguration);
        assertThat(reacquired).isPresent();
        reacquired.orElseThrow().unlock();
    }

    @Test
    @DisplayName("Docker 预初始化与自动建表叠加 Flyway 基线后 shedlock 目录结构与纯 Flyway 完全一致，且 idempotency_record 使用 TIMESTAMPTZ")
    void shouldMatchFreshFlywayCatalogWhenDockerInitOrAutoCreateRunsFirst() throws Exception {
        Path repoRoot = repositoryRoot();
        String dockerSchemasSql = Files.readString(
                repoRoot.resolve("deploy/docker/postgres/init/001-create-schemas.sql"), StandardCharsets.UTF_8);
        String dockerShedLockSql = Files.readString(
                repoRoot.resolve("deploy/docker/postgres/init/002-batch-shedlock.sql"), StandardCharsets.UTF_8);

        try (PostgreSQLContainer postgres = TestPostgresContainers.platform()) {
            postgres.start();
            String jdbcUrl = postgres.getJdbcUrl();
            String username = postgres.getUsername();
            String password = postgres.getPassword();

            List<String> freshFlywaySnapshot;
            try (SingleConnectionDataSource dataSource =
                    new SingleConnectionDataSource(jdbcUrl, username, password, true)) {
                JdbcTemplate jdbc = new JdbcTemplate(dataSource);
                migrateBaseline(jdbcUrl, username, password);
                freshFlywaySnapshot = shedLockCatalogSnapshot(jdbc);

                String idempotencyCreatedAtTypeSql = """
                        select data_type
                          from information_schema.columns
                         where table_schema = 'batch'
                           and table_name = 'idempotency_record'
                           and column_name = 'created_at'
                        """;
                assertThat(jdbc.queryForObject(idempotencyCreatedAtTypeSql, String.class))
                        .isEqualTo("timestamp with time zone");

                resetPlatformSchemas(dataSource);
                executeSql(dataSource, dockerSchemasSql);
                executeSql(dataSource, dockerShedLockSql);
                migrateBaseline(jdbcUrl, username, password);
                List<String> dockerInitSnapshot = shedLockCatalogSnapshot(jdbc);
                assertThat(dockerInitSnapshot).containsExactlyElementsOf(freshFlywaySnapshot);

                resetPlatformSchemas(dataSource);
                ShedLockProviderFactory.jdbcTemplateLockProvider(dataSource, true);
                migrateBaseline(jdbcUrl, username, password);
                List<String> autoCreateSnapshot = shedLockCatalogSnapshot(jdbc);
                assertThat(autoCreateSnapshot).containsExactlyElementsOf(freshFlywaySnapshot);
            }

            assertThat(freshFlywaySnapshot)
                    .contains(
                            "col:lock_until|timestamp without time zone||NO|",
                            "col:locked_at|timestamp without time zone||NO|",
                            "con:pk_shedlock|p|PRIMARY KEY (name)");
        }
    }

    private static void migrateBaseline(String jdbcUrl, String username, String password) {
        Flyway.configure()
                .dataSource(jdbcUrl, username, password)
                .initSql("SET TIME ZONE 'Asia/Shanghai'")
                .schemas("batch", "quartz")
                .defaultSchema("batch")
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load()
                .migrate();
    }

    private static void resetPlatformSchemas(SingleConnectionDataSource dataSource) throws Exception {
        String dropSchemasSql = "DROP SCHEMA IF EXISTS archive, batch, quartz CASCADE";
        executeSql(dataSource, dropSchemasSql);
    }

    private static void executeSql(SingleConnectionDataSource dataSource, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static List<String> shedLockCatalogSnapshot(JdbcTemplate jdbc) {
        String catalogSnapshotSql = """
                select item from (
                    select 1 as ord,
                           ordinal_position::text as sort_key,
                           'col:' || column_name::text || '|' || data_type::text || '|'
                               || coalesce(character_maximum_length::text, '') || '|'
                               || is_nullable::text || '|' || coalesce(column_default::text, '') as item
                      from information_schema.columns
                     where table_schema = 'batch'
                       and table_name = 'shedlock'
                    union all
                    select 2 as ord,
                           conname::text as sort_key,
                           'con:' || conname::text || '|' || contype::text || '|' || pg_get_constraintdef(oid) as item
                      from pg_constraint
                     where conrelid = 'batch.shedlock'::regclass
                    union all
                    select 3 as ord,
                           indexname::text as sort_key,
                           'idx:' || indexname::text || '|' || indexdef as item
                      from pg_indexes
                     where schemaname = 'batch'
                       and tablename = 'shedlock'
                    union all
                    select 4 as ord,
                           'comment' as sort_key,
                           'cmt:' || coalesce(obj_description('batch.shedlock'::regclass), '') as item
                ) snapshot
                order by ord, sort_key
                """;
        return jdbc.queryForList(catalogSnapshotSql, String.class);
    }

    private static Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.isDirectory(current.resolve("db/migration"))) {
            current = current.getParent();
        }
        if (current == null) {
            throw new IllegalStateException("Cannot locate repository root containing db/migration");
        }
        return current;
    }
}
