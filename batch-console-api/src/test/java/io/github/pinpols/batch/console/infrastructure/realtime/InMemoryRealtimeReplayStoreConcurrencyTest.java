package io.github.pinpols.batch.console.infrastructure.realtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.config.ConsoleRealtimeProperties;
import io.github.pinpols.batch.console.domain.observability.realtime.ConsoleRealtimeStreamEnvelope;
import io.github.pinpols.batch.console.domain.observability.realtime.RealtimeReplayStore;

@DisplayName("InMemoryRealtimeReplayStore：按键串行化过期摘除与并发追加（DS-0102-C）")
class InMemoryRealtimeReplayStoreConcurrencyTest {

    @Test
    @DisplayName("DS-0102-C：过期回放与并发追加交错后，新追加游标不丢失且顺序与租户隔离保持一致")
    void shouldNeverLoseNewlyAppendedCursorDuringConcurrentExpiryAndAppend() throws Exception {
        ConsoleRealtimeProperties props = new ConsoleRealtimeProperties();
        props.setReplayTtl(Duration.ofMillis(15));
        props.setReplayMaxEntries(50);
        InMemoryRealtimeReplayStore store = new InMemoryRealtimeReplayStore(props);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 20; round++) {
                String stream = "stream-" + round;
                String oldCursor = "old-" + round;
                String newCursor = "new-" + round;
                String nextCursor = "next-" + round;

                store.append(new ConsoleRealtimeStreamEnvelope(
                        "inst-1", "ta", stream, "evt", oldCursor, false, "{}", Instant.now()));
                // 等旧事件过期
                Instant deadline = Instant.now().plusMillis(25);
                while (Instant.now().isBefore(deadline)) {
                    Thread.onSpinWait();
                }

                CountDownLatch start = new CountDownLatch(1);
                AtomicBoolean failed = new AtomicBoolean(false);
                Future<?> replayer = pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        store.replay("ta", stream, oldCursor, null);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        failed.set(true);
                    }
                });
                Future<?> appender = pool.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        store.append(new ConsoleRealtimeStreamEnvelope(
                                "inst-1", "ta", stream, "evt", newCursor, false, "{\"v\":1}", Instant.now()));
                        store.append(new ConsoleRealtimeStreamEnvelope(
                                "inst-1", "ta", stream, "evt", nextCursor, false, "{\"v\":2}", Instant.now()));
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        failed.set(true);
                    }
                });

                start.countDown();
                replayer.get(5, TimeUnit.SECONDS);
                appender.get(5, TimeUnit.SECONDS);
                assertThat(failed.get()).isFalse();

                RealtimeReplayStore.ReplayBatch batch = store.replay("ta", stream, newCursor, null);
                assertThat(batch.cursorFound()).isTrue();
                assertThat(batch.events())
                        .extracting(ConsoleRealtimeStreamEnvelope::cursor)
                        .containsExactly(nextCursor);
                // 租户隔离：其他租户查不到 ta 的游标
                assertThat(store.replay("tb", stream, newCursor, null).cursorFound())
                        .isFalse();
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
