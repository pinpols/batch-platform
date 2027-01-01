package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.BatchOrchestratorApplication;
import io.github.pinpols.batch.orchestrator.application.service.governance.ArrivalGroupActionReceipt;
import io.github.pinpols.batch.orchestrator.application.service.governance.FileGovernanceService;
import io.github.pinpols.batch.orchestrator.domain.command.ArrivalGroupGovernanceCommand;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileGovernanceScheduler;
import io.github.pinpols.batch.orchestrator.integration.support.LaunchIntegrationFixture;
import io.github.pinpols.batch.orchestrator.integration.support.LaunchIntegrationFixture.WorkflowLaunchSeed;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

@SpringBootTest(
        classes = BatchOrchestratorApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "batch.file-governance.arrival.enabled=true")
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("文件到达组人工处置闭环集成(PG19): 动作枚举、跨日隔离、占位过滤与人工/自动并发幂等")
class ArrivalGroupManualActionIntegrationTest extends AbstractIntegrationTest {

    private static final String TENANT = "t1";

    private final FileGovernanceService fileGovernanceService;
    private final FileGovernanceScheduler fileGovernanceScheduler;
    private final JdbcTemplate jdbcTemplate;
    private final List<Long> createdFileIds = new ArrayList<>();

    ArrivalGroupManualActionIntegrationTest(
            FileGovernanceService fileGovernanceService,
            FileGovernanceScheduler fileGovernanceScheduler,
            JdbcTemplate jdbcTemplate) {
        this.fileGovernanceService = fileGovernanceService;
        this.fileGovernanceScheduler = fileGovernanceScheduler;
        this.jdbcTemplate = jdbcTemplate;
    }

    @AfterEach
    void cleanupCreatedFileRecords() {
        final String deleteAuditSql = """
                delete from batch.file_audit_log
                where tenant_id = ? and file_id = ?
                  and not exists (
                      select 1 from batch.job_partition jp
                      where jp.tenant_id = ? and jp.source_file_id = ?
                  )
                """;
        final String deleteFileSql = """
                delete from batch.file_record
                where tenant_id = ? and id = ?
                  and not exists (
                      select 1 from batch.job_partition jp
                      where jp.tenant_id = ? and jp.source_file_id = ?
                  )
                """;
        for (Long fileId : createdFileIds) {
            jdbcTemplate.update(deleteAuditSql, TENANT, fileId, TENANT, fileId);
            jdbcTemplate.update(deleteFileSql, TENANT, fileId, TENANT, fileId);
        }
        createdFileIds.clear();
    }

    @Test
    @DisplayName("单日工作流束执行 TRIGGER_NOW 真实发起根运行并返回可追溯回执，重复提交幂等复用同一运行")
    void shouldLaunchWorkflowAndBeIdempotentOnRetry_whenManualTriggerNow() {
        WorkflowLaunchSeed seed =
                LaunchIntegrationFixture.prepareBundleLaunchWithWorker(jdbcTemplate, TENANT, "BUNDLE_IMPORT", "IMPORT");
        String workflowCode = "WF-" + seed.jobCode();
        LocalDate bizDate = LocalDate.of(2026, 6, 21);
        String groupCode = "manual-single-" + Long.toUnsignedString(System.nanoTime());

        long fileId = insertArrivalFile(groupCode, bizDate, "orders.csv", workflowCode, "TPL_ORDER", false, true);

        ArrivalGroupGovernanceCommand cmd = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(groupCode)
                .bizDate(bizDate.toString())
                .action("TRIGGER_NOW")
                .operatorId("op-admin")
                .traceId("trace-single-1")
                .reason("manual trigger")
                .build();

        ArrivalGroupActionReceipt first = RlsTenantContextHolder.runWithTenant(
                TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(cmd));
        assertThat(first.status()).isEqualTo("TRIGGERED");
        assertThat(first.action()).isEqualTo("TRIGGER_NOW");
        assertThat(first.bizDate()).isEqualTo("2026-06-21");
        assertThat(first.affectedFileCount()).isEqualTo(1);
        assertThat(first.launchStatus()).isEqualTo("LAUNCHED");
        assertThat(first.triggerRequestId()).isNotBlank();
        assertThat(first.workflowRunId()).isNotNull();

        // 幂等重试不得创建第二条 trigger_request 或 workflow_run
        ArrivalGroupActionReceipt retry = RlsTenantContextHolder.runWithTenant(
                TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(cmd));
        assertThat(retry.status()).isEqualTo("TRIGGERED");
        assertThat(retry.launchStatus()).isEqualTo("LAUNCHED");
        assertThat(retry.triggerRequestId()).isEqualTo(first.triggerRequestId());
        assertThat(retry.workflowRunId()).isEqualTo(first.workflowRunId());

        Integer triggerCount = jdbcTemplate.queryForObject(
                "select count(*) from batch.trigger_request where tenant_id = ? and request_id = ?",
                Integer.class,
                TENANT,
                first.triggerRequestId());
        final String countWorkflowRunsSql = """
                select count(*) from batch.workflow_run r
                join batch.trigger_request tr on tr.tenant_id = r.tenant_id and tr.id = r.trigger_request_id
                where tr.tenant_id = ? and tr.request_id = ?
                """;
        Integer runCount =
                jdbcTemplate.queryForObject(countWorkflowRunsSql, Integer.class, TENANT, first.triggerRequestId());
        String persistedState = jdbcTemplate.queryForObject(
                "select metadata_json ->> 'arrivalState' from batch.file_record where id = ?", String.class, fileId);
        assertThat(triggerCount).isEqualTo(1);
        assertThat(runCount).isEqualTo(1);
        assertThat(persistedState).isEqualTo("TRIGGERED");
    }

