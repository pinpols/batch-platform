package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.utility.MountableFile;

import io.github.pinpols.batch.orchestrator.admin.config.AdminTestDataCleanupConfiguration;
import io.github.pinpols.batch.orchestrator.application.service.governance.AdminTestDataCleanupService;
import io.github.pinpols.batch.orchestrator.controller.AdminTestDataCleanupController;
import io.github.pinpols.batch.orchestrator.infrastructure.admin.AdminTestDataCleanupRepository;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * BE-ARCH-0101：主平台连接使用受限 orchestrator 角色（NOBYPASSRLS、无清理 DELETE），清理能力通过独立
 * cleanup 数据源（NOSUPERUSER + BYPASSRLS 专用清理角色）装配，HTTP 级联清理在真实 PostgreSQL 19 上端到端 200。
 */
@SpringBootTest(
        classes = AdminTestDataCleanupDedicatedDataSourceIntegrationTest.TestApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "batch.security.internal-secret=test-internal-secret-0123456789abcdef",
            "batch.security.bypass-mode=false",
            "batch.console.jwt-secret=test-console-jwt-secret-0123456789abcdef"
        })
@ActiveProfiles("staging")
@DisplayName("测试数据清理独立数据源与受限主角色端到端（PostgreSQL 19 真库）")
class AdminTestDataCleanupDedicatedDataSourceIntegrationTest extends AbstractIntegrationTest {

    private static final String PREFIX = "itboot";
    private static final String ORCHESTRATOR_ROLE =
            "orch_role_" + UUID.randomUUID().toString().replace("-", "");
    private static final String ORCHESTRATOR_PASSWORD = "orch_pass_1234567890";
    private static final String CLEANUP_ROLE =
            "cleanup_role_" + UUID.randomUUID().toString().replace("-", "");
    private static final String CLEANUP_PASSWORD = "cleanup_pass_1234567890";
    private static JdbcTemplate ownerJdbc;

    static {
        DataSource ownerDataSource = new DriverManagerDataSource(
                PLATFORM_POSTGRES.getJdbcUrl(), PLATFORM_POSTGRES.getUsername(), PLATFORM_POSTGRES.getPassword());
        Flyway.configure()
                .dataSource(ownerDataSource)
                .locations("classpath:db/migration")
                .defaultSchema("batch")
                .schemas("batch", "quartz")
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load()
                .migrate();
        ownerJdbc = new JdbcTemplate(ownerDataSource);
        ownerJdbc.execute("CREATE ROLE \"" + ORCHESTRATOR_ROLE + "\" LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD '"
                + ORCHESTRATOR_PASSWORD + "'");
        ownerJdbc.execute(
                "CREATE ROLE \"" + CLEANUP_ROLE + "\" LOGIN NOSUPERUSER BYPASSRLS PASSWORD '" + CLEANUP_PASSWORD + "'");
        try {
            Path repository = Path.of(System.getProperty("user.dir")).getParent();
            PLATFORM_POSTGRES.copyFileToContainer(
                    MountableFile.forHostPath(repository
                            .resolve("scripts/db/platform-control-plane-roles.sql")
                            .toString()),
                    "/tmp/platform-control-plane-roles.sql");
            PLATFORM_POSTGRES.copyFileToContainer(
                    MountableFile.forHostPath(repository
                            .resolve("scripts/db/test-data-cleanup-role.sql")
                            .toString()),
                    "/tmp/test-data-cleanup-role.sql");
            ExecResult orchestratorGrant = PLATFORM_POSTGRES.execInContainer(
                    "psql",
                    "-X",
                    "-v",
                    "ON_ERROR_STOP=1",
                    "-v",
                    "action=grant",
                    "-v",
                    "orchestrator_role=" + ORCHESTRATOR_ROLE,
                    "-U",
                    PLATFORM_POSTGRES.getUsername(),
                    "-d",
                    PLATFORM_POSTGRES.getDatabaseName(),
                    "-f",
                    "/tmp/platform-control-plane-roles.sql");
            if (orchestratorGrant.getExitCode() != 0) {
                throw new IllegalStateException(orchestratorGrant.getStderr());
            }
            ExecResult cleanupGrant = PLATFORM_POSTGRES.execInContainer(
                    "psql",
                    "-X",
                    "-v",
                    "ON_ERROR_STOP=1",
                    "-v",
                    "action=grant",
                    "-v",
                    "cleanup_role=" + CLEANUP_ROLE,
                    "-U",
                    PLATFORM_POSTGRES.getUsername(),
                    "-d",
                    PLATFORM_POSTGRES.getDatabaseName(),
                    "-f",
                    "/tmp/test-data-cleanup-role.sql");
            if (cleanupGrant.getExitCode() != 0) {
                throw new IllegalStateException(cleanupGrant.getStderr());
            }
        } catch (Exception failure) {
            throw new IllegalStateException("failed to provision restricted roles", failure);
        }
    }

    @LocalServerPort
    private int port;

    private final JdbcTemplate primaryJdbcTemplate;
    private final PlatformTransactionManager platformTransactionManager;
    private final SqlSessionTemplate sqlSessionTemplate;
    private final DataSource primaryDataSource;

