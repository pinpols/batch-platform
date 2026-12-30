package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.BatchConsoleApiApplication;
import io.github.pinpols.batch.console.domain.job.application.ConsoleJobDefinitionApplicationService;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionCreateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionRollbackRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionUpdateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobDefinitionResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDetailResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDiffResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionSummaryResponse;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * BE-JOB-1227-01：作业定义普通更新与追加式回滚在真实 PostgreSQL 双事务交错下不得改写并发提交的启停状态。
 *
 * <p>交错方式：事务 B 先执行 {@code toggle(false)} 并持有 {@code job_definition} 行锁不提交；事务 A 在 READ COMMITTED
 * 下读到旧的 {@code enabled=true} 后执行 CAS 更新，被 B 的行锁阻塞（经 {@code pg_blocking_pids} 证实）；B 提交后 A
 * 在最新行版本上重新求值 {@code version = expectedVersion} 并写入。若更新 SQL 绑定了 {@code enabled}（无论 NULL 还是
 * 读到的旧值），都会出现 SQLSTATE 23502 或把作业重新启用。
 */
@SpringBootTest(
        classes = BatchConsoleApiApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "batch.kafka.namespace=job-versioning-concurrency-it")
@DisplayName("BE-JOB-1227-01 作业定义版本管理：普通更新/回滚与并发停用双事务交错 PostgreSQL 集成测试")
class JobDefinitionVersioningConcurrencyIntegrationTest extends AbstractIntegrationTest {

    private static final long LOCK_WAIT_SECONDS = 10;

    private final ConsoleJobDefinitionApplicationService jobService;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate requiresNewTx;

    private String tenantId;
    private String jobCode;

    @Autowired
    JobDefinitionVersioningConcurrencyIntegrationTest(
            ConsoleJobDefinitionApplicationService jobService,
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager) {
        this.jobService = jobService;
        this.jdbcTemplate = jdbcTemplate;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @BeforeEach
    void setUpTenant() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        tenantId = "jvc-" + suffix;
        jobCode = "JOB_VER_CC_" + suffix;
        String insertTenantSql = "INSERT INTO batch.tenant (tenant_id, tenant_name, status) VALUES (?, ?, 'ACTIVE')";
        String insertCalendarSql = """
                INSERT INTO batch.business_calendar (tenant_id, calendar_code, calendar_name, timezone, enabled)
                VALUES (?, 'default_calendar', 'Default', 'Asia/Shanghai', TRUE)
                """;
        jdbcTemplate.update(insertTenantSql, tenantId, "Job Version Concurrency Tenant");
        jdbcTemplate.update(insertCalendarSql, tenantId);
        authenticateAsAdmin();
    }

    @AfterEach
    void cleanUpTenant() {
        SecurityContextHolder.clearContext();
        List<String> tenantScopedDeletes = List.of(
                "DELETE FROM batch.workflow_edge WHERE tenant_id = ?",
                "DELETE FROM batch.workflow_node WHERE tenant_id = ?",
                "DELETE FROM batch.workflow_definition WHERE tenant_id = ?",
                "DELETE FROM batch.job_monitoring_policy WHERE tenant_id = ?",
                "DELETE FROM batch.job_definition_version WHERE tenant_id = ?",
                "DELETE FROM batch.job_dependency WHERE tenant_id = ?",
                "DELETE FROM batch.job_definition WHERE tenant_id = ?",
                "DELETE FROM batch.config_cache_invalidation_outbox WHERE tenant_id = ?",
                "DELETE FROM batch.business_calendar WHERE tenant_id = ?",
                "DELETE FROM batch.tenant WHERE tenant_id = ?");
        for (String deleteSql : tenantScopedDeletes) {
            jdbcTemplate.update(deleteSql, tenantId);
        }
    }

