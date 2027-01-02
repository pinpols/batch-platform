package io.github.pinpols.batch.console.support.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("进程内限流存储: 窗口上限、超限拒绝与过期滑动释放")
class InMemoryRateLimitStoreTest {

    @Test
    @DisplayName("窗口内达上限后拒绝，旧记录滑出窗口后允许再次获取")
    void shouldEnforceWindowLimitAndEvictExpiredEntries() {
        InMemoryRateLimitStore store = new InMemoryRateLimitStore();

        assertThat(store.tryAcquire("k1", 1000L, 0L, 2, "m1", 60)).isTrue();
        assertThat(store.tryAcquire("k1", 1010L, 0L, 2, "m2", 60)).isTrue();
        assertThat(store.tryAcquire("k1", 1020L, 0L, 2, "m3", 60)).isFalse();

        // 窗口起点推进到 1005，m1(1000) 被淘汰，剩余 1 条 < limit=2，允许新请求通过
        assertThat(store.tryAcquire("k1", 2000L, 1005L, 2, "m4", 60)).isTrue();
    }

    @Test
    @DisplayName("乱序时间戳按窗口左闭边界淘汰,同毫秒同 member 只计一次")
    void shouldHandleOutOfOrderTimestampsBoundaryAndDuplicates() {
        InMemoryRateLimitStore store = new InMemoryRateLimitStore();

        assertThat(store.tryAcquire("k2", 5000L, 0L, 2, "m-late", 60)).isTrue();
        assertThat(store.tryAcquire("k2", 4000L, 0L, 2, "m-early", 60)).isTrue();
        // 乱序时间戳按 TreeMap 有序淘汰 <= windowStart,剩余 1 条后允许新请求
        assertThat(store.tryAcquire("k2", 6000L, 4000L, 2, "m-early-evicted", 60))
                .isTrue();
        assertThat(store.tryAcquire("k2", 6000L, 4500L, 2, "m-over", 60)).isFalse();
        // 左边界含等号: windowStart=5000 淘汰 5000,保留 6000
        assertThat(store.tryAcquire("k2", 7000L, 5000L, 2, "m-boundary", 60)).isTrue();

        assertThat(store.tryAcquire("k3", 2000L, 0L, 2, "same", 60)).isTrue();
        assertThat(store.tryAcquire("k3", 2000L, 0L, 2, "same", 60)).isTrue();
        assertThat(store.tryAcquire("k3", 2000L, 0L, 2, "other", 60)).isTrue();
        assertThat(store.tryAcquire("k3", 2000L, 0L, 2, "third", 60)).isFalse();

        assertThat(store.tryAcquire("k4", 1000L, 0L, 1, "only", 60)).isTrue();
        assertThat(store.tryAcquire("k4", 2000L, 1000L, 1, "next", 60)).isTrue();
    }

    @Test
    @DisplayName("同键并发限流原子计数,成功次数不超过上限")
    void shouldEnforceLimitUnderConcurrency() throws Exception {
        InMemoryRateLimitStore store = new InMemoryRateLimitStore();
        int threads = 16;
        int attemptsPerThread = 20;
        int limit = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger acquired = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int worker = t;
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < attemptsPerThread; i++) {
                    if (store.tryAcquire("shared", 10_000L, 0L, limit, "w" + worker + "-" + i, 60)) {
                        acquired.incrementAndGet();
                    }
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertThat(acquired.get()).isEqualTo(limit);
    }

    @Test
    @DisplayName("高基数桶达到阈值后按时间节流清理,同毫秒请求不逐次全表扫描")
    void shouldThrottleHighCardinalityCleanup_insteadOfScanningEveryRequest() {
        InMemoryRateLimitStore store = new InMemoryRateLimitStore();
        long t0 = 10_000L;
        for (int i = 0; i < 1_024; i++) {
            assertThat(store.tryAcquire("high-key-" + i, t0, t0 - 1_000L, 5, "m-" + i, 60L))
                    .isTrue();
        }
        long cleanupRunsBefore = store.cleanupRunCount();
        for (int i = 0; i < 20; i++) {
            assertThat(store.tryAcquire("burst-key-" + i, t0, t0 - 1_000L, 5, "burst-" + i, 60L))
                    .isTrue();
        }

        assertThat(store.cleanupRunCount()).isEqualTo(cleanupRunsBefore);
        assertThat(store.bucketCount()).isEqualTo(1_044);
    }

    @Test
    @DisplayName("R6: 大量独立限流键在 TTL 到期后被自动回收，避免内存持续增长")
    void shouldReclaimExpiredBucketsForHighCardinalityKeys() {
        InMemoryRateLimitStore store = new InMemoryRateLimitStore();
        long t0 = 10_000L;
        for (int i = 0; i < 10_000; i++) {
            assertThat(store.tryAcquire("user-key-" + i, t0, t0 - 1_000L, 5, "m-" + i, 1L))
                    .isTrue();
        }
        assertThat(store.bucketCount()).isEqualTo(10_000);

        // 超过 1 秒 TTL 后新增 1 个键，触发过期桶清理，仅保留当前活跃键
        long afterTtl = t0 + 1_200L;
        assertThat(store.tryAcquire("fresh-key", afterTtl, afterTtl - 1_000L, 5, "m-fresh", 1L))
                .isTrue();
        assertThat(store.bucketCount()).isEqualTo(1);
    }
}