    @Autowired
    AdminTestDataCleanupDedicatedDataSourceIntegrationTest(
            JdbcTemplate primaryJdbcTemplate,
            PlatformTransactionManager platformTransactionManager,
            SqlSessionTemplate sqlSessionTemplate,
            @Qualifier("dataSource") DataSource primaryDataSource) {
        this.primaryJdbcTemplate = primaryJdbcTemplate;
        this.platformTransactionManager = platformTransactionManager;
        this.sqlSessionTemplate = sqlSessionTemplate;
        this.primaryDataSource = primaryDataSource;
    }

    @BeforeAll
    static void ensureCleanFixture() {
        deleteFixture();
    }

    @AfterEach
    void cleanupAfterTest() {
        deleteFixture();
    }

    @Test
    @DisplayName("主平台受限角色无 DELETE，但独立 cleanup 数据源可通过 HTTP 完成 prefix 清理")
    void shouldCleanupThroughDedicatedDataSourceWhenPrimaryRoleIsRestricted() {
        assertThat(platformTransactionManager).isInstanceOf(DataSourceTransactionManager.class);
        assertThat(((DataSourceTransactionManager) platformTransactionManager).getDataSource())
                .isSameAs(primaryDataSource);
        assertThat(sqlSessionTemplate
                        .getSqlSessionFactory()
                        .getConfiguration()
                        .getEnvironment()
                        .getDataSource())
                .isSameAs(primaryDataSource);
        String transactionUser = new TransactionTemplate(platformTransactionManager)
                .execute(status -> primaryJdbcTemplate.queryForObject("select current_user", String.class));
        assertThat(transactionUser).isEqualTo(ORCHESTRATOR_ROLE);

        assertThatThrownBy(() -> primaryJdbcTemplate.update("DELETE FROM batch.job_definition WHERE false"))
                .isInstanceOf(DataAccessException.class)
                .hasRootCauseInstanceOf(SQLException.class)
                .satisfies(failure -> assertThat(((SQLException) failure.getCause()).getSQLState())
                        .isEqualTo("42501"));

        insertJobDefinition();
        Map<String, Integer> response = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .build()
                .delete()
                .uri("/internal/admin/test-data?prefix=" + PREFIX)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Integer>>() {});
        assertThat(response).isNotNull();
        assertThat(response.get("job_definition")).isPositive();
        assertThat(ownerJdbc.queryForObject(
                        "SELECT count(*) FROM batch.job_definition WHERE job_code = ?",
                        Integer.class,
                        PREFIX + "-job1"))
                .isZero();
    }

    private static void insertJobDefinition() {
        final String insertJobSql = """
        INSERT INTO batch.job_definition (tenant_id, job_code, job_name, job_type, biz_type, schedule_type,
          timezone, trigger_mode, queue_code, worker_group, window_code, priority, enabled, created_at, updated_at)
        VALUES ('t1', ?, 'dedicated cleanup prefix', 'GENERAL', 'TEST', 'MANUAL', 'Asia/Shanghai',
          'SCHEDULED', 'q', 'IMPORT', 'always_open', 5, true, now(), now())
        """;
        ownerJdbc.update(insertJobSql, PREFIX + "-job1");
    }

    private static void deleteFixture() {
        ownerJdbc.update("DELETE FROM batch.job_definition WHERE job_code = ?", PREFIX + "-job1");
    }

    @DynamicPropertySource
    protected static void registerDynamicProperties(DynamicPropertyRegistry registry) {
        // 覆盖 AbstractIntegrationTest 的主数据源注册：使用受限 orchestrator 角色，并禁用 Flyway（测试已手工迁移）。

        registry.add("batch.admin.test-data-cleanup.enabled", () -> "true");
        registry.add("batch.admin.test-data-cleanup.datasource.url", PLATFORM_POSTGRES::getJdbcUrl);
        registry.add("batch.admin.test-data-cleanup.datasource.username", () -> CLEANUP_ROLE);
        registry.add("batch.admin.test-data-cleanup.datasource.password", () -> CLEANUP_PASSWORD);
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(
            exclude = {FlywayAutoConfiguration.class},
            excludeName = {
                "io.github.pinpols.batch.common.config.BatchObjectCryptoAutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchStartupSelfCheckAutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchKafkaAdminAutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchKafkaNamespaceAutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchSchedulingAutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchShedLockAutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchRedisEvictionAutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchObservabilityAutoConfiguration",
                "io.github.pinpols.batch.common.config.S3AutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchObjectStoreAutoConfiguration",
                "io.github.pinpols.batch.common.config.BatchDistributedLockAutoConfiguration",
                "io.github.pinpols.batch.common.config.ProductionRuntimeConfigurationGuard",
                "io.github.pinpols.batch.common.config.ReadReplicaCredentialGuard",
                "io.github.pinpols.batch.common.config.KafkaConsumerTriangleValidator",
                "io.github.pinpols.batch.common.health.BatchHealthAutoConfiguration",
                "io.github.pinpols.batch.common.diagnostics.BatchDiagnosticsAutoConfiguration",
                "io.github.pinpols.batch.common.lock.BatchDistributedLockAutoConfiguration"
            })
    @EnableTransactionManagement
    @Import({
        AdminTestDataCleanupConfiguration.class,
        AdminTestDataCleanupController.class,
        AdminTestDataCleanupService.class,
        AdminTestDataCleanupRepository.class
    })
    static class TestApp {

        @Bean(name = "dataSource")
        DataSource primaryDataSource() {
            return new DriverManagerDataSource(
                    PLATFORM_POSTGRES.getJdbcUrl(), ORCHESTRATOR_ROLE, ORCHESTRATOR_PASSWORD);
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }
}
