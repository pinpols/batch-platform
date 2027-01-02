package io.github.pinpols.batch.trigger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.Trigger;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;

import io.github.pinpols.batch.testing.AbstractIntegrationTest;
import io.github.pinpols.batch.trigger.BatchTriggerApplication;
import io.github.pinpols.batch.trigger.infrastructure.TriggerSchedulerFacade;
import io.github.pinpols.batch.trigger.infrastructure.scheduler.TriggerReconciler;
import io.github.pinpols.batch.trigger.mapper.TriggerDefinitionMapper;
import io.github.pinpols.batch.trigger.support.TriggerDescriptor;

@SpringBootTest(
        classes = BatchTriggerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "batch.kafka.namespace=wf-promotion-quartz-test")
@DisplayName("方案 B 升格后 Quartz 对账无重复触发且绝不为内部托管壳注册 Trigger")
class WorkflowSingleJobPromotionQuartzIntegrationTest extends AbstractIntegrationTest {

    private final Scheduler scheduler;
    private final TriggerReconciler triggerReconciler;
    private final TriggerDefinitionMapper triggerDefinitionLoader;
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    WorkflowSingleJobPromotionQuartzIntegrationTest(
            Scheduler scheduler,
            TriggerReconciler triggerReconciler,
            TriggerDefinitionMapper triggerDefinitionLoader,
            JdbcTemplate jdbcTemplate) {
        this.scheduler = scheduler;
        this.triggerReconciler = triggerReconciler;
        this.triggerDefinitionLoader = triggerDefinitionLoader;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Test
    @DisplayName("原地升格保持 Quartz JobKey 连续无双注册，补建托管壳永不进入调度列表")
    void shouldKeepSingleQuartzTriggerAfterPromotionAndNeverScheduleManagedShell() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String tenantId = "promo-q-" + suffix;
        String jobCode = "recon_job_" + suffix;
        String promotedWorkflowCode = "JOB-WF-" + suffix;
        String shellWorkflowCode = "JOB-SHELL-" + suffix;
        String dirtyShellWorkflowCode = "JOB-DIRTY-SHELL-" + suffix;

        String insertTenantSql = "INSERT INTO batch.tenant (tenant_id, tenant_name, status) VALUES (?, ?, 'ACTIVE')";
        String insertCalendarSql = """
                INSERT INTO batch.business_calendar (tenant_id, calendar_code, calendar_name, timezone, enabled)
                VALUES (?, 'default_calendar', 'Default', 'UTC', TRUE)
                """;
        String insertJobSql = """
                INSERT INTO batch.job_definition (
                    tenant_id, job_code, job_name, job_type, schedule_type, timezone, trigger_mode, enabled
                ) VALUES (?, ?, ?, 'GENERAL', 'MANUAL', 'UTC', 'MANUAL', TRUE)
                RETURNING id
                """;
        String insertWorkflowSql = """
                INSERT INTO batch.workflow_definition (
                    tenant_id, workflow_code, workflow_name, workflow_type, version, enabled,
                    single_job_definition_id, schedule_enabled, schedule_type, schedule_expr,
                    timezone, trigger_mode, calendar_code
                ) VALUES (?, ?, ?, 'DAG', 1, TRUE, ?, ?, ?, ?, 'UTC', ?, 'default_calendar')
                """;

        jdbcTemplate.update(insertTenantSql, tenantId, "Quartz Promotion Tenant");
        jdbcTemplate.update(insertCalendarSql, tenantId);
        Long jobId1 = jdbcTemplate.queryForObject(insertJobSql, Long.class, tenantId, jobCode, "Recon Job");
        Long jobId2 = jdbcTemplate.queryForObject(insertJobSql, Long.class, tenantId, jobCode + "_2", "Dirty Job");

        // 1. 升格后的正式工作流（single_job_definition_id = NULL，保留原 workflow_code 与 CRON）
        jdbcTemplate.update(
                insertWorkflowSql,
                tenantId,
                promotedWorkflowCode,
                "Promoted Recon Workflow",
                null,
                true,
                "CRON",
                "0 0 3 * * ?",
                "SCHEDULED");
        // 2. 补建的纯手动内部托管壳
        jdbcTemplate.update(
                insertWorkflowSql,
                tenantId,
                shellWorkflowCode,
                "Managed Shell",
                jobId1,
                false,
                "MANUAL",
                null,
                "MANUAL");
        // 3. 模拟脏数据：即使某个内部托管壳被误写成 CRON + schedule_enabled=true，调度器也必须拒绝加载与注册
        jdbcTemplate.update(
                insertWorkflowSql,
                tenantId,
                dirtyShellWorkflowCode,
                "Dirty Managed Shell",
                jobId2,
                true,
                "CRON",
                "0 0 4 * * ?",
                "SCHEDULED");

        JobKey promotedJobKey =
                JobKey.jobKey(tenantId + ":WF:" + promotedWorkflowCode, TriggerSchedulerFacade.JOB_GROUP);
        JobKey shellJobKey = JobKey.jobKey(tenantId + ":WF:" + shellWorkflowCode, TriggerSchedulerFacade.JOB_GROUP);
        JobKey dirtyShellJobKey =
                JobKey.jobKey(tenantId + ":WF:" + dirtyShellWorkflowCode, TriggerSchedulerFacade.JOB_GROUP);

        try {
            // 连续执行两次真实对账，验证幂等且无重复 Trigger（按仓库既有模式直接调目标对象绕过启动期 ShedLock 窗口）
            TriggerReconciler targetReconciler = AopTestUtils.getTargetObject(triggerReconciler);
            targetReconciler.reconcile();
            targetReconciler.reconcile();

            List<TriggerDescriptor> loaded = triggerDefinitionLoader.loadAll().stream()
                    .filter(descriptor -> tenantId.equals(descriptor.getTenantId()))
                    .toList();
            assertThat(loaded).extracting(TriggerDescriptor::getWorkflowCode).containsExactly(promotedWorkflowCode);

            assertThat(scheduler.checkExists(promotedJobKey)).isTrue();
            List<? extends Trigger> promotedTriggers = scheduler.getTriggersOfJob(promotedJobKey);
            assertThat(promotedTriggers).hasSize(1);
            assertThat(scheduler.checkExists(shellJobKey)).isFalse();
            assertThat(scheduler.checkExists(dirtyShellJobKey)).isFalse();
        } finally {
            scheduler.deleteJob(promotedJobKey);
            scheduler.deleteJob(shellJobKey);
            scheduler.deleteJob(dirtyShellJobKey);
            jdbcTemplate.update("DELETE FROM batch.scheduled_occurrence WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.scheduled_occurrence_coverage WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.workflow_definition WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.job_definition WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.business_calendar WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.tenant WHERE tenant_id = ?", tenantId);
        }
    }
}
