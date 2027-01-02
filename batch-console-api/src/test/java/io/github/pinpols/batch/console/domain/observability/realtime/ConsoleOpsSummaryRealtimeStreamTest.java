package io.github.pinpols.batch.console.domain.observability.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.github.pinpols.batch.common.config.BatchTimezoneProperties;
import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.ops.ConsoleOpsSummaryPort;
import io.github.pinpols.batch.console.config.ConsoleRealtimeProperties;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.infrastructure.realtime.ConsoleRealtimeRedisPublisher;
import io.github.pinpols.batch.console.infrastructure.realtime.InMemoryRealtimeReplayStore;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

// LENIENT:setUp 共享 stub(tenantGuard / cursorFactory / realtimeEventHub.subscribe)
// 被部分用例不触发,符合 docs/agent-baseline.md §测试约定豁免场景。
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("运维概览实时流: 订阅的首帧策略与重复刷新节流")
class ConsoleOpsSummaryRealtimeStreamTest {

    @Mock
    private ConsoleOpsSummaryPort opsApplicationService;

    @Mock
    private ConsoleRealtimeEventHub realtimeEventHub;

    @Mock
    private ConsoleRealtimeRedisPublisher redisPublisher;

    @Mock
    private ConsoleRealtimeCursorFactory cursorFactory;

    @Mock
    private ConsoleTenantGuard tenantGuard;

