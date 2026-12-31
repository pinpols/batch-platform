package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import io.github.pinpols.batch.common.config.BatchTimezoneProperties;
import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.mapper.ReplayOperationPreviewTokenMapper;
import io.github.pinpols.batch.orchestrator.mapper.TenantDirectoryMapper;

@DisplayName("重放操作预览凭证周期清理调度器：停机跳过、逐租户 RLS 上下文与异常隔离")
class ReplayOperationPreviewTokenCleanupSchedulerTest {

    private static final Instant NOW = Instant.parse("2026-12-31T02:00:00Z");

    private TenantDirectoryMapper tenantDirectoryMapper;
    private ReplayOperationPreviewTokenMapper previewTokenMapper;
    private OrchestratorGracefulShutdown gracefulShutdown;
    private ReplayOperationPreviewTokenCleanupScheduler scheduler;

    @BeforeEach
    void setUp() {
        tenantDirectoryMapper = mock(TenantDirectoryMapper.class);
        previewTokenMapper = mock(ReplayOperationPreviewTokenMapper.class);
        gracefulShutdown = mock(OrchestratorGracefulShutdown.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(inv -> new SimpleTransactionStatus());

        BatchTimezoneProvider timezoneProvider = new BatchTimezoneProvider(new BatchTimezoneProperties());
        BatchDateTimeSupport dateTimeSupport =
                new BatchDateTimeSupport(Clock.fixed(NOW, ZoneOffset.UTC), timezoneProvider);

        scheduler = new ReplayOperationPreviewTokenCleanupScheduler(
                tenantDirectoryMapper, previewTokenMapper, gracefulShutdown, dateTimeSupport, transactionManager);
    }

    @Test
    @DisplayName("优雅停机排空期间直接跳过，不查询租户目录或删除凭证")
    void shouldSkipCleanupWhenDraining() {
        when(gracefulShutdown.isDraining()).thenReturn(true);

        int deleted = scheduler.cleanupExpiredTokens(NOW);

        assertThat(deleted).isZero();
        verifyNoInteractions(tenantDirectoryMapper, previewTokenMapper);
    }

    @Test
    @DisplayName("按租户先设置 RLS 上下文再有界删除过期及超期已消费凭证并汇总计数")
    void shouldCleanEachTenantInsideRlsContextAndSumDeletedCount() {
        when(gracefulShutdown.isDraining()).thenReturn(false);
        when(tenantDirectoryMapper.selectAllTenantIds()).thenReturn(List.of("t1", " ", "t2"));
        Instant expectedConsumedBefore = NOW.minus(Duration.ofHours(24));
        when(previewTokenMapper.deleteExpired(
                        "t1",
                        NOW,
                        expectedConsumedBefore,
                        ReplayOperationPreviewTokenCleanupScheduler.CLEANUP_BATCH_LIMIT))
                .thenReturn(3);
        when(previewTokenMapper.deleteExpired(
                        "t2",
                        NOW,
                        expectedConsumedBefore,
                        ReplayOperationPreviewTokenCleanupScheduler.CLEANUP_BATCH_LIMIT))
                .thenReturn(5);

        int deleted = scheduler.cleanupExpiredTokens(NOW);

        assertThat(deleted).isEqualTo(8);
        InOrder order = inOrder(previewTokenMapper);
        order.verify(previewTokenMapper).setTenantContext("t1");
        order.verify(previewTokenMapper)
                .deleteExpired(
                        "t1",
                        NOW,
                        expectedConsumedBefore,
                        ReplayOperationPreviewTokenCleanupScheduler.CLEANUP_BATCH_LIMIT);
        order.verify(previewTokenMapper).setTenantContext("t2");
        order.verify(previewTokenMapper)
                .deleteExpired(
                        "t2",
                        NOW,
                        expectedConsumedBefore,
                        ReplayOperationPreviewTokenCleanupScheduler.CLEANUP_BATCH_LIMIT);
    }

    @Test
    @DisplayName("单个租户清理异常不影响后续租户继续清理")
    void shouldIsolateTenantFailureAndContinueRemainingTenants() {
        when(gracefulShutdown.isDraining()).thenReturn(false);
        when(tenantDirectoryMapper.selectAllTenantIds()).thenReturn(List.of("t-fail", "t-ok"));
        Instant expectedConsumedBefore = NOW.minus(Duration.ofHours(24));
        when(previewTokenMapper.deleteExpired(eq("t-fail"), any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("simulated db error"));
        when(previewTokenMapper.deleteExpired(
                        "t-ok",
                        NOW,
                        expectedConsumedBefore,
                        ReplayOperationPreviewTokenCleanupScheduler.CLEANUP_BATCH_LIMIT))
                .thenReturn(2);

        scheduler.scheduledCleanup();

        verify(previewTokenMapper).setTenantContext("t-fail");
        verify(previewTokenMapper).setTenantContext("t-ok");
        verify(previewTokenMapper)
                .deleteExpired(
                        "t-ok",
                        NOW,
                        expectedConsumedBefore,
                        ReplayOperationPreviewTokenCleanupScheduler.CLEANUP_BATCH_LIMIT);
    }
}
