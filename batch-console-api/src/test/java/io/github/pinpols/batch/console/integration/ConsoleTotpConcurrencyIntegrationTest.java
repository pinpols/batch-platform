package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.BatchConsoleApiApplication;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTotpResponses;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleTotpMapper;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTotpService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsolePasswordHasher;
import io.github.pinpols.batch.console.domain.rbac.support.TotpCodec;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * TOTP 绑定、恢复码重生成与关闭在真实 PostgreSQL 双事务并发交错下的不变量回归（P1-04、P1-09）。
 */
@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@TestPropertySource(properties = "batch.console.security.auth-capabilities.totp-enabled=true")
@DisplayName("TOTP 并发持久化守护: 绑定条件更新与恢复码重生成/关闭行锁互斥")
class ConsoleTotpConcurrencyIntegrationTest extends AbstractIntegrationTest {

    private static final String TEST_PASSWORD = "StrongPassword#2026!";

    private final ConsoleTotpService totpService;
    private final ConsoleTotpMapper totpMapper;
    private final ConsolePasswordHasher passwordHasher;
    private final JdbcTemplate jdbcTemplate;
    private final PlatformTransactionManager transactionManager;

    @Autowired
    ConsoleTotpConcurrencyIntegrationTest(
            ConsoleTotpService totpService,
            ConsoleTotpMapper totpMapper,
            ConsolePasswordHasher passwordHasher,
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager) {
        this.totpService = totpService;
        this.totpMapper = totpMapper;
        this.passwordHasher = passwordHasher;
        this.jdbcTemplate = jdbcTemplate;
        this.transactionManager = transactionManager;
    }

    @Test
    @DisplayName("P1-04: 已确认启用后迟到 upsert 返回 0 行不覆盖已启用绑定，旧待绑定确认不签发恢复码")
    void shouldGuardEnrollmentAndActivationAgainstConcurrentOverwrite() {
        String tenantId = "t-totp-p104-" + UUID.randomUUID();
        String username = "totp_p104_" + UUID.randomUUID().toString().replace("-", "");
        long accountId = insertAccount(tenantId, username);

        // 发起绑定 A 并读取密文
        ConsoleTotpResponses.Setup setupA = totpService.beginEnrollment(username);
        String encryptedA =
                totpMapper.findByAccount(tenantId, accountId).orElseThrow().getSecretEncrypted();

        // 另一窗口重新发起绑定 B，覆盖未启用记录
        ConsoleTotpResponses.Setup setupB = totpService.beginEnrollment(username);
        assertThat(setupB.secret()).isNotEqualTo(setupA.secret());

        // 用旧密文 A 尝试条件激活必须命中 0 行
        int staleActivated = totpMapper.activateTotp(tenantId, accountId, encryptedA, 100L);
        assertThat(staleActivated).isEqualTo(0);
        assertThat(totpMapper.countUnusedRecoveryCodes(tenantId, accountId)).isZero();

        // 确认绑定 B 成功启用
        String codeB = TotpCodec.generateCodeAt(setupB.secret(), Instant.now());
        ConsoleTotpResponses.RecoveryCodes enrolled = totpService.confirmEnrollment(username, codeB);
        assertThat(enrolled.enabled()).isTrue();
        assertThat(enrolled.recoveryCodes()).hasSize(10);

        // 迟到的 upsertPendingSecret 命中 0 行，不得把已启用绑定覆写回未启用
        int lateUpsert = totpMapper.upsertPendingSecret(tenantId, accountId, "late-secret-cipher");
        assertThat(lateUpsert).isEqualTo(0);
        assertThat(totpMapper.findByAccount(tenantId, accountId).orElseThrow().isEnabled())
                .isTrue();
    }

