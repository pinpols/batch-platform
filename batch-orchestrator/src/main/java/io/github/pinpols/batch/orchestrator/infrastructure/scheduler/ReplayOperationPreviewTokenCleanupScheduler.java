package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.mapper.ReplayOperationPreviewTokenMapper;
import io.github.pinpols.batch.orchestrator.mapper.TenantDirectoryMapper;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * 重放操作一次性预览凭证（{@code batch.replay_operation_preview_token}）低峰周期清理调度器。
 *
 * <p>默认每 1 小时触发一次，逐租户在强制 RLS 事务内有界删除已过期未消费（{@code expires_at <= now}）或已消费超过保留期
 * （默认 24 小时，保留短时幂等重试窗口）的预览凭证。ShedLock 锁名 {@code replay_operation_preview_token_cleanup}，
 * 最长持锁 5 分钟，最短持锁 30 秒。Orchestrator 优雅停机时跳过执行。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReplayOperationPreviewTokenCleanupScheduler {

    static final Duration CONSUMED_PREVIEW_RETENTION = Duration.ofHours(24);
    static final int CLEANUP_BATCH_LIMIT = 500;

    private final TenantDirectoryMapper tenantDirectoryMapper;
    private final ReplayOperationPreviewTokenMapper previewTokenMapper;
    private final OrchestratorGracefulShutdown gracefulShutdown;
    private final BatchDateTimeSupport dateTimeSupport;
    private final PlatformTransactionManager transactionManager;

    @Scheduled(fixedDelayString = "${batch.replay-operation.preview-token-cleanup-interval-millis:3600000}")
    @SchedulerLock(name = "replay_operation_preview_token_cleanup", lockAtMostFor = "PT5M", lockAtLeastFor = "PT30S")
    public void scheduledCleanup() {
        cleanupExpiredTokens(dateTimeSupport.nowInstant());
    }

    /** 按租户有界清理过期重放操作预览凭证，返回本轮累计删除行数。 */
    public int cleanupExpiredTokens(Instant now) {
        if (gracefulShutdown.isDraining()) {
            return 0;
        }
        List<String> tenantIds = tenantDirectoryMapper.selectAllTenantIds();
        if (EmptyValues.isEmpty(tenantIds)) {
            return 0;
        }
        Instant consumedBefore = now.minus(CONSUMED_PREVIEW_RETENTION);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        int totalDeleted = 0;
        for (String tenantId : tenantIds) {
            if (!EmptyValues.hasText(tenantId)) {
                continue;
            }
            try {
                Integer deleted = RlsTenantContextHolder.runWithTenant(
                        tenantId,
                        () -> tx.execute(status -> {
                            previewTokenMapper.setTenantContext(tenantId);
                            return previewTokenMapper.deleteExpired(tenantId, now, consumedBefore, CLEANUP_BATCH_LIMIT);
                        }));
                if (deleted != null && deleted > 0) {
                    totalDeleted += deleted;
                }
            } catch (RuntimeException failure) {
                log.warn("replay_operation_preview_token cleanup failed for tenant={}", tenantId, failure);
            }
        }
        if (totalDeleted > 0) {
            log.info("replay_operation_preview_token cleanup completed: deleted={}, at={}", totalDeleted, now);
        }
        return totalDeleted;
    }
}