    @Test
    @DisplayName("跨日同组仅更新目标业务日且排除未确认上传占位行，未传业务日或传 CONFIRM 被拒绝")
    void shouldIsolateTargetBizDateAndExcludeUnconfirmedPlaceholders() {
        LocalDate day1 = LocalDate.of(2026, 6, 21);
        LocalDate day2 = LocalDate.of(2026, 6, 22);
        String groupCode = "manual-crossday-" + Long.toUnsignedString(System.nanoTime());

        long day1Confirmed = insertArrivalFile(groupCode, day1, "d1.csv", null, null, false, true);
        long day1Placeholder = insertArrivalFile(groupCode, day1, "d1-placeholder.csv", null, null, true, false);
        long day2Confirmed = insertArrivalFile(groupCode, day2, "d2.csv", null, null, false, true);

        // 非法 CONFIRM 动作必须以 INVALID_ARGUMENT（400）拒绝
        ArrivalGroupGovernanceCommand badConfirm = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(groupCode)
                .bizDate(day1.toString())
                .action("CONFIRM")
                .operatorId("op-admin")
                .traceId("trace-bad")
                .build();
        assertThatThrownBy(() -> RlsTenantContextHolder.runWithTenant(
                        TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(badConfirm)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.INVALID_ARGUMENT);

        // 跨日同组未传 bizDate 时必须以 STATE_CONFLICT 拒绝
        ArrivalGroupGovernanceCommand ambiguous = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(groupCode)
                .action("TRIGGER_NOW")
                .operatorId("op-admin")
                .traceId("trace-ambig")
                .build();
        assertThatThrownBy(() -> RlsTenantContextHolder.runWithTenant(
                        TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(ambiguous)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.STATE_CONFLICT);

        // 仅更新目标业务日 day1Confirmed，不触碰占位行与次日文件
        ArrivalGroupGovernanceCommand targeted = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(groupCode)
                .bizDate(day1.toString())
                .action("TRIGGER_NOW")
                .operatorId("op-admin")
                .traceId("trace-day1")
                .build();
        ArrivalGroupActionReceipt receipt = RlsTenantContextHolder.runWithTenant(
                TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(targeted));
        assertThat(receipt.status()).isEqualTo("TRIGGERED");
        assertThat(receipt.bizDate()).isEqualTo("2026-06-21");
        assertThat(receipt.affectedFileCount()).isEqualTo(1);

        assertThat(arrivalStateOf(day1Confirmed)).isEqualTo("TRIGGERED");
        assertThat(arrivalStateOf(day1Placeholder)).isEqualTo("WAITING_ARRIVAL");
        assertThat(arrivalStateOf(day2Confirmed)).isEqualTo("WAITING_ARRIVAL");
    }

    @Test
    @DisplayName("人工 TRIGGER_NOW 与自动到达组扫描并发竞争时至多创建一个有效 trigger_request 与 workflow_run")
    void shouldCreateAtMostOneTriggerRequest_whenManualAndAutoTriggerRace() throws Exception {
        WorkflowLaunchSeed seed =
                LaunchIntegrationFixture.prepareBundleLaunchWithWorker(jdbcTemplate, TENANT, "BUNDLE_IMPORT", "IMPORT");
        String workflowCode = "WF-" + seed.jobCode();
        LocalDate bizDate = LocalDate.of(2026, 6, 23);
        String groupCode = "manual-race-" + Long.toUnsignedString(System.nanoTime());

        insertArrivalFile(groupCode, bizDate, "orders.csv", workflowCode, "TPL_ORDER", false, true);

        ArrivalGroupGovernanceCommand manualCmd = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(groupCode)
                .bizDate(bizDate.toString())
                .action("TRIGGER_NOW")
                .operatorId("op-race")
                .traceId("trace-race")
                .build();

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ArrivalGroupActionReceipt> manualFuture = pool.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("race start gate timed out");
                }
                return RlsTenantContextHolder.runWithTenant(
                        TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(manualCmd));
            });
            Future<Void> autoFuture = pool.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("race start gate timed out");
                }
                fileGovernanceScheduler.manageFileArrivalGroups();
                return null;
            });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            ArrivalGroupActionReceipt receipt = manualFuture.get(60, TimeUnit.SECONDS);
            autoFuture.get(60, TimeUnit.SECONDS);

            assertThat(receipt.status()).isEqualTo("TRIGGERED");
            assertThat(receipt.launchStatus()).isEqualTo("LAUNCHED");
            assertThat(receipt.triggerRequestId()).isNotBlank();

            // 并发竞争收敛后的幂等重试必须返回已持久化的唯一 workflowRunId
            ArrivalGroupActionReceipt retryAfterRace = RlsTenantContextHolder.runWithTenant(
                    TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(manualCmd));
            assertThat(retryAfterRace.status()).isEqualTo("TRIGGERED");
            assertThat(retryAfterRace.launchStatus()).isEqualTo("LAUNCHED");
            assertThat(retryAfterRace.triggerRequestId()).isEqualTo(receipt.triggerRequestId());
            assertThat(retryAfterRace.workflowRunId()).isNotNull();

            Integer triggerCount = jdbcTemplate.queryForObject(
                    "select count(*) from batch.trigger_request where tenant_id = ? and request_id = ?",
                    Integer.class,
                    TENANT,
                    receipt.triggerRequestId());
            final String countWorkflowRunsSql = """
                    select count(*) from batch.workflow_run r
                    join batch.trigger_request tr on tr.tenant_id = r.tenant_id and tr.id = r.trigger_request_id
                    where tr.tenant_id = ? and tr.request_id = ?
                    """;
            Integer runCount = jdbcTemplate.queryForObject(
                    countWorkflowRunsSql, Integer.class, TENANT, receipt.triggerRequestId());
            assertThat(triggerCount).isEqualTo(1);
            assertThat(runCount).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("已触发到达组拒绝旧页面 CONTINUE_WAITING/SKIP_BATCH 回退，超时终态拒绝再触发")
    void shouldRejectTerminalRegressionsAndKeepStateConsistentUnderConcurrentOperators() {
        WorkflowLaunchSeed seed =
                LaunchIntegrationFixture.prepareBundleLaunchWithWorker(jdbcTemplate, TENANT, "BUNDLE_IMPORT", "IMPORT");
        String workflowCode = "WF-" + seed.jobCode();
        LocalDate bizDate1 = LocalDate.of(2026, 7, 1);
        LocalDate bizDate2 = LocalDate.of(2026, 7, 2);
        String triggeredGroup = "manual-no-regress-" + Long.toUnsignedString(System.nanoTime());
        String skippedGroup = "manual-skipped-" + Long.toUnsignedString(System.nanoTime());
        final String countWorkflowRunsSql = """
                select count(1) from batch.workflow_run
                where tenant_id = ? and workflow_definition_id = ? and biz_date = ?
                """;
        final String enablePolicyFlagsSql = """
                update batch.file_record
                set metadata_json = metadata_json || '{"allowEmptyRun":true,"allowSkipBizDate":true}'::jsonb
                where id = ?
                """;
        long triggeredFileId =
                insertArrivalFile(triggeredGroup, bizDate1, "r1.csv", workflowCode, "TPL_REG", false, false);
        jdbcTemplate.update(enablePolicyFlagsSql, triggeredFileId);

        ArrivalGroupGovernanceCommand triggerCmd = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(triggeredGroup)
                .bizDate(bizDate1.toString())
                .action("TRIGGER_NOW")
                .operatorId("op-a")
                .traceId("trace-no-regress-1")
                .reason("首次人工触发")
                .build();
        ArrivalGroupActionReceipt launched = RlsTenantContextHolder.runWithTenant(
                TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(triggerCmd));
        assertThat(launched.status()).isEqualTo("TRIGGERED");
        assertThat(arrivalStateOf(triggeredFileId)).isEqualTo("TRIGGERED");

        // 模拟旧页面提交 CONTINUE_WAITING / SKIP_BATCH / EMPTY_RUN，必须返回 STATE_CONFLICT 且不得回退状态
        for (String staleAction : List.of("CONTINUE_WAITING", "SKIP_BATCH", "EMPTY_RUN")) {
            ArrivalGroupGovernanceCommand staleCmd = ArrivalGroupGovernanceCommand.builder()
                    .tenantId(TENANT)
                    .fileGroupCode(triggeredGroup)
                    .bizDate(bizDate1.toString())
                    .action(staleAction)
                    .operatorId("op-stale")
                    .traceId("trace-stale-" + staleAction)
                    .reason("旧页面误提交")
                    .build();
            assertThatThrownBy(() -> RlsTenantContextHolder.runWithTenant(
                            TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(staleCmd)))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(ResultCode.STATE_CONFLICT);
        }
        assertThat(arrivalStateOf(triggeredFileId)).isEqualTo("TRIGGERED");
        Long launchedRuns = jdbcTemplate.queryForObject(
                countWorkflowRunsSql, Long.class, TENANT, seed.workflowDefinitionId(), bizDate1);
        assertThat(launchedRuns).isEqualTo(1L);

        // 重复 TRIGGER_NOW 仍保留幂等回执且不修改文件记录
        ArrivalGroupGovernanceCommand retryCmd = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(triggeredGroup)
                .bizDate(bizDate1.toString())
                .action("TRIGGER_NOW")
                .operatorId("op-b")
                .traceId("trace-no-regress-retry")
                .reason("幂等重试")
                .build();
        ArrivalGroupActionReceipt idempotent = RlsTenantContextHolder.runWithTenant(
                TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(retryCmd));
        assertThat(idempotent.status()).isEqualTo("TRIGGERED");
        assertThat(idempotent.affectedFileCount()).isZero();
        assertThat(idempotent.workflowRunId()).isEqualTo(launched.workflowRunId());

        // 跳过批次进入 TIMEOUT 终态后，禁止 CONTINUE_WAITING 或 TRIGGER_NOW
        long skippedFileId = insertArrivalFile(skippedGroup, bizDate2, "s1.csv", workflowCode, "TPL_REG", false, false);
        jdbcTemplate.update(enablePolicyFlagsSql, skippedFileId);
        ArrivalGroupGovernanceCommand skipCmd = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(skippedGroup)
                .bizDate(bizDate2.toString())
                .action("SKIP_BATCH")
                .operatorId("op-skip")
                .traceId("trace-skip-1")
                .reason("跳过当日批次")
                .build();
        ArrivalGroupActionReceipt skipped = RlsTenantContextHolder.runWithTenant(
                TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(skipCmd));
        assertThat(skipped.status()).isEqualTo("TIMEOUT");
        assertThat(arrivalStateOf(skippedFileId)).isEqualTo("TIMEOUT");
        for (String blockedAction : List.of("CONTINUE_WAITING", "TRIGGER_NOW")) {
            ArrivalGroupGovernanceCommand blockedCmd = ArrivalGroupGovernanceCommand.builder()
                    .tenantId(TENANT)
                    .fileGroupCode(skippedGroup)
                    .bizDate(bizDate2.toString())
                    .action(blockedAction)
                    .operatorId("op-after-skip")
                    .traceId("trace-after-skip-" + blockedAction)
                    .reason("终态后误操作")
                    .build();
            assertThatThrownBy(() -> RlsTenantContextHolder.runWithTenant(
                            TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(blockedCmd)))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(ResultCode.STATE_CONFLICT);
        }
        assertThat(arrivalStateOf(skippedFileId)).isEqualTo("TIMEOUT");
        Long skippedRuns = jdbcTemplate.queryForObject(
                countWorkflowRunsSql, Long.class, TENANT, seed.workflowDefinitionId(), bizDate2);
        assertThat(skippedRuns).isZero();
    }

    @Test
    @DisplayName("空跑终态后再次 TRIGGER_NOW 必须拒绝且不得新建工作流，重复 EMPTY_RUN 保持只读幂等")
    void shouldRejectTriggerNowAfterEmptyRunWithoutCreatingWorkflow() {
        WorkflowLaunchSeed seed =
                LaunchIntegrationFixture.prepareBundleLaunchWithWorker(jdbcTemplate, TENANT, "BUNDLE_IMPORT", "IMPORT");
        String workflowCode = "WF-" + seed.jobCode();
        LocalDate bizDate = LocalDate.of(2026, 7, 3);
        String groupCode = "manual-empty-origin-" + Long.toUnsignedString(System.nanoTime());
        final String enablePolicyFlagsSql = """
                update batch.file_record
                set metadata_json = metadata_json || '{"allowEmptyRun":true,"allowSkipBizDate":true}'::jsonb
                where id = ?
                """;
        final String countWorkflowRunsSql = """
                select count(1) from batch.workflow_run
                where tenant_id = ? and workflow_definition_id = ? and biz_date = ?
                """;
        long fileId = insertArrivalFile(groupCode, bizDate, "e1.csv", workflowCode, "TPL_EMPTY", false, false);
        jdbcTemplate.update(enablePolicyFlagsSql, fileId);

        ArrivalGroupGovernanceCommand emptyCmd = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(groupCode)
                .bizDate(bizDate.toString())
                .action("EMPTY_RUN")
                .operatorId("op-empty")
                .traceId("trace-empty-1")
                .reason("当日允许空跑")
                .build();
        ArrivalGroupActionReceipt emptyReceipt = RlsTenantContextHolder.runWithTenant(
                TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(emptyCmd));
        assertThat(emptyReceipt.status()).isEqualTo("TRIGGERED");
        assertThat(emptyReceipt.workflowRunId()).isNull();

        ArrivalGroupGovernanceCommand triggerAfterEmptyCmd = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(groupCode)
                .bizDate(bizDate.toString())
                .action("TRIGGER_NOW")
                .operatorId("op-late-trigger")
                .traceId("trace-trigger-after-empty")
                .reason("空跑后误点立即触发")
                .build();
        assertThatThrownBy(() -> RlsTenantContextHolder.runWithTenant(
                        TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(triggerAfterEmptyCmd)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.STATE_CONFLICT);

        Long runCount = jdbcTemplate.queryForObject(
                countWorkflowRunsSql, Long.class, TENANT, seed.workflowDefinitionId(), bizDate);
        assertThat(runCount).isZero();

        ArrivalGroupActionReceipt emptyRetry = RlsTenantContextHolder.runWithTenant(
                TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(emptyCmd));
        assertThat(emptyRetry.status()).isEqualTo("TRIGGERED");
        assertThat(emptyRetry.affectedFileCount()).isZero();
        assertThat(emptyRetry.workflowRunId()).isNull();
        assertThat(emptyRetry.reason()).isEqualTo("ALREADY_EMPTY_RUN");
    }

    @Test
    @DisplayName("SKIP_BATCH 与 TRIGGER_NOW 并发竞争行锁时，已跳过批次不得误启动工作流")
    void shouldRejectTriggerNowWithoutLaunchingWorkflow_whenSkipBatchWinsRowLock() throws Exception {
        WorkflowLaunchSeed seed =
                LaunchIntegrationFixture.prepareBundleLaunchWithWorker(jdbcTemplate, TENANT, "BUNDLE_IMPORT", "IMPORT");
        String workflowCode = "WF-" + seed.jobCode();
        LocalDate bizDate = LocalDate.of(2026, 7, 4);
        String groupCode = "manual-skip-race-" + Long.toUnsignedString(System.nanoTime());
        final String enablePolicyFlagsSql = """
                update batch.file_record
                set metadata_json = metadata_json || '{"allowEmptyRun":true,"allowSkipBizDate":true}'::jsonb
                where id = ?
                """;
        final String lockAndSkipSql = """
                update batch.file_record
                set metadata_json = metadata_json || jsonb_build_object('arrivalState','TIMEOUT','manualArrivalAction','SKIP_BATCH')
                where id = ?
                """;
        final String checkWaitingLockSql = """
                select count(*) from pg_stat_activity
                where wait_event_type = 'Lock' and query ilike '%update batch.file_record%'
                """;
        final String countWorkflowRunsSql = """
                select count(1) from batch.workflow_run
                where tenant_id = ? and workflow_definition_id = ? and biz_date = ?
                """;
        long fileId = insertArrivalFile(groupCode, bizDate, "race.csv", workflowCode, "TPL_RACE", false, false);
        jdbcTemplate.update(enablePolicyFlagsSql, fileId);

        ArrivalGroupGovernanceCommand triggerCmd = ArrivalGroupGovernanceCommand.builder()
                .tenantId(TENANT)
                .fileGroupCode(groupCode)
                .bizDate(bizDate.toString())
                .action("TRIGGER_NOW")
                .operatorId("op-trigger")
                .traceId("trace-skip-race")
                .reason("并发立即触发")
                .build();

        DataSource dataSource = jdbcTemplate.getDataSource();
        assertThat(dataSource).isNotNull();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(lockAndSkipSql)) {
                stmt.setLong(1, fileId);
                assertThat(stmt.executeUpdate()).isEqualTo(1);
            }
            Future<ArrivalGroupActionReceipt> task = pool.submit(() -> RlsTenantContextHolder.runWithTenant(
                    TENANT, () -> fileGovernanceService.operateArrivalGroupWithReceipt(triggerCmd)));
            boolean observedLockWait = false;
            for (int i = 0; i < 100; i++) {
                Integer waitingCount = jdbcTemplate.queryForObject(checkWaitingLockSql, Integer.class);
                if (waitingCount != null && waitingCount > 0) {
                    observedLockWait = true;
                    break;
                }
                Thread.sleep(50);
            }
            conn.commit();
            assertThat(observedLockWait).isTrue();
            assertThatThrownBy(() -> task.get(15, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e.getCause()).getCode())
                    .isEqualTo(ResultCode.STATE_CONFLICT);
        } finally {
            pool.shutdownNow();
        }
        assertThat(arrivalStateOf(fileId)).isEqualTo("TIMEOUT");
        Long runCount = jdbcTemplate.queryForObject(
                countWorkflowRunsSql, Long.class, TENANT, seed.workflowDefinitionId(), bizDate);
        assertThat(runCount).isZero();
    }

    private String arrivalStateOf(long fileId) {
        return jdbcTemplate.queryForObject(
                "select metadata_json ->> 'arrivalState' from batch.file_record where id = ?", String.class, fileId);
    }

    private long insertArrivalFile(
            String groupCode,
            LocalDate bizDate,
            String fileName,
            String workflowCode,
            String templateCode,
            boolean appManagedUnconfirmed,
            boolean triggerOnComplete) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("fileGroupCode", groupCode);
        metadata.put("waitFileGroupMode", "ALL_OF");
        metadata.put("requiredFileSet", fileName);
        metadata.put("arrivalTimeoutAction", "MANUAL_CONFIRM");
        metadata.put("arrivalState", "WAITING_ARRIVAL");
        metadata.put("triggerOnComplete", String.valueOf(triggerOnComplete));
        metadata.put("integrityState", "VERIFIED");
        if (workflowCode != null) {
            metadata.put("bundleWorkflowCode", workflowCode);
        }
        if (templateCode != null) {
            metadata.put("bundleTemplateCode", templateCode);
        }
        if (appManagedUnconfirmed) {
            metadata.put("uploadMode", "APP_MANAGED");
        }
        final String insertFileRecordSql = """
                insert into batch.file_record (
                    tenant_id, file_category, file_name, original_file_name, file_ext, file_format_type,
                    charset, mime_type, file_size_bytes, checksum_type, checksum_value,
                    storage_type, storage_path, storage_bucket, file_version, file_generation_no, is_latest,
                    source_type, arrival_channel_code, file_status, biz_date, trace_id, metadata_json, created_at, updated_at
                ) values (
                    ?, 'INPUT', ?, ?, 'csv', 'DELIMITED',
                    'UTF-8', 'text/csv', 128, 'SHA-256', ?,
                    'S3', ?, 'test-bucket', 'v1', 1, true,
                    'SYSTEM', 'ch-manual', 'RECEIVED', ?, 'trace-seed', ?::jsonb, current_timestamp, current_timestamp
                ) returning id
                """;
        Long id = jdbcTemplate.queryForObject(
                insertFileRecordSql,
                Long.class,
                TENANT,
                fileName,
                fileName,
                "sha-" + groupCode + "-" + bizDate + "-" + fileName,
                "s3://test-bucket/" + groupCode + "/" + bizDate + "/" + fileName,
                bizDate,
                JsonUtils.toJson(metadata));
        if (id != null) {
            createdFileIds.add(id);
            return id;
        }
        return -1L;
    }
}