    @Test
    @DisplayName("普通更新省略 enabled 不绑定 NULL：顺序更新保持启用，并发停用提交后更新仍保留停用且 bizType/dagEnabled 与快照一致")
    void shouldPreserveEnabledAndPersistExecutionFields_whenUpdateOmitsEnabledUnderConcurrentToggle() throws Exception {
        Long jobId = createJob();

        // 1. 顺序更新：省略 enabled，仅改 bizType -> v2，持久值保持 enabled=true（未绑定 NULL，无 SQLSTATE 23502）
        JobDefinitionUpdateRequest bizTypeUpdate = updateRequest(1);
        bizTypeUpdate.setBizType("RECONCILE");
        ConsoleJobDefinitionResponse afterBizType = jobService.update(jobId, bizTypeUpdate);
        assertThat(afterBizType.version()).isEqualTo(2);
        assertThat(afterBizType.bizType()).isEqualTo("RECONCILE");
        assertThat(afterBizType.enabled()).isTrue();
        assertPersistedRow(jobId, true, 2L, "RECONCILE", false);

        // 2. 交错：事务 B 停用并持锁；事务 A 省略 enabled 改 dagEnabled，阻塞后在 B 提交后完成 -> v3 且保持停用
        JobDefinitionUpdateRequest dagUpdate = updateRequest(2);
        dagUpdate.setDagEnabled(true);
        dagUpdate.setChangeReason("开启 DAG 编排");
        ConsoleJobDefinitionResponse afterDag =
                runBlockedByUncommittedToggle(jobId, () -> jobService.update(jobId, dagUpdate));

        assertThat(afterDag.version()).isEqualTo(3);
        assertThat(afterDag.enabled()).isFalse();
        assertThat(afterDag.bizType()).isEqualTo("RECONCILE");
        assertThat(afterDag.dagEnabled()).isTrue();
        assertPersistedRow(jobId, false, 3L, "RECONCILE", true);

        ConsoleJobDefinitionResponse detail = jobService.detail(jobId, tenantId);
        assertThat(detail.enabled()).isFalse();
        assertThat(detail.version()).isEqualTo(3);
        assertThat(detail.bizType()).isEqualTo("RECONCILE");
        assertThat(detail.dagEnabled()).isTrue();

        JobDefinitionVersionDetailResponse v2 = jobService.getVersion(jobId, tenantId, 2);
        assertThat(v2.changeType()).isEqualTo("UPDATE");
        assertThat(v2.bizType()).isEqualTo("RECONCILE");
        assertThat(v2.dagEnabled()).isFalse();
        JobDefinitionVersionDetailResponse v3 = jobService.getVersion(jobId, tenantId, 3);
        assertThat(v3.changeType()).isEqualTo("UPDATE");
        assertThat(v3.changeReason()).isEqualTo("开启 DAG 编排");
        assertThat(v3.current()).isTrue();
        assertThat(v3.bizType()).isEqualTo("RECONCILE");
        assertThat(v3.dagEnabled()).isTrue();
        assertThat(jobService.diffVersions(jobId, tenantId, 1, 3).differences())
                .extracting(JobDefinitionVersionDiffResponse.FieldDiff::field)
                .containsExactlyInAnyOrder("bizType", "dagEnabled");
        assertThat(jobService.listVersions(jobId, tenantId))
                .extracting(JobDefinitionVersionSummaryResponse::version)
                .containsExactly(3, 2, 1);
    }

    @Test
    @DisplayName("并发停用先持锁、回滚到 v1 被阻塞后提交：生成 v3 且不重新启用，快照与回读与 v1 执行配置一致")
    void shouldKeepDisabled_whenRollbackCommitsAfterConcurrentToggle() throws Exception {
        Long jobId = createJob();
        promoteToVersionTwo(jobId);
        String v1Hash = configHashOf(jobId, 1);

        JobDefinitionVersionDetailResponse rolledBack =
                runBlockedByUncommittedToggle(jobId, () -> jobService.rollbackToVersion(jobId, 1, rollbackRequest()));

        assertRolledBackToV1(jobId, rolledBack, v1Hash, false);
    }

    @Test
    @DisplayName("回滚先持锁、并发停用被阻塞后提交：最终停用生效，回滚生成的 v3 快照保持 v1 执行配置")
    void shouldApplyToggle_whenToggleCommitsAfterConcurrentRollback() throws Exception {
        Long jobId = createJob();
        promoteToVersionTwo(jobId);
        String v1Hash = configHashOf(jobId, 1);

        JobDefinitionVersionDetailResponse rolledBack =
                runBlockedByUncommittedRollback(jobId, () -> jobService.toggle(jobId, tenantId, false));
        assertRolledBackToV1(jobId, rolledBack, v1Hash, false);
    }

