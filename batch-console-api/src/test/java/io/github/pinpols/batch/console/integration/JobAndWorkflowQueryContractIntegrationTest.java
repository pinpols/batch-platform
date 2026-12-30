package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.console.BatchConsoleApiApplication;

@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("作业与工作流查询及重跑回执契约: 真实 HTTP 与 PostgreSQL 验证")
class JobAndWorkflowQueryContractIntegrationTest extends AbstractMutationIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    @DisplayName("作业定义服务端按 jobName/workerGroup/queueCode 大小写不敏感字面子串过滤，且 triggerMode 与总数一致并隔离租户")
    void shouldFilterJobDefinitionsServerSideWithAccurateTotalsAndTenantIsolation() throws Exception {
        String tenant = "job-filter-" + System.nanoTime();
        String otherTenant = tenant + "-other";

        seedJob(tenant, "UPSTREAM_A", "Upstream A", "GRP_UP", "Q_UP", "MANUAL", null);
        seedJob(tenant, "UPSTREAM_B", "Upstream B", "GRP_UP", "Q_UP", "MANUAL", null);
        seedJob(otherTenant, "UPSTREAM_A", "Foreign Upstream A", "GRP_UP", "Q_UP", "MANUAL", null);

        seedJob(tenant, "JOB_MATCH_1", "Daily_Settle 100% Alpha", "GRP_ALPHA", "Q_FAST_1", "SCHEDULED", "UPSTREAM_A");
        seedJob(tenant, "JOB_MATCH_2", "Daily_Settle 100% Beta", "grp_alpha_2", "q_fast_2", "SCHEDULED", "UPSTREAM_B");
        // 下划线字面校验：不能被 LIKE 通配符误命中
        seedJob(tenant, "JOB_WILDCARD", "DailyXSettle 100X", "GRPXALPHA", "QXFAST", "SCHEDULED", "UPSTREAM_A");
        seedJob(tenant, "JOB_MANUAL", "Daily_Settle 100% Manual", "GRP_ALPHA", "Q_FAST_1", "MANUAL", null);
        for (int i = 0; i < 25; i++) {
            seedJob(tenant, "JOB_NOISE_" + i, "Other Job " + i, "GRP_OTHER", "Q_OTHER", "MANUAL", null);
        }
        seedJob(
                otherTenant,
                "JOB_FOREIGN",
                "Daily_Settle 100% Foreign",
                "GRP_ALPHA",
                "Q_FAST_1",
                "SCHEDULED",
                "UPSTREAM_A");

        String page1Body = client.get()
                .uri(b -> b.path("/api/console/queries/job-definitions")
                        .queryParam("tenantId", tenant)
                        .queryParam("jobName", "daily_settle 100%")
                        .queryParam("workerGroup", "grp_alpha")
                        .queryParam("queueCode", "q_fast")
                        .queryParam("triggerMode", "SCHEDULED")
                        .queryParam("hasUpstreamDependency", true)
                        .queryParam("pageNo", 1)
                        .queryParam("pageSize", 1)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode page1 = JSON.readTree(page1Body).path("data");
        assertThat(page1.path("total").asLong()).isEqualTo(2);
        assertThat(page1.path("items").size()).isEqualTo(1);
        assertThat(page1.path("items").get(0).path("jobCode").asText()).isEqualTo("JOB_MATCH_2");

        String page2Body = client.get()
                .uri(b -> b.path("/api/console/queries/job-definitions")
                        .queryParam("tenantId", tenant)
                        .queryParam("jobName", "daily_settle 100%")
                        .queryParam("workerGroup", "grp_alpha")
                        .queryParam("queueCode", "q_fast")
                        .queryParam("triggerMode", "SCHEDULED")
                        .queryParam("hasUpstreamDependency", true)
                        .queryParam("pageNo", 2)
                        .queryParam("pageSize", 1)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode page2 = JSON.readTree(page2Body).path("data");
        assertThat(page2.path("total").asLong()).isEqualTo(2);
        assertThat(page2.path("items").get(0).path("jobCode").asText()).isEqualTo("JOB_MATCH_1");
    }

    @Test
    @DisplayName("工作流定义默认在 SQL 分页前排除内部托管壳，支持 exactWorkflowCode 与工作流运行多状态及业务日过滤")
    void shouldExcludeSystemShellsBeforePagingAndFilterWorkflowRunsByMultiStatusAndBizDate() throws Exception {
        String tenant = "wf-contract-" + System.nanoTime();
        String otherTenant = tenant + "-other";

        // 写入超过一页大小的未定时内部托管单作业壳，验证首屏直接找到用户工作流且 total 精确
        for (int i = 0; i < 30; i++) {
            Long shellJobId = seedJob(tenant, "SHELL_JOB_" + i, "Shell Job " + i, "GRP", "Q1", "MANUAL", null);
            seedWorkflowDefinition(tenant, "JOB-WF-SHELL-" + i, "Shell " + i, shellJobId, false, "MANUAL", null);
        }
        Long userWf1 = seedWorkflowDefinition(tenant, "WF_1", "Daily_Order Flow", null, true, "CRON", "0 0 1 * * ?");
        seedWorkflowDefinition(tenant, "WF_10", "Daily_Order Extended", null, true, "CRON", "0 0 2 * * ?");
        seedWorkflowDefinition(otherTenant, "WF_1", "Foreign Flow", null, true, "CRON", "0 0 1 * * ?");

        String defaultBody = client.get()
                .uri(b -> b.path("/api/console/queries/workflow-definitions")
                        .queryParam("tenantId", tenant)
                        .queryParam("pageNo", 1)
                        .queryParam("pageSize", 10)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode defaultData = JSON.readTree(defaultBody).path("data");
        assertThat(defaultData.path("total").asLong()).isEqualTo(2);
        assertThat(defaultData.path("items").size()).isEqualTo(2);

        String exactCodeBody = client.get()
                .uri(b -> b.path("/api/console/queries/workflow-definitions")
                        .queryParam("tenantId", tenant)
                        .queryParam("exactWorkflowCode", "WF_1")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode exactCodeData = JSON.readTree(exactCodeBody).path("data");
        assertThat(exactCodeData.path("total").asLong()).isEqualTo(1);
        assertThat(exactCodeData.path("items").get(0).path("workflowCode").asText())
                .isEqualTo("WF_1");

        String includeShellBody = client.get()
                .uri(b -> b.path("/api/console/queries/workflow-definitions")
                        .queryParam("tenantId", tenant)
                        .queryParam("excludeSystemShell", false)
                        .queryParam("pageNo", 1)
                        .queryParam("pageSize", 5)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode includeShellData = JSON.readTree(includeShellBody).path("data");
        assertThat(includeShellData.path("total").asLong()).isEqualTo(32);

        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);
        seedWorkflowRun(tenant, userWf1, "FAILED", yesterday);
        seedWorkflowRun(tenant, userWf1, "TERMINATED", yesterday);
        seedWorkflowRun(tenant, userWf1, "SUCCESS", yesterday);
        seedWorkflowRun(tenant, userWf1, "FAILED", today);

        String runsBody = client.get()
                .uri(b -> b.path("/api/console/queries/workflow-runs")
                        .queryParam("tenantId", tenant)
                        .queryParam("runStatuses", "FAILED,TERMINATED")
                        .queryParam("bizDate", yesterday.toString())
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode runsData = JSON.readTree(runsBody).path("data");
        assertThat(runsData.path("total").asLong()).isEqualTo(2);
        assertThat(runsData.path("items").size()).isEqualTo(2);
    }

    @Test
    @DisplayName("重跑命令回执查询在 FAILED 态绝不误返源实例 ID，并跨日回填 jobCode 与 bizDate")
    void shouldTrackCrossDayRerunCompensationStatusAccuratelyInPostgres() throws Exception {
        String tenant = "rerun-cmd-" + System.nanoTime();
        LocalDate crossDayBizDate = LocalDate.now().minusDays(1);
        Long jobDefId = seedJob(tenant, "JOB_CROSS_DAY", "Cross Day Job", "GRP", "Q1", "MANUAL", null);
        Long sourceInstanceId = seedJobInstance(
                tenant, jobDefId, "JOB_CROSS_DAY", "INST-SRC-1", crossDayBizDate, "FAILED", "dedup-src-" + tenant);
        Long newInstanceId = seedJobInstance(
                tenant, jobDefId, "JOB_CROSS_DAY", "INST-NEW-2", crossDayBizDate, "RUNNING", "dedup-new-" + tenant);

        String failedCommandNo = "CMD-FAIL-" + System.nanoTime();
        seedCompensationCommand(
                tenant, failedCommandNo, "FAILED", null, null, sourceInstanceId, null, "CONFLICT", "disabled");

        String failedBody = client.get()
                .uri(b -> b.path("/api/console/jobs/compensations/{commandNo}")
                        .queryParam("tenantId", tenant)
                        .build(failedCommandNo))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode failedData = JSON.readTree(failedBody).path("data");
        assertThat(failedData.path("commandStatus").asText()).isEqualTo("FAILED");
        assertThat(failedData.path("jobCode").asText()).isEqualTo("JOB_CROSS_DAY");
        assertThat(failedData.path("bizDate").asText()).isEqualTo(crossDayBizDate.toString());
        assertThat(failedData.path("newJobInstanceId").isNull()).isTrue();
        assertThat(failedData.path("newInstanceNo").isNull()).isTrue();

        String successCommandNo = "CMD-OK-" + System.nanoTime();
        String summaryJson =
                "{\"action\":\"JOB_RERUN\",\"targetJobInstanceId\":" + newInstanceId + ",\"newTraceId\":\"trc-new\"}";
        seedCompensationCommand(
                tenant, successCommandNo, "SUCCESS", null, null, newInstanceId, summaryJson, null, null);

        String successBody = client.get()
                .uri(b -> b.path("/api/console/jobs/compensations/{commandNo}")
                        .queryParam("tenantId", tenant)
                        .build(successCommandNo))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode successData = JSON.readTree(successBody).path("data");
        assertThat(successData.path("commandStatus").asText()).isEqualTo("SUCCESS");
        assertThat(successData.path("jobCode").asText()).isEqualTo("JOB_CROSS_DAY");
        assertThat(successData.path("bizDate").asText()).isEqualTo(crossDayBizDate.toString());
        assertThat(successData.path("newJobInstanceId").asLong()).isEqualTo(newInstanceId);
        assertThat(successData.path("newInstanceNo").asText()).isEqualTo("INST-NEW-2");
        assertThat(successData.path("traceId").asText()).isEqualTo("trc-new");
    }

    private Long seedJob(
            String tenant,
            String jobCode,
            String jobName,
            String workerGroup,
            String queueCode,
            String triggerMode,
            String dependsOnJobCode) {
        String insertJobSql = """
                insert into batch.job_definition
                  (tenant_id, job_code, job_name, job_type, schedule_type, timezone,
                   worker_group, queue_code, trigger_mode, depends_on_job_code, enabled)
                values (?, ?, ?, 'GENERAL', 'MANUAL', 'UTC', ?, ?, ?, ?, true)
                returning id
                """;
        return jdbcTemplate.queryForObject(
                insertJobSql,
                Long.class,
                tenant,
                jobCode,
                jobName,
                workerGroup,
                queueCode,
                triggerMode,
                dependsOnJobCode);
    }

    private Long seedWorkflowDefinition(
            String tenant,
            String workflowCode,
            String workflowName,
            Long singleJobDefinitionId,
            boolean scheduleEnabled,
            String scheduleType,
            String scheduleExpr) {
        String insertWorkflowSql = """
                insert into batch.workflow_definition
                  (tenant_id, workflow_code, workflow_name, workflow_type, version, enabled,
                   single_job_definition_id, schedule_enabled, schedule_type, schedule_expr)
                values (?, ?, ?, 'DAG', 1, true, ?, ?, ?, ?)
                returning id
                """;
        return jdbcTemplate.queryForObject(
                insertWorkflowSql,
                Long.class,
                tenant,
                workflowCode,
                workflowName,
                singleJobDefinitionId,
                scheduleEnabled,
                scheduleType,
                scheduleExpr);
    }

    private void seedWorkflowRun(String tenant, Long workflowDefId, String runStatus, LocalDate bizDate) {
        String snapshot = "{\"schemaVersion\":2,\"workflowDefinitionId\":" + workflowDefId
                + ",\"workflowVersion\":1,\"nodes\":[{\"nodeCode\":\"A\",\"nodeType\":\"JOB\"}],\"edges\":[]}";
        String insertRunSql = """
                insert into batch.workflow_run
                  (tenant_id, workflow_definition_id, workflow_version_snapshot, run_status, biz_date, execution_snapshot)
                values (?, ?, 1, ?, ?, ?::jsonb)
                """;
        jdbcTemplate.update(insertRunSql, tenant, workflowDefId, runStatus, bizDate, snapshot);
    }

    private Long seedJobInstance(
            String tenant,
            Long jobDefId,
            String jobCode,
            String instanceNo,
            LocalDate bizDate,
            String status,
            String dedupKey) {
        String insertInstanceSql = """
                insert into batch.job_instance
                  (tenant_id, job_definition_id, job_code, instance_no, biz_date,
                   trigger_type, instance_status, dedup_key)
                values (?, ?, ?, ?, ?, 'MANUAL', ?, ?)
                returning id
                """;
        return jdbcTemplate.queryForObject(
                insertInstanceSql, Long.class, tenant, jobDefId, jobCode, instanceNo, bizDate, status, dedupKey);
    }

    private void seedCompensationCommand(
            String tenant,
            String commandNo,
            String commandStatus,
            String jobCode,
            LocalDate bizDate,
            Long relatedJobInstanceId,
            String resultSummaryJson,
            String errorCode,
            String errorMessage) {
        String insertCommandSql = """
                insert into batch.compensation_command
                  (tenant_id, command_no, compensation_type, command_status, job_code, biz_date,
                   related_job_instance_id, trace_id, result_summary, error_code, error_message)
                values (?, ?, 'JOB', ?, ?, ?, ?, 'trc-cmd', ?::jsonb, ?, ?)
                """;
        jdbcTemplate.update(
                insertCommandSql,
                tenant,
                commandNo,
                commandStatus,
                jobCode,
                bizDate,
                relatedJobInstanceId,
                resultSummaryJson,
                errorCode,
                errorMessage);
    }
}
