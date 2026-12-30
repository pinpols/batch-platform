package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.dto.LaunchResponse;
import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.TaskStatus;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.enums.WorkflowRunStatus;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.orchestrator.BatchOrchestratorApplication;
import io.github.pinpols.batch.orchestrator.application.service.task.InstanceManagementApplicationService;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowManagementResults.RunAction;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunLaunchService;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunManagementApplicationService;
import io.github.pinpols.batch.orchestrator.integration.support.LaunchIntegrationFixture;
import io.github.pinpols.batch.orchestrator.integration.support.LaunchIntegrationFixture.WorkflowLaunchSeed;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * BUG-1229-05：工作流取消/终止与子作业终止在真实 PostgreSQL 双连接并发交错下的不变量验收。
 *
 * <p>对应 PR #1694 编排终止锁序契约：
 * <ul>
 *   <li>{@link WorkflowRunManagementApplicationService#cancel}/{@code terminate} 经 {@code workflow_run}
 *       CAS 切终态并在同事务写 {@code WORKFLOW_TERMINAL} outbox，事务提交后再向子作业运行中任务下发协作取消信号
 *       （{@code cancel_requested = true}），避免持有 {@code workflow_run} 行锁期间反向锁 {@code job_instance}
 *       引发 AB-BA 死锁，同时保留批日结算的 {@code IN_FLIGHT} 保护；</li>
 *   <li>CAS 竞态失利时抛 {@link BizException}（{@link ResultCode#STATE_CONFLICT}）并回滚整笔事务，不写多余
 *       {@code WORKFLOW_TERMINAL} outbox，也不触发 {@code afterCommit} 协作取消信号；</li>
 *   <li>{@link InstanceManagementApplicationService#terminate} 走 {@code terminateInstanceAndReconcileWorkflow}，
 *       与工作流终止并发执行不发生 AB-BA 死锁，且在 {@code job_instance.version} 并发递增时回滚并零 outbox。</li>
 * </ul>
 */
@SpringBootTest(classes = BatchOrchestratorApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DisplayName("BUG-1229-05 工作流与子作业终止并发防护: 双连接 CAS、协作取消与无 AB-BA 死锁 PostgreSQL 集成测试")
class WorkflowRunTerminationConcurrencyIntegrationTest extends AbstractIntegrationTest {

    private static final long LOCK_WAIT_SECONDS = 10;
    private static final LocalDate BIZ_DATE = LocalDate.of(2026, 12, 29);

    private final WorkflowRunLaunchService workflowRunLaunchService;
    private final WorkflowRunManagementApplicationService workflowRunManagementService;
    private final InstanceManagementApplicationService instanceManagementService;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate requiresNewTx;

    private String tenantId;

    @Autowired
    WorkflowRunTerminationConcurrencyIntegrationTest(
            WorkflowRunLaunchService workflowRunLaunchService,
            WorkflowRunManagementApplicationService workflowRunManagementService,
            InstanceManagementApplicationService instanceManagementService,
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager) {
        this.workflowRunLaunchService = workflowRunLaunchService;
        this.workflowRunManagementService = workflowRunManagementService;
        this.instanceManagementService = instanceManagementService;
        this.jdbcTemplate = jdbcTemplate;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @BeforeEach
    void setUpTenant() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        tenantId = "wf-term-cc-" + suffix;
        String insertTenantSql = "INSERT INTO batch.tenant (tenant_id, tenant_name, status) VALUES (?, ?, 'ACTIVE')";
        jdbcTemplate.update(insertTenantSql, tenantId, "Workflow Termination Concurrency Tenant");
    }

    @AfterEach
    void cleanUpTenant() {
        List<String> tenantScopedDeletes = List.of(
                "DELETE FROM batch.outbox_event WHERE tenant_id = ?",
                "DELETE FROM batch.job_task WHERE tenant_id = ?",
                "DELETE FROM batch.job_partition WHERE tenant_id = ?",
                "DELETE FROM batch.workflow_node_run WHERE workflow_run_id IN (SELECT id FROM batch.workflow_run WHERE tenant_id = ?)",
                "DELETE FROM batch.workflow_run WHERE tenant_id = ?",
                "DELETE FROM batch.job_instance WHERE tenant_id = ?",
                "DELETE FROM batch.trigger_request WHERE tenant_id = ?",
                "DELETE FROM batch.worker_registry WHERE tenant_id = ?",
                "DELETE FROM batch.workflow_edge WHERE tenant_id = ?",
                "DELETE FROM batch.workflow_node WHERE tenant_id = ?",
                "DELETE FROM batch.workflow_definition WHERE tenant_id = ?",
                "DELETE FROM batch.job_definition WHERE tenant_id = ?",
                "DELETE FROM batch.business_calendar WHERE tenant_id = ?",
                "DELETE FROM batch.tenant WHERE tenant_id = ?");
        for (String deleteSql : tenantScopedDeletes) {
            jdbcTemplate.update(deleteSql, tenantId);
        }
    }

    @Test
    @DisplayName("双连接并发 terminate 与 cancel 竞争同一运行中工作流：仅一侧胜出写 1 条终态事件并提交后下发协作取消，另一侧报 STATE_CONFLICT 回滚")
    void shouldConvergeOnceAndSignalCooperativeCancel_whenTerminateAndCancelRaceConcurrently() throws Exception {
        assertSingleCancellation(false);
    }

    @Test
    @DisplayName("两个连接同时取消同一工作流时仅一方成功，终态事件与子任务取消信号保持一致")
    void shouldCancelOnce_whenTwoCancelRequestsRace() throws Exception {
        assertSingleCancellation(true);
    }

    private void assertSingleCancellation(boolean cancelFirst) throws Exception {
        RunningWorkflowFixture fixture = launchRunningWorkflowWithChildTask("race-cancel");
        CompletableFuture<Integer> winnerPid = new CompletableFuture<>();
        CountDownLatch releaseWinner = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<RunAction> winnerFuture = pool.submit(() -> requiresNewTx.execute(status -> {
                try {
                    RunAction action = cancelFirst
                            ? workflowRunManagementService.cancel(tenantId, fixture.workflowRunId())
                            : workflowRunManagementService.terminate(tenantId, fixture.workflowRunId());
                    winnerPid.complete(currentBackendPid());
                    awaitLatch(releaseWinner);
                    return action;
                } catch (Throwable ex) {
                    winnerPid.completeExceptionally(ex);
                    throw ex;
                }
            }));
            int blockerPid = winnerPid.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

            // 提交前 afterCommit 协作取消尚未生效
            assertThat(isTaskCancelRequested(fixture.jobTaskId())).isFalse();

            Future<Throwable> loserFuture = pool.submit(() -> {
                try {
                    workflowRunManagementService.cancel(tenantId, fixture.workflowRunId());
                    return null;
                } catch (Throwable ex) {
                    return ex;
                }
            });
            awaitBlockedBy(blockerPid);
            releaseWinner.countDown();

            RunAction winnerAction = winnerFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
            Throwable loserError = loserFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

            assertThat(winnerAction.status()).isEqualTo(WorkflowRunStatus.TERMINATED.code());
            assertThat(loserError)
                    .isInstanceOf(BizException.class)
                    .extracting(ex -> ((BizException) ex).getCode())
                    .isEqualTo(ResultCode.STATE_CONFLICT);

            assertThat(workflowRunStatus(fixture.workflowRunId())).isEqualTo(WorkflowRunStatus.TERMINATED.code());
            assertThat(countOutboxForAggregate("WORKFLOW_RUN", fixture.workflowRunId(), "WORKFLOW_TERMINAL"))
                    .isEqualTo(1L);
            // 提交后下发协作取消信号，同时保持在途子实例 RUNNING 以保护批日 IN_FLIGHT
            assertThat(isTaskCancelRequested(fixture.jobTaskId())).isTrue();
            assertThat(jobInstanceStatus(fixture.jobInstanceId())).isEqualTo(JobInstanceStatus.RUNNING.code());
        } finally {
            releaseWinner.countDown();
        }
    }

    @Test
    @DisplayName("并发终态推进先提交时 cancel 因 CAS 失利抛 STATE_CONFLICT 回滚，零 WORKFLOW_TERMINAL 事件且不下发协作取消")
    void shouldRollbackWithZeroOutboxAndNoCancelSignal_whenWorkflowRunCompletesConcurrently() throws Exception {
        RunningWorkflowFixture fixture = launchRunningWorkflowWithChildTask("race-success");
        CompletableFuture<Integer> finisherPid = new CompletableFuture<>();
        CountDownLatch releaseFinisher = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> finisherFuture = pool.submit(() -> requiresNewTx.executeWithoutResult(status -> {
                try {
                    String markWorkflowSuccessSql = """
                            UPDATE batch.workflow_run
                            SET run_status = 'SUCCESS',
                                finished_at = current_timestamp,
                                updated_at = current_timestamp
                            WHERE tenant_id = ? AND id = ?
                            """;
                    int updated = jdbcTemplate.update(markWorkflowSuccessSql, tenantId, fixture.workflowRunId());
                    assertThat(updated).isEqualTo(1);
                    finisherPid.complete(currentBackendPid());
                    awaitLatch(releaseFinisher);
                } catch (Throwable ex) {
                    finisherPid.completeExceptionally(ex);
                    throw ex;
                }
            }));
            int blockerPid = finisherPid.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

            Future<Throwable> cancelFailure = pool.submit(() -> {
                try {
                    workflowRunManagementService.cancel(tenantId, fixture.workflowRunId());
                    return null;
                } catch (Throwable ex) {
                    return ex;
                }
            });
            awaitBlockedBy(blockerPid);
            releaseFinisher.countDown();

            finisherFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
            Throwable error = cancelFailure.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

            assertThat(error)
                    .isInstanceOf(BizException.class)
                    .extracting(ex -> ((BizException) ex).getCode())
                    .isEqualTo(ResultCode.STATE_CONFLICT);
            assertThat(workflowRunStatus(fixture.workflowRunId())).isEqualTo(WorkflowRunStatus.SUCCESS.code());
            assertThat(countOutboxForAggregate("WORKFLOW_RUN", fixture.workflowRunId(), "WORKFLOW_TERMINAL"))
                    .isZero();
            assertThat(isTaskCancelRequested(fixture.jobTaskId())).isFalse();
        } finally {
            releaseFinisher.countDown();
        }
    }

    @Test
    @DisplayName("工作流终止与子作业实例终止双连接同时发起不发生 AB-BA 死锁，二者收敛终态且各写单条终态事件")
    void shouldAvoidAbbaDeadlockAndConvergeCleanly_whenWorkflowAndChildInstanceTerminateConcurrently()
            throws Exception {
        for (int round = 0; round < 3; round++) {
            RunningWorkflowFixture fixture = launchRunningWorkflowWithChildTask("abba-" + round);
            CyclicBarrier startGate = new CyclicBarrier(2);

            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                Future<Throwable> wfFuture = pool.submit(() -> {
                    startGate.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
                    try {
                        workflowRunManagementService.terminate(tenantId, fixture.workflowRunId());
                        return null;
                    } catch (Throwable ex) {
                        return ex;
                    }
                });
                Future<Throwable> instFuture = pool.submit(() -> {
                    startGate.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
                    try {
                        instanceManagementService.terminate(tenantId, fixture.jobInstanceId());
                        return null;
                    } catch (Throwable ex) {
                        return ex;
                    }
                });

                Throwable wfError = wfFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
                Throwable instError = instFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

                // 实例终止必然成功；工作流终止要么成功，要么在实例先推进工作流终态后以 STATE_CONFLICT 优雅退出，绝无死锁
                assertThat(instError).isNull();
                if (wfError != null) {
                    assertThat(wfError)
                            .isInstanceOf(BizException.class)
                            .extracting(ex -> ((BizException) ex).getCode())
                            .isEqualTo(ResultCode.STATE_CONFLICT);
                }

                assertThat(jobInstanceStatus(fixture.jobInstanceId())).isEqualTo(JobInstanceStatus.TERMINATED.code());
                assertThat(workflowRunStatus(fixture.workflowRunId()))
                        .isIn(WorkflowRunStatus.TERMINATED.code(), WorkflowRunStatus.FAILED.code());
                assertThat(countOutboxForAggregate("JOB_INSTANCE", fixture.jobInstanceId(), "JOB_TERMINAL"))
                        .isEqualTo(1L);
                assertThat(countOutboxForAggregate("WORKFLOW_RUN", fixture.workflowRunId(), "WORKFLOW_TERMINAL"))
                        .isEqualTo(1L);
            }
        }
    }

    @Test
    @DisplayName("子作业实例终止遇到并发 version 递增冲突时抛 STATE_CONFLICT 回滚，保留原运行态且零终态事件")
    void shouldRollbackWithZeroOutbox_whenChildInstanceVersionBumpedConcurrently() throws Exception {
        RunningWorkflowFixture fixture = launchRunningWorkflowWithChildTask("inst-ver-conflict");
        CompletableFuture<Integer> bumperPid = new CompletableFuture<>();
        CountDownLatch releaseBumper = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> bumperFuture = pool.submit(() -> requiresNewTx.executeWithoutResult(status -> {
                try {
                    String bumpVersionSql = """
                            UPDATE batch.job_instance
                            SET version = version + 1,
                                updated_at = current_timestamp
                            WHERE tenant_id = ? AND id = ?
                            """;
                    int updated = jdbcTemplate.update(bumpVersionSql, tenantId, fixture.jobInstanceId());
                    assertThat(updated).isEqualTo(1);
                    bumperPid.complete(currentBackendPid());
                    awaitLatch(releaseBumper);
                } catch (Throwable ex) {
                    bumperPid.completeExceptionally(ex);
                    throw ex;
                }
            }));
            int blockerPid = bumperPid.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

            Future<Throwable> terminateFailure = pool.submit(() -> {
                try {
                    instanceManagementService.terminate(tenantId, fixture.jobInstanceId());
                    return null;
                } catch (Throwable ex) {
                    return ex;
                }
            });
            awaitBlockedBy(blockerPid);
            releaseBumper.countDown();

            bumperFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
            Throwable error = terminateFailure.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

            assertThatThrownBy(() -> {
                        if (error != null) {
                            throw error;
                        }
                    })
                    .isInstanceOf(BizException.class)
                    .extracting(ex -> ((BizException) ex).getCode())
                    .isEqualTo(ResultCode.STATE_CONFLICT);
            assertThat(jobInstanceStatus(fixture.jobInstanceId())).isEqualTo(JobInstanceStatus.RUNNING.code());
            assertThat(workflowRunStatus(fixture.workflowRunId())).isEqualTo(WorkflowRunStatus.RUNNING.code());
            assertThat(countOutboxForAggregate("JOB_INSTANCE", fixture.jobInstanceId(), "JOB_TERMINAL"))
                    .isZero();
            assertThat(countOutboxForAggregate("WORKFLOW_RUN", fixture.workflowRunId(), "WORKFLOW_TERMINAL"))
                    .isZero();
        } finally {
            releaseBumper.countDown();
        }
    }

    private RunningWorkflowFixture launchRunningWorkflowWithChildTask(String tag) {
        WorkflowLaunchSeed seed = LaunchIntegrationFixture.prepareWorkflowLaunchWithWorker(
                jdbcTemplate, tenantId, "GENERAL", "DEFAULT", TriggerType.MANUAL, BIZ_DATE);
        LaunchResponse response = workflowRunLaunchService.launch(LaunchRequest.builder()
                .tenantId(tenantId)
                .workflowDefinitionId(seed.workflowDefinitionId())
                .bizDate(BIZ_DATE)
                .triggerType(TriggerType.MANUAL)
                .requestId(seed.requestId())
                .traceId("trace-wf-term-" + tag)
                .params(Map.of())
                .build());
        Long workflowRunId = Long.valueOf(response.instanceNo());
        Long jobInstanceId =
                LaunchIntegrationFixture.selectDispatchedJobInstanceId(jdbcTemplate, tenantId, response.instanceNo());
        assertThat(jobInstanceId).isNotNull();

        String selectTaskIdSql =
                "SELECT id FROM batch.job_task WHERE tenant_id = ? AND job_instance_id = ? ORDER BY id LIMIT 1";
        Long jobTaskId = jdbcTemplate.queryForObject(selectTaskIdSql, Long.class, tenantId, jobInstanceId);
        assertThat(jobTaskId).isNotNull();

        String markInstanceRunningSql = """
                UPDATE batch.job_instance
                SET instance_status = ?
                WHERE tenant_id = ? AND id = ?
                """;
        String markTaskRunningSql = """
                UPDATE batch.job_task
                SET task_status = ?, cancel_requested = false
                WHERE tenant_id = ? AND id = ?
                """;
        jdbcTemplate.update(markInstanceRunningSql, JobInstanceStatus.RUNNING.code(), tenantId, jobInstanceId);
        jdbcTemplate.update(markTaskRunningSql, TaskStatus.RUNNING.code(), tenantId, jobTaskId);

        assertThat(workflowRunStatus(workflowRunId)).isEqualTo(WorkflowRunStatus.RUNNING.code());
        assertThat(jobInstanceStatus(jobInstanceId)).isEqualTo(JobInstanceStatus.RUNNING.code());
        return new RunningWorkflowFixture(workflowRunId, jobInstanceId, jobTaskId);
    }

    private String workflowRunStatus(Long workflowRunId) {
        String sql = "SELECT run_status FROM batch.workflow_run WHERE tenant_id = ? AND id = ?";
        return jdbcTemplate.queryForObject(sql, String.class, tenantId, workflowRunId);
    }

    private String jobInstanceStatus(Long jobInstanceId) {
        String sql = "SELECT instance_status FROM batch.job_instance WHERE tenant_id = ? AND id = ?";
        return jdbcTemplate.queryForObject(sql, String.class, tenantId, jobInstanceId);
    }

    private boolean isTaskCancelRequested(Long jobTaskId) {
        String sql = "SELECT cancel_requested FROM batch.job_task WHERE tenant_id = ? AND id = ?";
        Boolean cancelRequested = jdbcTemplate.queryForObject(sql, Boolean.class, tenantId, jobTaskId);
        return Boolean.TRUE.equals(cancelRequested);
    }

    private long countOutboxForAggregate(String aggregateType, Long aggregateId, String eventType) {
        String sql = """
                SELECT count(*)
                FROM batch.outbox_event
                WHERE tenant_id = ?
                  AND aggregate_type = ?
                  AND aggregate_id = ?
                  AND event_type = ?
                """;
        Long count = jdbcTemplate.queryForObject(sql, Long.class, tenantId, aggregateType, aggregateId, eventType);
        return count == null ? 0L : count;
    }

    private int currentBackendPid() {
        String sql = "SELECT pg_backend_pid()";
        Integer pid = jdbcTemplate.queryForObject(sql, Integer.class);
        assertThat(pid).isNotNull();
        return pid;
    }

    private void awaitBlockedBy(int blockerPid) {
        String sql = "SELECT count(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))";
        await("contending transaction did not block on the PostgreSQL row lock")
                .atMost(Duration.ofSeconds(LOCK_WAIT_SECONDS))
                .pollInterval(Duration.ofMillis(10))
                .until(() -> {
                    Integer waiters = jdbcTemplate.queryForObject(sql, Integer.class, blockerPid);
                    return waiters != null && waiters > 0;
                });
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private record RunningWorkflowFixture(Long workflowRunId, Long jobInstanceId, Long jobTaskId) {}
}