    @Test
    @DisplayName("同一预期版本的两次回滚竞争时仅生成一个新版本，后提交方收到版本冲突")
    void shouldAppendOnlyOneVersion_whenConcurrentRollbacksUseSameVersion() throws Exception {
        Long jobId = createJob();
        promoteToVersionTwo(jobId);
        String v1Hash = configHashOf(jobId, 1);
        JobDefinitionVersionDetailResponse rolledBack = runBlockedByUncommittedRollback(jobId, () -> {
            BizException conflict = org.junit.jupiter.api.Assertions.assertThrows(
                    BizException.class, () -> jobService.rollbackToVersion(jobId, 1, rollbackRequest()));
            assertThat(conflict.getCode()).isEqualTo(ResultCode.CONFLICT);
        });
        assertRolledBackToV1(jobId, rolledBack, v1Hash, true);
    }

    private JobDefinitionVersionDetailResponse runBlockedByUncommittedRollback(Long jobId, Runnable contender)
            throws Exception {
        CompletableFuture<Integer> rollbackPid = new CompletableFuture<>();
        CountDownLatch releaseRollback = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<JobDefinitionVersionDetailResponse> rollbackFuture = pool.submit(() -> {
                bindAdminRequestContext();
                try {
                    return requiresNewTx.execute(status -> {
                        JobDefinitionVersionDetailResponse response =
                                jobService.rollbackToVersion(jobId, 1, rollbackRequest());
                        rollbackPid.complete(currentBackendPid());
                        awaitLatch(releaseRollback);
                        return response;
                    });
                } catch (Throwable ex) {
                    rollbackPid.completeExceptionally(ex);
                    throw ex;
                } finally {
                    clearRequestContext();
                }
            });
            int blockerPid = rollbackPid.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

            Future<?> contenderFuture = pool.submit(() -> {
                bindAdminRequestContext();
                try {
                    contender.run();
                } finally {
                    clearRequestContext();
                }
            });
            awaitBlockedBy(blockerPid);
            releaseRollback.countDown();

            JobDefinitionVersionDetailResponse rolledBack = rollbackFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
            contenderFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
            return rolledBack;
        } finally {
            releaseRollback.countDown();
        }
    }

    /** 事务 B 停用作业并持有行锁；在 A 被该锁阻塞后放行 B 提交，返回 A 的结果。 */
    private <T> T runBlockedByUncommittedToggle(Long jobId, Supplier<T> contender) throws Exception {
        CompletableFuture<Integer> togglePid = new CompletableFuture<>();
        CountDownLatch releaseToggle = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> toggleFuture = pool.submit(() -> {
                bindAdminRequestContext();
                try {
                    requiresNewTx.executeWithoutResult(status -> {
                        jobService.toggle(jobId, tenantId, false);
                        togglePid.complete(currentBackendPid());
                        awaitLatch(releaseToggle);
                    });
                } catch (Throwable ex) {
                    togglePid.completeExceptionally(ex);
                    throw ex;
                } finally {
                    clearRequestContext();
                }
            });
            int blockerPid = togglePid.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);

            Future<T> contenderFuture = pool.submit(() -> {
                bindAdminRequestContext();
                try {
                    return contender.get();
                } finally {
                    clearRequestContext();
                }
            });
            awaitBlockedBy(blockerPid);
            releaseToggle.countDown();

            toggleFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
            return contenderFuture.get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            releaseToggle.countDown();
        }
    }

    private void assertRolledBackToV1(
            Long jobId, JobDefinitionVersionDetailResponse rolledBack, String v1Hash, boolean expectedEnabled) {
        assertThat(rolledBack.version()).isEqualTo(3);
        assertThat(rolledBack.changeType()).isEqualTo("ROLLBACK");
        assertThat(rolledBack.sourceVersion()).isEqualTo(1);
        assertThat(rolledBack.configHash()).isEqualTo(v1Hash);
        assertThat(rolledBack.timeoutSeconds()).isEqualTo(600);
        assertThat(rolledBack.bizType()).isEqualTo("SETTLEMENT");
        assertThat(rolledBack.dagEnabled()).isFalse();

        assertPersistedRow(jobId, expectedEnabled, 3L, "SETTLEMENT", false);
        String selectTimeoutSql = "SELECT timeout_seconds FROM batch.job_definition WHERE tenant_id = ? AND id = ?";
        Integer persistedTimeout = jdbcTemplate.queryForObject(selectTimeoutSql, Integer.class, tenantId, jobId);
        assertThat(persistedTimeout).isEqualTo(600);

        ConsoleJobDefinitionResponse detail = jobService.detail(jobId, tenantId);
        assertThat(detail.enabled()).isEqualTo(expectedEnabled);
        assertThat(detail.version()).isEqualTo(3);
        assertThat(detail.timeoutSeconds()).isEqualTo(600);
        assertThat(detail.bizType()).isEqualTo("SETTLEMENT");
        assertThat(detail.dagEnabled()).isFalse();

        JobDefinitionVersionDetailResponse v3 = jobService.getVersion(jobId, tenantId, 3);
        assertThat(v3.current()).isTrue();
        assertThat(v3.configHash()).isEqualTo(v1Hash);
        assertThat(jobService.diffVersions(jobId, tenantId, 1, 3).identical()).isTrue();
        assertThat(jobService.listVersions(jobId, tenantId))
                .extracting(JobDefinitionVersionSummaryResponse::version)
                .containsExactly(3, 2, 1);
    }

    private void assertPersistedRow(
            Long jobId, boolean expectedEnabled, long expectedVersion, String expectedBizType, boolean expectedDag) {
        String selectRowSql = """
                SELECT enabled, version, biz_type, dag_enabled
                FROM batch.job_definition
                WHERE tenant_id = ? AND id = ?
                """;
        Map<String, Object> row = jdbcTemplate.queryForMap(selectRowSql, tenantId, jobId);
        long persistedVersion = ((Number) row.get("version")).longValue();
        assertThat(persistedVersion).isEqualTo(expectedVersion);
        assertThat(row)
                .containsEntry("enabled", expectedEnabled)
                .containsEntry("biz_type", expectedBizType)
                .containsEntry("dag_enabled", expectedDag);
    }

    private Long createJob() {
        JobDefinitionCreateRequest createReq = new JobDefinitionCreateRequest();
        createReq.setTenantId(tenantId);
        createReq.setJobCode(jobCode);
        createReq.setJobName("并发版本测试作业");
        createReq.setJobType("GENERAL");
        createReq.setBizType("SETTLEMENT");
        createReq.setScheduleType("MANUAL");
        createReq.setTriggerMode("MANUAL");
        createReq.setTimeoutSeconds(600);
        createReq.setRetryPolicy("FIXED");
        createReq.setRetryMaxCount(1);
        createReq.setDagEnabled(false);
        createReq.setEnabled(true);
        ConsoleJobDefinitionResponse created = jobService.create(createReq);
        assertThat(created.version()).isEqualTo(1);
        assertThat(created.enabled()).isTrue();
        return created.id();
    }

    /** v2 同时改变超时、bizType 与 dagEnabled，使回滚到 v1 需要恢复全部三项执行配置。 */
    private void promoteToVersionTwo(Long jobId) {
        JobDefinitionUpdateRequest coreUpdate = updateRequest(1);
        coreUpdate.setTimeoutSeconds(1800);
        coreUpdate.setBizType("RECONCILE");
        coreUpdate.setDagEnabled(true);
        ConsoleJobDefinitionResponse afterCoreUpdate = jobService.update(jobId, coreUpdate);
        assertThat(afterCoreUpdate.version()).isEqualTo(2);
        assertThat(afterCoreUpdate.enabled()).isTrue();
        assertPersistedRow(jobId, true, 2L, "RECONCILE", true);
    }

    private JobDefinitionUpdateRequest updateRequest(int expectedVersion) {
        JobDefinitionUpdateRequest request = new JobDefinitionUpdateRequest();
        request.setTenantId(tenantId);
        request.setExpectedVersion(expectedVersion);
        return request;
    }

    private JobDefinitionRollbackRequest rollbackRequest() {
        JobDefinitionRollbackRequest request = new JobDefinitionRollbackRequest();
        request.setTenantId(tenantId);
        request.setExpectedVersion(2);
        request.setReason("并发操作期间回滚到 v1");
        return request;
    }

    private String configHashOf(Long jobId, int version) {
        return jobService.getVersion(jobId, tenantId, version).configHash();
    }

    private int currentBackendPid() {
        String selectBackendPidSql = "SELECT pg_backend_pid()";
        Integer pid = jdbcTemplate.queryForObject(selectBackendPidSql, Integer.class);
        assertThat(pid).isNotNull();
        return pid;
    }

    private void awaitBlockedBy(int blockerPid) {
        final String sql = "SELECT count(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))";
        await("contending transaction did not block on the job_definition row lock")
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

    private static void authenticateAsAdmin() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "admin", "N/A", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    private static void bindAdminRequestContext() {
        authenticateAsAdmin();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
    }

    private static void clearRequestContext() {
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
    }
}
