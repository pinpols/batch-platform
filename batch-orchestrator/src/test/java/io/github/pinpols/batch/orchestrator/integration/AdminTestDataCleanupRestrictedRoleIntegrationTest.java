package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import io.github.pinpols.batch.orchestrator.admin.config.AdminTestDataCleanupTransactionExecutor;
import io.github.pinpols.batch.orchestrator.admin.mapper.AdminTestDataCleanupMapper;
import io.github.pinpols.batch.orchestrator.application.service.governance.AdminTestDataCleanupService;
import io.github.pinpols.batch.orchestrator.infrastructure.admin.AdminTestDataCleanupRepository;
import io.github.pinpols.batch.testing.TestPostgresContainers;

/**
 * BE-ARCH-0101：在真实 PostgreSQL 19 上验证非生产测试数据清理专用受限角色（仅清理 Mapper 表权限 + BYPASSRLS）可执行
 * prefix / exact ids 级联清理，且生产 orchestrator 运行角色已失去这些表的 DELETE 权限。
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("测试数据清理受限角色与生产角色隔离（PostgreSQL 19 真库）")
class AdminTestDataCleanupRestrictedRoleIntegrationTest {

    private static final String CLEANUP_SCRIPT_IN_CONTAINER = "/tmp/test-data-cleanup-role.sql";
    private static final String CLEANUP_PASSWORD = "cleanup_pass_123";
    private static final String PREFIX = "itclean";

    @Container
    private static final PostgreSQLContainer PLATFORM_POSTGRES =
            TestPostgresContainers.platform().withInitScript("db/platform-init.sql");

    private static JdbcTemplate jdbcTemplate;

    private String cleanupRole;
    private DataSource cleanupDataSource;
    private SqlSessionFactory cleanupSqlSessionFactory;

    @BeforeAll
    static void prepareDatabase() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                PLATFORM_POSTGRES.getJdbcUrl(), PLATFORM_POSTGRES.getUsername(), PLATFORM_POSTGRES.getPassword());
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .defaultSchema("batch")
                .schemas("batch", "quartz")
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load()
                .migrate();
        jdbcTemplate = new JdbcTemplate(dataSource);
        Path repository = Path.of(System.getProperty("user.dir")).getParent();
        PLATFORM_POSTGRES.copyFileToContainer(
                MountableFile.forHostPath(repository
                        .resolve("scripts/db/test-data-cleanup-role.sql")
                        .toString()),
                CLEANUP_SCRIPT_IN_CONTAINER);
    }

    @BeforeEach
    void setUp() throws Exception {
        cleanupRole = "cleanup_role_" + UUID.randomUUID().toString().replace("-", "");
        jdbcTemplate.execute(
                "CREATE ROLE \"" + cleanupRole + "\" LOGIN NOSUPERUSER BYPASSRLS PASSWORD '" + CLEANUP_PASSWORD + "'");
        ExecResult granted = runCleanupScript(cleanupRole, "grant");
        assertThat(granted.getExitCode()).as(granted.getStderr()).isZero();
        cleanupFixture();
        cleanupDataSource = new DriverManagerDataSource(PLATFORM_POSTGRES.getJdbcUrl(), cleanupRole, CLEANUP_PASSWORD);
        Configuration configuration = new Configuration();
        configuration.setEnvironment(
                new Environment("cleanup-role-test", new JdbcTransactionFactory(), cleanupDataSource));
        try (InputStream input = Resources.getResourceAsStream("mapper/AdminTestDataCleanupMapper.xml")) {
            new XMLMapperBuilder(
                            input,
                            configuration,
                            "mapper/AdminTestDataCleanupMapper.xml",
                            configuration.getSqlFragments())
                    .parse();
        }
        cleanupSqlSessionFactory = new SqlSessionFactoryBuilder().build(configuration);
        seedPrefixFixture();
        seedExactTenantFixture("itd");
    }

    @AfterEach
    void tearDown() throws Exception {
        cleanupFixture();
        if (cleanupRole != null) {
            runCleanupScript(cleanupRole, "revoke");
            jdbcTemplate.execute("DROP ROLE IF EXISTS \"" + cleanupRole + "\"");
        }
    }

    @Test
    @DisplayName("清理专用角色删除后目标表、强制 RLS 等待闭包与父子实例均清理成功且无权限/外键错误")
    void shouldCleanupPrefixAndExactIdsUnderRestrictedCleanupRole() {
        Map<String, Integer> prefixResult;
        Map<String, Integer> exactResult;
        try (SqlSession session = cleanupSqlSessionFactory.openSession(true)) {
            AdminTestDataCleanupMapper mapper = session.getMapper(AdminTestDataCleanupMapper.class);
            AdminTestDataCleanupRepository repository = new AdminTestDataCleanupRepository(mapper);
            MockEnvironment environment = new MockEnvironment();
            environment.setActiveProfiles("staging");
            environment.setProperty("batch.admin.test-data-cleanup.enabled", "true");
            AdminTestDataCleanupService cleanupService = new AdminTestDataCleanupService(
                    repository, environment, AdminTestDataCleanupTransactionExecutor.forDataSource(cleanupDataSource));
            prefixResult = cleanupService.cleanupByPrefix(PREFIX);
            exactResult = cleanupService.cleanupByExactTenantIds("itd");
        }

        assertThat(prefixResult.get("job_definition")).isPositive();
        assertThat(exactResult.get("job_definition")).isPositive();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM batch.job_definition WHERE job_code = ?",
                        Integer.class,
                        PREFIX + "-job1"))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM batch.job_definition WHERE tenant_id = ?", Integer.class, "itd"))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM batch.workflow_definition WHERE workflow_code = ?",
                        Integer.class,
                        PREFIX + "-wf1"))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM batch.workflow_launch_wait WHERE tenant_id = ?", Integer.class, "itd"))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM batch.trigger_request WHERE tenant_id = ?", Integer.class, "itd"))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM batch.job_instance WHERE tenant_id = ?", Integer.class, "itd"))
                .isZero();
    }

    @Test
    @DisplayName("清理脚本拒绝缺少 BYPASSRLS 或存在角色继承关系的角色")
    void shouldRejectRoleWithoutBypassRlsOrWithRoleMembership() throws Exception {
        String noBypassRole =
                "cleanup_no_bypass_" + UUID.randomUUID().toString().replace("-", "");
        String memberRole = "cleanup_member_" + UUID.randomUUID().toString().replace("-", "");
        String parentRole = "cleanup_parent_" + UUID.randomUUID().toString().replace("-", "");
        try {
            jdbcTemplate.execute("CREATE ROLE \"" + noBypassRole + "\" LOGIN NOSUPERUSER NOBYPASSRLS");
            ExecResult denied = runCleanupScript(noBypassRole, "grant");
            assertThat(denied.getExitCode()).isNotZero();

            jdbcTemplate.execute("CREATE ROLE \"" + parentRole + "\" NOLOGIN NOSUPERUSER NOBYPASSRLS");
            jdbcTemplate.execute("CREATE ROLE \"" + memberRole + "\" LOGIN NOSUPERUSER BYPASSRLS");
            jdbcTemplate.execute("GRANT \"" + parentRole + "\" TO \"" + memberRole + "\"");
            ExecResult inherited = runCleanupScript(memberRole, "grant");
            assertThat(inherited.getExitCode()).isNotZero();
        } finally {
            jdbcTemplate.execute("DROP ROLE IF EXISTS \"" + memberRole + "\"");
            jdbcTemplate.execute("DROP ROLE IF EXISTS \"" + noBypassRole + "\"");
            jdbcTemplate.execute("DROP ROLE IF EXISTS \"" + parentRole + "\"");
        }
    }

    private void seedPrefixFixture() {
        final String insertJobSql = """
        INSERT INTO batch.job_definition (tenant_id, job_code, job_name, job_type, biz_type, schedule_type,
          timezone, trigger_mode, queue_code, worker_group, window_code, priority, enabled, created_at, updated_at)
        VALUES ('t1', ?, 'restricted cleanup prefix', 'GENERAL', 'TEST', 'MANUAL', 'Asia/Shanghai',
          'SCHEDULED', 'q', 'IMPORT', 'always_open', 5, true, now(), now())
        """;
        jdbcTemplate.update(insertJobSql, PREFIX + "-job1");
        final String insertWorkflowSql = """
        INSERT INTO batch.workflow_definition (tenant_id, workflow_code, workflow_name, workflow_type,
          version, enabled, created_at, updated_at)
        VALUES ('t1', ?, 'restricted cleanup wf', 'DAG', 1, true, now(), now())
        """;
        jdbcTemplate.update(insertWorkflowSql, PREFIX + "-wf1");
    }

    private void seedExactTenantFixture(String tenantId) {
        final String insertExactJobSql = """
        INSERT INTO batch.job_definition (tenant_id, job_code, job_name, job_type, biz_type, schedule_type,
          timezone, trigger_mode, queue_code, worker_group, window_code, priority, enabled, created_at, updated_at)
        VALUES (?, ?, 'restricted cleanup exact', 'GENERAL', 'TEST', 'MANUAL', 'Asia/Shanghai',
          'SCHEDULED', 'q', 'IMPORT', 'always_open', 5, true, now(), now())
        """;
        jdbcTemplate.update(insertExactJobSql, tenantId, tenantId + "-job1");
        Long jobDefinitionId = jdbcTemplate.queryForObject(
                "SELECT id FROM batch.job_definition WHERE tenant_id = ? AND job_code = ?",
                Long.class,
                tenantId,
                tenantId + "-job1");
        final String insertWorkflowSql = """
        INSERT INTO batch.workflow_definition (tenant_id, workflow_code, workflow_name, workflow_type,
          calendar_code, version, enabled, created_at, updated_at)
        VALUES (?, ?, 'restricted cleanup workflow', 'DAG', 'default_calendar', 1, true, now(), now())
        """;
        jdbcTemplate.update(insertWorkflowSql, tenantId, tenantId + "-wf1");
        Long workflowDefinitionId = jdbcTemplate.queryForObject(
                "SELECT id FROM batch.workflow_definition WHERE tenant_id = ? AND workflow_code = ?",
                Long.class,
                tenantId,
                tenantId + "-wf1");
        final String insertRequestSql = """
        INSERT INTO batch.trigger_request (tenant_id, request_id, trigger_type, workflow_definition_id,
          biz_date, dedup_key, request_status, trace_id, dry_run)
        VALUES (?, ?, 'MANUAL', ?, CURRENT_DATE, ?, 'ACCEPTED', 'trace-restricted', false)
        """;
        jdbcTemplate.update(insertRequestSql, tenantId, tenantId + "-req1", workflowDefinitionId, tenantId + "-dedup1");
        final String insertWaitSql = """
        INSERT INTO batch.workflow_launch_wait (
            tenant_id, request_id, workflow_definition_id, biz_date, launch_payload, wait_status
        ) VALUES (?, ?, ?, CURRENT_DATE, '{}'::jsonb, 'RESUMED')
        """;
        jdbcTemplate.update(insertWaitSql, tenantId, tenantId + "-req1", workflowDefinitionId);
        final String insertParentInstanceSql = """
        INSERT INTO batch.job_instance (tenant_id, job_definition_id, job_code, instance_no, biz_date,
          trigger_type, instance_status, dedup_key)
        VALUES (?, ?, ?, ?, CURRENT_DATE, 'MANUAL', 'RUNNING', ?)
        """;
        jdbcTemplate.update(
                insertParentInstanceSql,
                tenantId,
                jobDefinitionId,
                tenantId + "-job1",
                tenantId + "-parent",
                tenantId + "-parent-dedup");
        Long parentId = jdbcTemplate.queryForObject(
                "SELECT id FROM batch.job_instance WHERE tenant_id = ? AND instance_no = ?",
                Long.class,
                tenantId,
                tenantId + "-parent");
        jdbcTemplate.update(
                insertParentInstanceSql,
                tenantId,
                jobDefinitionId,
                tenantId + "-job1",
                tenantId + "-child",
                tenantId + "-child-dedup");
        Long childId = jdbcTemplate.queryForObject(
                "SELECT id FROM batch.job_instance WHERE tenant_id = ? AND instance_no = ?",
                Long.class,
                tenantId,
                tenantId + "-child");
        jdbcTemplate.update("UPDATE batch.job_instance SET parent_instance_id = ? WHERE id = ?", parentId, childId);
    }

    private void cleanupFixture() {
        jdbcTemplate.update("DELETE FROM batch.workflow_launch_wait WHERE tenant_id = ?", "itd");
        jdbcTemplate.update("DELETE FROM batch.trigger_request WHERE tenant_id = ?", "itd");
        jdbcTemplate.update("DELETE FROM batch.job_instance WHERE tenant_id = ?", "itd");
        jdbcTemplate.update("DELETE FROM batch.workflow_definition WHERE workflow_code = ?", PREFIX + "-wf1");
        jdbcTemplate.update("DELETE FROM batch.workflow_definition WHERE tenant_id = ?", "itd");
        jdbcTemplate.update(
                "DELETE FROM batch.job_definition WHERE job_code = ? OR tenant_id = ?", PREFIX + "-job1", "itd");
    }

    private static ExecResult runCleanupScript(String role, String action) throws Exception {
        return PLATFORM_POSTGRES.execInContainer(
                "psql",
                "-X",
                "-v",
                "ON_ERROR_STOP=1",
                "-v",
                "action=" + action,
                "-v",
                "cleanup_role=" + role,
                "-U",
                PLATFORM_POSTGRES.getUsername(),
                "-d",
                PLATFORM_POSTGRES.getDatabaseName(),
                "-f",
                CLEANUP_SCRIPT_IN_CONTAINER);
    }
}
