package io.github.pinpols.batch.console.support.ratelimit;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 进程内滑动窗口限流存储（B2 端口第二实现）：用于单实例或无 Redis 测试场景。
 * 默认不启用（生产与多副本继续走 {@link RedisRateLimitStore}），仅在显式配置
 * {@code batch.console.rate-limit.store=memory} 时生效。
 *
 * <p>每个限流桶按 {@code ttlSeconds} 记录到期时间，并在访问周期与容量阈值触发时安全回收过期或空闲桶，避免高基数独立键导致堆内存持续增长。
 */
@Component
@ConditionalOnProperty(name = "batch.console.rate-limit.store", havingValue = "memory")
public class InMemoryRateLimitStore implements RateLimitStore {

    private static final int CLEANUP_INTERVAL_OPS = 256;
    private static final int CLEANUP_SIZE_THRESHOLD = 1024;
    private static final long HIGH_CARDINALITY_CLEANUP_INTERVAL_MILLIS = 1_000L;

    private final ConcurrentHashMap<String, WindowBucket> buckets = new ConcurrentHashMap<>();
    private final AtomicInteger opsSinceCleanup = new AtomicInteger(0);
    private final AtomicLong lastCleanupAt = new AtomicLong(Long.MIN_VALUE);
    private final AtomicLong cleanupRuns = new AtomicLong(0);

    @Override
    public boolean tryAcquire(String key, long now, long windowStart, int limit, String member, long ttlSeconds) {
        long ttlMillis = Math.max(1L, ttlSeconds) * 1000L;
        long expiresAt = now + ttlMillis;
        maybeCleanupExpired(now);

        while (true) {
            WindowBucket bucket = buckets.computeIfAbsent(key, ignored -> new WindowBucket(expiresAt));
            synchronized (bucket) {
                if (buckets.get(key) != bucket) {
                    continue;
                }
                bucket.evictBefore(windowStart);
                if (bucket.isExpired(now) && bucket.hasNoEntries()) {
                    bucket.refreshExpiry(expiresAt);
                }
                if (bucket.size() >= limit) {
                    bucket.refreshExpiry(expiresAt);
                    return false;
                }
                bucket.add(now, member);
                bucket.refreshExpiry(expiresAt);
                return true;
            }
        }
    }

    /** 主动清理全部已过期或空桶（供周期触发与单测验证）。 */
    public int evictExpiredBuckets(long now) {
        lastCleanupAt.set(now);
        cleanupRuns.incrementAndGet();
        int removed = 0;
        for (Map.Entry<String, WindowBucket> entry : buckets.entrySet()) {
            String key = entry.getKey();
            WindowBucket bucket = entry.getValue();
            synchronized (bucket) {
                if (bucket.isExpired(now) || bucket.hasNoEntries()) {
                    if (buckets.remove(key, bucket)) {
                        removed++;
                    }
                }
            }
        }
        return removed;
    }

    int bucketCount() {
        return buckets.size();
    }

    private void maybeCleanupExpired(long now) {
        int count = opsSinceCleanup.incrementAndGet();
        long previousCleanupAt = lastCleanupAt.get();
        boolean intervalElapsed = count >= CLEANUP_INTERVAL_OPS;
        boolean highCardinalityDue = buckets.size() >= CLEANUP_SIZE_THRESHOLD
                && (previousCleanupAt == Long.MIN_VALUE
                        || now - previousCleanupAt >= HIGH_CARDINALITY_CLEANUP_INTERVAL_MILLIS);
        if (!intervalElapsed && !highCardinalityDue) {
            return;
        }
        if (highCardinalityDue && !intervalElapsed && !lastCleanupAt.compareAndSet(previousCleanupAt, now)) {
            return;
        }
        opsSinceCleanup.set(0);
        evictExpiredBuckets(now);
    }

    long cleanupRunCount() {
        return cleanupRuns.get();
    }

    private static final class WindowBucket {
        private final NavigableMap<Long, Set<String>> entries = new TreeMap<>();
        private int totalEntries;
        private long expiresAt;

        private WindowBucket(long expiresAt) {
            this.expiresAt = expiresAt;
        }

        void evictBefore(long windowStart) {
            Iterator<Map.Entry<Long, Set<String>>> it =
                    entries.headMap(windowStart, true).entrySet().iterator();
            while (it.hasNext()) {
                totalEntries -= it.next().getValue().size();
                it.remove();
            }
        }

        boolean hasNoEntries() {
            return totalEntries == 0;
        }

        boolean isExpired(long now) {
            return now >= expiresAt;
        }

        void refreshExpiry(long nextExpiresAt) {
            if (nextExpiresAt > expiresAt) {
                expiresAt = nextExpiresAt;
            }
        }

        int size() {
            return totalEntries;
        }

        void add(long timestamp, String member) {
            if (entries.computeIfAbsent(timestamp, ignored -> new HashSet<>()).add(member)) {
                totalEntries++;
            }
        }
    }
}
