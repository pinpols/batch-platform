package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.testing.TestPostgresContainers;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("方案 B 单作业升格审计表与安全回滚脚本集成测试")
class WorkflowSingleJobPromotionMigrationIntegrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.platform();

    @Test
    @DisplayName("平台基线就绪后，升格回滚脚本严格守卫活跃运行与多节点改造，并在安全前提下完整回滚")
    void shouldGuardAndExecutePromotionRollbackSafelyOnPlatformBaseline() throws Exception {
        String jdbcUrl = POSTGRES.getJdbcUrl();
        String username = POSTGRES.getUsername();
        String password = POSTGRES.getPassword();

        Flyway.configure()
                .dataSource(jdbcUrl, username, password)
                .initSql("SET TIME ZONE 'Asia/Shanghai'")
                .schemas("batch", "quartz")
                .defaultSchema("batch")
                .locations("classpath:db/migration")
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                .load()
                .migrate();

        try (SingleConnectionDataSource dataSource =
                new SingleConnectionDataSource(jdbcUrl, username, password, true)) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            Long shell9001Id = seedPostPromotionFixtures(jdbc);

            String selectWorkflowSql = """
                    SELECT id, workflow_code, single_job_definition_id, schedule_type, schedule_expr,
                           trigger_mode, schedule_enabled, enabled, calendar_code
                      FROM batch.workflow_definition
                     WHERE tenant_id = ? AND id = ?
                    """;
            String countAuditSql = "SELECT COUNT(*) FROM batch.workflow_single_job_promotion_log WHERE tenant_id = ?";
            assertThat(jdbc.queryForObject(countAuditSql, Integer.class, "promo-t1"))
                    .isEqualTo(2);

            // 1. 回滚守卫验证：当补建托管壳存在 RUNNING 运行时，回滚必须报错中止
            String insertActiveShellRunSql = """
                    INSERT INTO batch.workflow_run (
                        id, tenant_id, workflow_definition_id, single_job_definition_id,
                        biz_date, run_status, trace_id
                    ) VALUES (?, ?, ?, ?, DATE '2026-12-28', 'RUNNING', ?)
                    """;
            jdbc.update(insertActiveShellRunSql, 9502L, "promo-t1", shell9001Id, 9001L, "trace-active-shell");

            String rollbackSql = Files.readString(
                    repositoryRoot().resolve("scripts/db/rollback-workflow-single-job-promotion.sql"),
                    StandardCharsets.UTF_8);
            assertThatThrownBy(() -> executeSql(dataSource, rollbackSql))
                    .hasMessageContaining("Cannot rollback V405 promotion");

            // 2. 回滚守卫验证：PAUSED 状态的替换壳运行同样必须阻断回滚
            String updateRunStatusSql = "UPDATE batch.workflow_run SET run_status = ? WHERE tenant_id = ? AND id = ?";
            jdbc.update(updateRunStatusSql, "PAUSED", "promo-t1", 9502L);
            assertThatThrownBy(() -> executeSql(dataSource, rollbackSql))
                    .hasMessageContaining("active or paused workflow_run");

            // 3. 回滚守卫验证：已升格工作流若已被改造为多节点编排，必须阻断回滚
            jdbc.update(updateRunStatusSql, "SUCCESS", "promo-t1", 9502L);
            String insertExtraNodeSql = """
                    INSERT INTO batch.workflow_node (
                        tenant_id, workflow_definition_id, node_code, node_name, node_type,
                        related_job_code, node_order, retry_policy, retry_max_count, timeout_seconds, enabled
                    ) VALUES ('promo-t1', 9101, 'EXTRA_JOB', 'Extra Step', 'JOB', 'poll_sync_job', 2, 'NONE', 0, 0, TRUE)
                    """;
            jdbc.update(insertExtraNodeSql);
            assertThatThrownBy(() -> executeSql(dataSource, rollbackSql))
                    .hasMessageContaining("modified into multi-node or rebound orchestrations");
            String deleteExtraNodeSql = """
                    DELETE FROM batch.workflow_node
                     WHERE tenant_id = 'promo-t1' AND workflow_definition_id = 9101 AND node_code = 'EXTRA_JOB'
                    """;
            jdbc.update(deleteExtraNodeSql);

            // 4. 活跃运行完成后执行回滚：
            //    - 9001 的替换壳有历史运行引用，应被归档停用且清空 single_job_definition_id；
            //    - 9002 的替换壳无任何引用，应被彻底清理；
            //    - 原工作流 9101 / 9102 精确恢复 single_job_definition_id 且不改 workflow_code。
            executeSql(dataSource, rollbackSql);

            Map<String, Object> restored9101 = jdbc.queryForMap(selectWorkflowSql, "promo-t1", 9101L);
            Map<String, Object> restored9102 = jdbc.queryForMap(selectWorkflowSql, "promo-t1", 9102L);
            assertThat(restored9101.get("single_job_definition_id")).isEqualTo(9001L);
            assertThat(restored9101.get("workflow_code")).isEqualTo("JOB-WF-9001");
            assertThat(restored9102.get("single_job_definition_id")).isEqualTo(9002L);
            assertThat(restored9102.get("workflow_code")).isEqualTo("JOB-WF-9002");

            Map<String, Object> archivedShell9001 = jdbc.queryForMap(selectWorkflowSql, "promo-t1", shell9001Id);
            assertThat(archivedShell9001.get("single_job_definition_id")).isNull();
            assertThat(archivedShell9001.get("enabled")).isEqualTo(false);

            String countShell9002Sql = """
                    SELECT COUNT(*) FROM batch.workflow_definition
                     WHERE tenant_id = ? AND workflow_code = 'JOB-SHELL-9002'
                    """;
            Integer shell9002Remaining = jdbc.queryForObject(countShell9002Sql, Integer.class, "promo-t1");
            assertThat(shell9002Remaining).isZero();

            Integer auditCountAfterRollback = jdbc.queryForObject(countAuditSql, Integer.class, "promo-t1");
            assertThat(auditCountAfterRollback).isZero();
        }
    }

    private static Long seedPostPromotionFixtures(JdbcTemplate jdbc) {
        String insertTenantSql = """
                INSERT INTO batch.tenant (tenant_id, tenant_name, status)
                VALUES ('promo-t1', 'Promotion Test Tenant', 'ACTIVE')
                """;
        String insertCalendarSql = """
                INSERT INTO batch.business_calendar (tenant_id, calendar_code, calendar_name, timezone, enabled)
                VALUES ('promo-t1', 'default_calendar', 'Default Calendar', 'Asia/Shanghai', TRUE)
                """;
        String insertJobsSql = """
                INSERT INTO batch.job_definition (
                    id, tenant_id, job_code, job_name, job_type, schedule_type, schedule_expr,
                    timezone, calendar_code, trigger_mode, enabled
                ) VALUES
                    (9001, 'promo-t1', 'daily_recon_job', 'Daily Recon Job', 'GENERAL', 'CRON', '0 0 2 * * ?', 'Asia/Shanghai', 'default_calendar', 'SCHEDULED', TRUE),
                    (9002, 'promo-t1', 'poll_sync_job', 'Poll Sync Job', 'GENERAL', 'FIXED_RATE', '300', 'Asia/Shanghai', 'default_calendar', 'SCHEDULED', TRUE),
                    (9003, 'promo-t1', 'manual_adhoc_job', 'Manual Adhoc Job', 'GENERAL', 'MANUAL', NULL, 'Asia/Shanghai', 'default_calendar', 'MANUAL', TRUE)
                """;
        String insertWorkflowsSql = """
                INSERT INTO batch.workflow_definition (
                    id, tenant_id, workflow_code, workflow_name, workflow_type, version, enabled,
                    single_job_definition_id, schedule_enabled, schedule_type, schedule_expr,
                    timezone, trigger_mode, calendar_code
                ) VALUES
                    (9101, 'promo-t1', 'JOB-WF-9001', 'daily_recon_job 单作业工作流', 'DAG', 1, TRUE, NULL, TRUE, 'CRON', '0 0 2 * * ?', 'Asia/Shanghai', 'SCHEDULED', 'default_calendar'),
                    (9102, 'promo-t1', 'JOB-WF-9002', 'poll_sync_job 单作业工作流', 'DAG', 1, TRUE, NULL, FALSE, 'FIXED_RATE', '300', 'Asia/Shanghai', 'SCHEDULED', 'default_calendar'),
                    (9103, 'promo-t1', 'JOB-WF-9003', 'manual_adhoc_job 单作业工作流', 'DAG', 1, TRUE, 9003, FALSE, 'MANUAL', NULL, 'Asia/Shanghai', 'MANUAL', 'default_calendar'),
                    (9201, 'promo-t1', 'JOB-SHELL-9001', 'daily_recon_job 托管壳', 'DAG', 1, TRUE, 9001, FALSE, 'MANUAL', NULL, 'Asia/Shanghai', 'MANUAL', 'default_calendar'),
                    (9202, 'promo-t1', 'JOB-SHELL-9002', 'poll_sync_job 托管壳', 'DAG', 1, TRUE, 9002, FALSE, 'MANUAL', NULL, 'Asia/Shanghai', 'MANUAL', 'default_calendar')
                """;
        String insertWorkflowNodesSql = """
                INSERT INTO batch.workflow_node (
                    tenant_id, workflow_definition_id, node_code, node_name, node_type,
                    related_job_code, node_order, retry_policy, retry_max_count, timeout_seconds, enabled
                ) VALUES
                    ('promo-t1', 9101, 'START', '开始', 'START', NULL, 0, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9101, 'JOB', 'Daily Recon Job', 'JOB', 'daily_recon_job', 1, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9101, 'END', '结束', 'END', NULL, 2, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9102, 'START', '开始', 'START', NULL, 0, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9102, 'JOB', 'Poll Sync Job', 'JOB', 'poll_sync_job', 1, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9102, 'END', '结束', 'END', NULL, 2, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9103, 'START', '开始', 'START', NULL, 0, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9103, 'JOB', 'Manual Adhoc Job', 'JOB', 'manual_adhoc_job', 1, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9103, 'END', '结束', 'END', NULL, 2, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9201, 'START', '开始', 'START', NULL, 0, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9201, 'JOB', 'Daily Recon Job', 'JOB', 'daily_recon_job', 1, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9201, 'END', '结束', 'END', NULL, 2, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9202, 'START', '开始', 'START', NULL, 0, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9202, 'JOB', 'Poll Sync Job', 'JOB', 'poll_sync_job', 1, 'NONE', 0, 0, TRUE),
                    ('promo-t1', 9202, 'END', '结束', 'END', NULL, 2, 'NONE', 0, 0, TRUE)
                """;
        String insertWorkflowEdgesSql = """
                INSERT INTO batch.workflow_edge (
                    tenant_id, workflow_definition_id, from_node_code, to_node_code, edge_type, enabled
                ) VALUES
                    ('promo-t1', 9101, 'START', 'JOB', 'SUCCESS', TRUE),
                    ('promo-t1', 9101, 'JOB', 'END', 'SUCCESS', TRUE),
                    ('promo-t1', 9102, 'START', 'JOB', 'SUCCESS', TRUE),
                    ('promo-t1', 9102, 'JOB', 'END', 'SUCCESS', TRUE),
                    ('promo-t1', 9103, 'START', 'JOB', 'SUCCESS', TRUE),
                    ('promo-t1', 9103, 'JOB', 'END', 'SUCCESS', TRUE),
                    ('promo-t1', 9201, 'START', 'JOB', 'SUCCESS', TRUE),
                    ('promo-t1', 9201, 'JOB', 'END', 'SUCCESS', TRUE),
                    ('promo-t1', 9202, 'START', 'JOB', 'SUCCESS', TRUE),
                    ('promo-t1', 9202, 'JOB', 'END', 'SUCCESS', TRUE)
                """;
        String insertPromotionLogSql = """
                INSERT INTO batch.workflow_single_job_promotion_log (
                    tenant_id, workflow_definition_id, original_single_job_definition_id,
                    original_workflow_code, replacement_shell_workflow_id
                ) VALUES
                    ('promo-t1', 9101, 9001, 'JOB-WF-9001', 9201),
                    ('promo-t1', 9102, 9002, 'JOB-WF-9002', 9202)
                """;
        String insertHistoryRunSql = """
                INSERT INTO batch.workflow_run (
                    id, tenant_id, workflow_definition_id, single_job_definition_id,
                    biz_date, run_status, trace_id
                ) VALUES (9501, 'promo-t1', 9101, 9001, DATE '2026-12-27', 'SUCCESS', 'trace-history-9501')
                """;
        jdbc.update(insertTenantSql);
        jdbc.update(insertCalendarSql);
        jdbc.update(insertJobsSql);
        jdbc.update(insertWorkflowsSql);
        jdbc.update(insertWorkflowNodesSql);
        jdbc.update(insertWorkflowEdgesSql);
        jdbc.update(insertPromotionLogSql);
        jdbc.update(insertHistoryRunSql);
        return 9201L;
    }

    private static void executeSql(SingleConnectionDataSource dataSource, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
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
