package io.github.pinpols.batch.console.domain.observability.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.ops.ConsoleOpsSummaryPort;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;

@DisplayName("ConsoleOpsSummaryRealtimeStream：等待期合并与执行期变脏自动补刷（DS-0102-G）")
class ConsoleOpsSummaryRealtimeStreamConcurrencyTest {

    @Test
    @DisplayName("DS-0102-G：首次刷新执行期间收到同租户变更时，结束后自动补刷并送达最终值")
    void shouldTriggerFollowUpRefreshWhenMutationArrivesDuringInFlightSummaryLoad() throws Exception {
        ConsoleOpsSummaryPort summaryPort = mock(ConsoleOpsSummaryPort.class);
        ConsoleRealtimeEventHub hub = mock(ConsoleRealtimeEventHub.class);
        RealtimeEventBus bus = mock(RealtimeEventBus.class);
        ConsoleRealtimeCursorFactory cursorFactory = mock(ConsoleRealtimeCursorFactory.class);
        TenantIdResolver tenantGuard = mock(TenantIdResolver.class);
        BatchDateTimeSupport dateTimeSupport = mock(BatchDateTimeSupport.class);

        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        AtomicInteger cursorSeq = new AtomicInteger();
        when(cursorFactory.nextCursor()).thenAnswer(inv -> "c-" + cursorSeq.incrementAndGet());
        when(dateTimeSupport.nowInstant()).thenReturn(Instant.now());

        AtomicInteger currentPending = new AtomicInteger(1);
        CountDownLatch enteredFirstLoad = new CountDownLatch(1);
        CountDownLatch releaseFirstLoad = new CountDownLatch(1);
        AtomicInteger loadCount = new AtomicInteger();

        when(summaryPort.summary("ta")).thenAnswer(inv -> {
            int call = loadCount.incrementAndGet();
            int snapshotValue = currentPending.get();
            if (call == 1) {
                enteredFirstLoad.countDown();
                releaseFirstLoad.await(5, TimeUnit.SECONDS);
            }
            return summaryWithPendingApprovals(snapshotValue);
        });

        List<Integer> emittedPendingCounts = new CopyOnWriteArrayList<>();
        doAnswer(inv -> {
                    ConsoleSseEvent evt = inv.getArgument(0);
                    ConsoleOpsSummaryResponse payload = (ConsoleOpsSummaryResponse) evt.data();
                    emittedPendingCounts.add((int) payload.pendingApprovals());
                    return null;
                })
                .when(hub)
                .publish(any(ConsoleSseEvent.class));

        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ds0102g-");
        scheduler.initialize();

        ConsoleOpsSummaryRealtimeStream stream = new ConsoleOpsSummaryRealtimeStream(
                summaryPort, hub, bus, cursorFactory, tenantGuard, dateTimeSupport, scheduler);
        try {
            stream.publishRefresh("ta");
            assertThat(enteredFirstLoad.await(3, TimeUnit.SECONDS)).isTrue();

            // 首次查询正在执行中：业务值变为 2 并触发同租户刷新
            currentPending.set(2);
            stream.publishRefresh("ta");
            releaseFirstLoad.countDown();

            // 无需第三次触发，补刷自动送达最终值 2
            await().atMost(Duration.ofSeconds(3))
                    .untilAsserted(() -> assertThat(emittedPendingCounts).containsExactly(1, 2));
        } finally {
            stream.shutdown();
            scheduler.shutdown();
        }
    }

    @Test
    @DisplayName("DS-0102-G：等待期内多次同租户触发合并为一次读取，跨租户互不影响")
    void shouldCoalesceQueuedRefreshesPerTenantAndIsolateDifferentTenants() {
        ConsoleOpsSummaryPort summaryPort = mock(ConsoleOpsSummaryPort.class);
        ConsoleRealtimeEventHub hub = mock(ConsoleRealtimeEventHub.class);
        RealtimeEventBus bus = mock(RealtimeEventBus.class);
        ConsoleRealtimeCursorFactory cursorFactory = mock(ConsoleRealtimeCursorFactory.class);
        TenantIdResolver tenantGuard = mock(TenantIdResolver.class);
        BatchDateTimeSupport dateTimeSupport = mock(BatchDateTimeSupport.class);

        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        when(tenantGuard.resolveTenant("tb")).thenReturn("tb");
        when(cursorFactory.nextCursor()).thenReturn("c-1", "c-2", "c-3");
        when(dateTimeSupport.nowInstant()).thenReturn(Instant.now());
        when(summaryPort.summary("ta")).thenReturn(summaryWithPendingApprovals(3));
        when(summaryPort.summary("tb")).thenReturn(summaryWithPendingApprovals(5));

        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("ds0102g-coalesce-");
        scheduler.initialize();

        ConsoleOpsSummaryRealtimeStream stream = new ConsoleOpsSummaryRealtimeStream(
                summaryPort, hub, bus, cursorFactory, tenantGuard, dateTimeSupport, scheduler);
        try {
            stream.publishRefresh("ta");
            stream.publishRefresh("ta");
            stream.publishRefresh("ta");
            stream.publishRefresh("tb");

            await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> {
                verify(summaryPort, times(1)).summary("ta");
                verify(summaryPort, times(1)).summary("tb");
            });
        } finally {
            stream.shutdown();
            scheduler.shutdown();
        }
    }

    private static ConsoleOpsSummaryResponse summaryWithPendingApprovals(int pendingApprovals) {
        return ConsoleOpsSummaryResponse.builder()
                .tenantId("ta")
                .pendingApprovals(pendingApprovals)
                .build();
    }
}