    @Test
    @DisplayName("P1-09: 双事务并发重新生成恢复码严格串行，最终仅保留最新一批 10 条且旧批次不可用")
    void shouldSerializeConcurrentRecoveryCodeRegeneration() throws Exception {
        String tenantId = "t-totp-regen-" + UUID.randomUUID();
        String username = "totp_regen_" + UUID.randomUUID().toString().replace("-", "");
        long accountId = insertAccount(tenantId, username);
        ConsoleTotpResponses.Setup setup = totpService.beginEnrollment(username);
        String code = TotpCodec.generateCodeAt(setup.secret(), Instant.now());
        ConsoleTotpResponses.RecoveryCodes initial = totpService.confirmEnrollment(username, code);
        assertThat(totpMapper.countUnusedRecoveryCodes(tenantId, accountId)).isEqualTo(10);

        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        txTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        CountDownLatch tx1Locked = new CountDownLatch(1);
        CountDownLatch releaseTx1 = new CountDownLatch(1);
        AtomicInteger tx1Pid = new AtomicInteger();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<List<String>> first = pool.submit(() -> txTemplate.execute(status -> {
                totpMapper.findByAccountForUpdate(tenantId, accountId).orElseThrow();
                tx1Pid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                tx1Locked.countDown();
                try {
                    assertThat(releaseTx1.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return totpService
                        .regenerateRecoveryCodes(username, TEST_PASSWORD)
                        .recoveryCodes();
            }));

            assertThat(tx1Locked.await(5, TimeUnit.SECONDS)).isTrue();

            Future<List<String>> second = pool.submit(() ->
                    totpService.regenerateRecoveryCodes(username, TEST_PASSWORD).recoveryCodes());

            awaitBlockedBy(tx1Pid.get());
            releaseTx1.countDown();

            List<String> batch1 = first.get(10, TimeUnit.SECONDS);
            List<String> batch2 = second.get(10, TimeUnit.SECONDS);
            assertThat(batch1).hasSize(10);
            assertThat(batch2).hasSize(10);

            // 最终数据库只能有最新一批 10 条未使用恢复码（修复前会残留 20 条）
            assertThat(totpMapper.countUnusedRecoveryCodes(tenantId, accountId)).isEqualTo(10);

            // 初始批次和事务 1 批次均应已失效，事务 2 批次可正常核销
            assertThatThrownBy(() -> totpService.verifyFactorForLogin(
                            username, initial.recoveryCodes().getFirst()))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(ResultCode.UNAUTHORIZED);
            assertThatThrownBy(() -> totpService.verifyFactorForLogin(username, batch1.getFirst()))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(ResultCode.UNAUTHORIZED);
            totpService.verifyFactorForLogin(username, batch2.getFirst());
            assertThat(totpMapper.countUnusedRecoveryCodes(tenantId, accountId)).isEqualTo(9);
        }
    }

    @Test
    @DisplayName("P1-09: 关闭 TOTP 与重新生成恢复码并发交错时，关闭提交后恢复码必须清零且重生成报冲突")
    void shouldLeaveZeroRecoveryCodesWhenDisableWinsRaceAgainstRegenerate() throws Exception {
        String tenantId = "t-totp-dis-" + UUID.randomUUID();
        String username = "totp_dis_" + UUID.randomUUID().toString().replace("-", "");
        long accountId = insertAccount(tenantId, username);
        ConsoleTotpResponses.Setup setup = totpService.beginEnrollment(username);
        String enrollCode = TotpCodec.generateCodeAt(setup.secret(), Instant.now());
        ConsoleTotpResponses.RecoveryCodes initial = totpService.confirmEnrollment(username, enrollCode);

        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        txTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        CountDownLatch disableLocked = new CountDownLatch(1);
        CountDownLatch releaseDisable = new CountDownLatch(1);
        AtomicInteger disablePid = new AtomicInteger();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<ConsoleTotpResponses.DisableResult> disableFuture = pool.submit(() -> txTemplate.execute(status -> {
                totpMapper.findByAccountForUpdate(tenantId, accountId).orElseThrow();
                disablePid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                disableLocked.countDown();
                try {
                    assertThat(releaseDisable.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                // 使用恢复码完成关闭，避免与刚激活时间步相同触发时间步重放
                return totpService.disable(
                        username, TEST_PASSWORD, initial.recoveryCodes().getFirst());
            }));

            assertThat(disableLocked.await(5, TimeUnit.SECONDS)).isTrue();

            Future<Throwable> regenFailure = pool.submit(() -> {
                try {
                    totpService.regenerateRecoveryCodes(username, TEST_PASSWORD);
                    return null;
                } catch (Throwable ex) {
                    return ex;
                }
            });

            awaitBlockedBy(disablePid.get());
            releaseDisable.countDown();

            ConsoleTotpResponses.DisableResult disableResult = disableFuture.get(10, TimeUnit.SECONDS);
            assertThat(disableResult.disabled()).isTrue();

            Throwable regenError = regenFailure.get(10, TimeUnit.SECONDS);
            assertThat(regenError)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(ResultCode.STATE_CONFLICT);

            // 修复前会出现绑定 0 条但恢复码残留 10 条；加行锁后必须双双归零
            assertThat(totpMapper.findByAccount(tenantId, accountId)).isEmpty();
            assertThat(totpMapper.countUnusedRecoveryCodes(tenantId, accountId)).isZero();
        }
    }

    private void awaitBlockedBy(int blockerPid) {
        final String sql = "SELECT count(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))";
        await("second transaction did not block on FOR UPDATE row lock")
                .atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(10))
                .until(() -> {
                    Integer waiters = jdbcTemplate.queryForObject(sql, Integer.class, blockerPid);
                    return waiters != null && waiters > 0;
                });
    }

    private long insertAccount(String tenantId, String username) {
        String sql = """
        INSERT INTO batch.console_user_account
          (tenant_id, username, display_name, password_hash, authorities_csv, enabled)
        VALUES (?, ?, ?, ?, 'ROLE_TENANT_USER', TRUE)
        RETURNING id
        """;
        Long id = jdbcTemplate.queryForObject(
                sql, Long.class, tenantId, username, username, passwordHasher.encode(TEST_PASSWORD));
        assertThat(id).isNotNull();
        return id;
    }
}
