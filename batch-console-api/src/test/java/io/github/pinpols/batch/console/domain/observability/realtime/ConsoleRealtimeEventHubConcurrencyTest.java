package io.github.pinpols.batch.console.domain.observability.realtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.config.ConsoleRealtimeProperties;

@DisplayName("ConsoleRealtimeEventHub：初始化失败资源回收与并发上限原子控制（DS-0102-A/B）")
class ConsoleRealtimeEventHubConcurrencyTest {

    @Test
    @DisplayName("DS-0102-A：回放失败后自动释放名额、指标与心跳，后续订阅正常成功且重复关闭幂等")
    void shouldReleaseSlotMetricAndHeartbeat_whenReplayThrowsDuringSubscribe() {
        RealtimeReplayStore replayStore = mock(RealtimeReplayStore.class);
        when(replayStore.replay(any(), any(), any(), any())).thenThrow(new IllegalStateException("redis down"));
        ConsoleRealtimeMetrics metrics = mock(ConsoleRealtimeMetrics.class);
        ConsoleRealtimeProperties props = new ConsoleRealtimeProperties();
        props.setMaxSubscriptions(1);
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ds0102a-");
        scheduler.initialize();

        ConsoleRealtimeEventHub hub = new ConsoleRealtimeEventHub(replayStore, metrics, props, scheduler);
        try {
            assertThatThrownBy(() -> hub.subscribe("ta", "ops-summary", null, "cursor-1", 10_000L))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("redis down");

            assertThat(hub.activeSubscriptionCount()).isZero();
            assertThat(hub.hasActiveSubscribers("ops-summary")).isFalse();
            verify(metrics, times(1)).incrementSubscriptions();
            verify(metrics, times(1)).decrementSubscriptions();

            // 后续无游标订阅必须成功，证明名额已释放
            SseEmitter okEmitter = hub.subscribe("ta", "ops-summary", null, null, 10_000L);
            assertThat(okEmitter).isNotNull();
            assertThat(hub.activeSubscriptionCount()).isEqualTo(1);

            // 重复关闭幂等，只递减一次
            hub.close(okEmitter);
            hub.close(okEmitter);
            assertThat(hub.activeSubscriptionCount()).isZero();
            verify(metrics, times(2)).decrementSubscriptions();
        } finally {
            hub.shutdown();
            scheduler.shutdown();
        }
    }

    @Test
    @DisplayName("DS-0102-B：上限为 1 时并发订阅仅放行一方，另一方返回限流错误，关闭后可补入")
    void shouldAdmitOnlyOneSubscriberUnderConcurrentCapOfOne() throws Exception {
        RealtimeReplayStore replayStore = mock(RealtimeReplayStore.class);
        ConsoleRealtimeMetrics metrics = mock(ConsoleRealtimeMetrics.class);
        ConsoleRealtimeProperties props = new ConsoleRealtimeProperties();
        props.setMaxSubscriptions(1);
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("ds0102b-");
        scheduler.initialize();

        ConsoleRealtimeEventHub hub = new ConsoleRealtimeEventHub(replayStore, metrics, props, scheduler);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            CountDownLatch ready = new CountDownLatch(4);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger admitted = new AtomicInteger();
            AtomicInteger rejected = new AtomicInteger();
            List<Future<SseEmitter>> futures = new ArrayList<>();

            for (int i = 0; i < 4; i++) {
                Callable<SseEmitter> task = () -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        SseEmitter emitter = hub.subscribe("ta", "ops-summary", null, null, 10_000L);
                        admitted.incrementAndGet();
                        return emitter;
                    } catch (BizException ex) {
                        assertThat(ex.getMessage()).contains("error.realtime.subscription_limit_exceeded");
                        rejected.incrementAndGet();
                        return null;
                    }
                };
                futures.add(pool.submit(task));
            }

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            SseEmitter winner = null;
            for (Future<SseEmitter> future : futures) {
                SseEmitter emitter = future.get(5, TimeUnit.SECONDS);
                if (emitter != null) {
                    winner = emitter;
                }
            }

            assertThat(admitted.get()).isEqualTo(1);
            assertThat(rejected.get()).isEqualTo(3);
            assertThat(hub.activeSubscriptionCount()).isEqualTo(1);

            // 关闭胜出者后可立即补入
            hub.close(winner);
            assertThat(hub.activeSubscriptionCount()).isZero();
            SseEmitter replacement = hub.subscribe("ta", "ops-summary", null, null, 10_000L);
            assertThat(replacement).isNotNull();
            assertThat(hub.activeSubscriptionCount()).isEqualTo(1);
            hub.close(replacement);
        } finally {
            pool.shutdownNow();
            hub.shutdown();
            scheduler.shutdown();
        }
    }
}