    private ConsoleOpsSummaryRealtimeStream stream;
    private ThreadPoolTaskScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("console-realtime-test-");
        scheduler.initialize();
        stream = new ConsoleOpsSummaryRealtimeStream(
                opsApplicationService,
                realtimeEventHub,
                redisPublisher,
                cursorFactory,
                tenantGuard,
                dateTimeSupport(),
                scheduler);
        when(tenantGuard.resolveTenant(anyString())).thenAnswer(invocation -> invocation.getArgument(0));
        when(cursorFactory.nextCursor()).thenReturn("cursor-1");
        when(realtimeEventHub.subscribeAllEvents(anyString(), anyString(), isNull()))
                .thenReturn(new SseEmitter());
    }

    @AfterEach
    void tearDown() {
        try {
            if (stream != null) {
                stream.shutdown();
            }
        } finally {
            if (scheduler != null) {
                scheduler.shutdown();
            }
        }
    }

    private static BatchDateTimeSupport dateTimeSupport() {
        return new BatchDateTimeSupport(Clock.systemUTC(), new BatchTimezoneProvider(new BatchTimezoneProperties()));
    }

    @Test
    @DisplayName("订阅时关闭首帧推送则不查询概览也不发布事件")
    void shouldSkipInitialSnapshotWhenDisabled() {
        SseEmitter emitter = stream.subscribe("t1", null, false);

        assertThat(emitter).isNotNull();
        verify(realtimeEventHub).subscribeAllEvents("t1", "ops-summary", null);
        verify(realtimeEventHub, never()).publish(any());
        verify(opsApplicationService, never()).summary(anyString());
    }

    @Test
    @DisplayName("节流窗口内连续两次刷新请求只查询并发布一次")
    void shouldThrottleRepeatedRefreshRequests() {
        when(opsApplicationService.summary("t1"))
                .thenReturn(ConsoleOpsSummaryResponse.builder()
                        .tenantId("t1")
                        .pendingApprovals(1)
                        .openAlerts(2)
                        .criticalAlerts(3)
                        .runningJobs(4)
                        .failedJobs(5)
                        .slaBreaches(6)
                        .onlineWorkers(7)
                        .drainingWorkers(8)
                        .offlineWorkers(9)
                        .outboxRetryBacklog(10)
                        .outboxDeliveryFailures(11)
                        .build());

        stream.publishRefresh("t1");
        stream.publishRefresh("t1");
        await().atMost(Duration.ofSeconds(3))
                .pollInterval(Duration.ofMillis(25))
                .untilAsserted(() -> {
                    verify(opsApplicationService).summary("t1");
                    verify(realtimeEventHub).publish(any());
                    verify(redisPublisher).publish(any());
                });
    }

    @Test
    @DisplayName("订阅时开启首帧推送会立即查询概览并发布事件")
    void shouldForceInitialSnapshotWhenSubscribed() {
        when(opsApplicationService.summary("t1"))
                .thenReturn(ConsoleOpsSummaryResponse.builder()
                        .tenantId("t1")
                        .pendingApprovals(1)
                        .openAlerts(2)
                        .criticalAlerts(3)
                        .runningJobs(4)
                        .failedJobs(5)
                        .slaBreaches(6)
                        .onlineWorkers(7)
                        .drainingWorkers(8)
                        .offlineWorkers(9)
                        .outboxRetryBacklog(10)
                        .outboxDeliveryFailures(11)
                        .build());

        stream.subscribe("t1", null, true);

        verify(opsApplicationService).summary("t1");
        verify(realtimeEventHub).publish(any());
        verify(redisPublisher).publish(any());
    }

    @Test
    @DisplayName("DS-0102-A：首帧查询或发布失败时幂等撤销订阅，释放共享名额、指标与心跳")
    void shouldCloseSubscriptionAndReleaseCapacityWhenInitialSnapshotFails() {
        ConsoleRealtimeProperties properties = new ConsoleRealtimeProperties();
        properties.setMaxSubscriptions(1);
        ConsoleRealtimeMetrics metrics = new ConsoleRealtimeMetrics(new SimpleMeterRegistry());
        ConsoleRealtimeEventHub realHub = new ConsoleRealtimeEventHub(
                new InMemoryRealtimeReplayStore(properties), metrics, properties, scheduler);
        BatchDateTimeSupport dateTimeSupport =
                new BatchDateTimeSupport(Clock.systemUTC(), new BatchTimezoneProvider(new BatchTimezoneProperties()));
        ConsoleOpsSummaryRealtimeStream realStream = new ConsoleOpsSummaryRealtimeStream(
                opsApplicationService, realHub, redisPublisher, cursorFactory, tenantGuard, dateTimeSupport, scheduler);

        when(opsApplicationService.summary("t1")).thenThrow(new IllegalStateException("summary query failed"));

        assertThatThrownBy(() -> realStream.subscribe("t1", 5_000L, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("summary query failed");
        assertThat(realHub.activeSubscriptionCount()).isZero();

        // 发布总线失败同样必须撤销订阅
        doReturn(ConsoleOpsSummaryResponse.builder().build())
                .when(opsApplicationService)
                .summary("t1");
        doThrow(new IllegalStateException("bus publish failed"))
                .when(redisPublisher)
                .publish(any());

        assertThatThrownBy(() -> realStream.subscribe("t1", 5_000L, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("bus publish failed");
        assertThat(realHub.activeSubscriptionCount()).isZero();

        // 关闭首帧的新订阅立即成功且不触发摘要查询
        SseEmitter emitter = realStream.subscribe("t1", 5_000L, false);
        assertThat(emitter).isNotNull();
        assertThat(realHub.activeSubscriptionCount()).isEqualTo(1);
        realHub.close(emitter);
        assertThat(realHub.activeSubscriptionCount()).isZero();
    }

    @Test
    @DisplayName("DS-0102-G：补刷调度被拒绝时清理旧槽位，后续事件仍可重新排队")
    void shouldCleanStaleSlotWhenRescheduleRejectedSoFutureEventsCanSchedule() {
        List<Runnable> scheduledTasks = new ArrayList<>();
        AtomicInteger scheduleCalls = new AtomicInteger();
        TaskScheduler controlledScheduler = mock(TaskScheduler.class);
        when(controlledScheduler.schedule(any(Runnable.class), any(Instant.class)))
                .thenAnswer(inv -> {
                    int call = scheduleCalls.incrementAndGet();
                    if (call == 2) {
                        throw new RejectedExecutionException("executor saturated");
                    }
                    scheduledTasks.add(inv.getArgument(0));
                    return mock(ScheduledFuture.class);
                });
        BatchDateTimeSupport dateTimeSupport =
                new BatchDateTimeSupport(Clock.systemUTC(), new BatchTimezoneProvider(new BatchTimezoneProperties()));
        ConsoleOpsSummaryRealtimeStream controlledStream = new ConsoleOpsSummaryRealtimeStream(
                opsApplicationService,
                realtimeEventHub,
                redisPublisher,
                cursorFactory,
                tenantGuard,
                dateTimeSupport,
                controlledScheduler);

        AtomicInteger summaryCalls = new AtomicInteger();
        when(opsApplicationService.summary("t1")).thenAnswer(inv -> {
            if (summaryCalls.incrementAndGet() == 1) {
                // 执行期间再次触发，将槽位标为 RUNNING_DIRTY
                controlledStream.publishRefresh("t1");
            }
            return ConsoleOpsSummaryResponse.builder().build();
        });

        controlledStream.publishRefresh("t1");
        assertThat(scheduleCalls.get()).isEqualTo(1);

        // 第一轮结束尝试补刷时被拒绝；旧槽位必须被清理且异常保留
        assertThatThrownBy(() -> scheduledTasks.getFirst().run()).isInstanceOf(RejectedExecutionException.class);
        assertThat(scheduleCalls.get()).isEqualTo(2);

        // 新事件到达能够正常重新调度（第 3 次）
        controlledStream.publishRefresh("t1");
        assertThat(scheduleCalls.get()).isEqualTo(3);

        // 关闭后不再调度新任务
        controlledStream.shutdown();
        controlledStream.publishRefresh("t1");
        assertThat(scheduleCalls.get()).isEqualTo(3);
    }
}
