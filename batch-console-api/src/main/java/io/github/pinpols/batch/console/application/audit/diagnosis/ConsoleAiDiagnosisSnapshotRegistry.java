package io.github.pinpols.batch.console.application.audit.diagnosis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.RemovalCause;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.logging.ThrottledLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;

/**
 * 服务端诊断快照执行事实登记表（R5）。
 *
 * <p>在服务端产出诊断快照时按 {@code tenantId + snapshotRef} 登记权威的 {@code modelInvoked} 与 {@code degraded}
 * 标志；用户提交反馈时由服务端按快照引用关联真实执行事实，防止客户端伪造执行标志污染治理聚合统计。
 *
 * <p>保留策略：本地按 {@code maxEntries} 限制容量、按 {@code retention} 到期失效；满容时由 Caffeine 近似驱逐并节流输出容量告警，
 * 被本地驱逐的事实不再保证可找回，反馈仍由服务端校验拒绝。配置共享存储时先写共享再写本地，共享写/读异常降级到本地并记录告警；
 * 从共享回填时沿用原 {@code expiresAt}，不延长有效期。
 */
@Slf4j
public final class ConsoleAiDiagnosisSnapshotRegistry {

    public static final ConsoleAiDiagnosisSnapshotRegistry NOOP =
            new ConsoleAiDiagnosisSnapshotRegistry(Clock.systemUTC(), Duration.ofHours(24), 0);

    private static final Duration DEFAULT_RETENTION = Duration.ofHours(24);
    private static final int DEFAULT_MAX_ENTRIES = 20_000;

    private final Clock clock;
    private final Duration retention;
    private final int maxEntries;
    private final SharedStore sharedStore;
    private final Cache<String, ExecutionFact> entries;
    private final ThrottledLogger capacityWarnThrottle = new ThrottledLogger(Duration.ofMinutes(1));

    public ConsoleAiDiagnosisSnapshotRegistry(Clock clock) {
        this(clock, DEFAULT_RETENTION, DEFAULT_MAX_ENTRIES, null);
    }

    public ConsoleAiDiagnosisSnapshotRegistry(Clock clock, SharedStore sharedStore) {
        this(clock, DEFAULT_RETENTION, DEFAULT_MAX_ENTRIES, sharedStore);
    }

    public ConsoleAiDiagnosisSnapshotRegistry(Clock clock, Duration retention, int maxEntries) {
        this(clock, retention, maxEntries, null);
    }

    public ConsoleAiDiagnosisSnapshotRegistry(
            Clock clock, Duration retention, int maxEntries, SharedStore sharedStore) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.retention =
                retention == null || retention.isNegative() || retention.isZero() ? DEFAULT_RETENTION : retention;
        this.maxEntries = Math.max(0, maxEntries);
        this.sharedStore = sharedStore;
        this.entries = Caffeine.newBuilder()
                .maximumSize(this.maxEntries)
                .expireAfterWrite(this.retention)
                .ticker(() -> this.clock.instant().toEpochMilli() * 1_000_000L)
                .executor(Runnable::run)
                .removalListener((String key, ExecutionFact fact, RemovalCause cause) -> {
                    if (cause == RemovalCause.SIZE) {
                        ThrottledLogger.Decision decision = this.capacityWarnThrottle.evaluate("capacity");
                        if (decision.shouldLog()) {
                            log.warn(
                                    "Diagnosis snapshot local registry capacity reached; evicting entries: maxEntries={}, evictedKey={}, suppressedSincePrevious={}",
                                    this.maxEntries,
                                    LogSanitizer.value(key),
                                    decision.suppressedSincePrevious());
                        }
                    }
                })
                .build();
    }

    public boolean isEnabled() {
        return maxEntries > 0;
    }

    public void recordOutcome(String tenantId, DiagnosisOutcome outcome) {
        boolean missingSnapshotIdentity = maxEntries == 0
                || EmptyValues.isBlank(tenantId)
                || outcome == null
                || outcome.snapshot() == null
                || EmptyValues.isBlank(outcome.snapshot().snapshotRef());
        if (missingSnapshotIdentity) {
            return;
        }
        Instant now = Instant.now(clock);
        String key = entryKey(tenantId, outcome.snapshot().snapshotRef());
        ExecutionFact fact = new ExecutionFact(outcome.modelInvoked(), outcome.degraded(), now.plus(retention));
        if (sharedStore != null) {
            try {
                sharedStore.save(key, fact, retention);
            } catch (RuntimeException ex) {
                log.warn(
                        "Failed to persist diagnosis snapshot execution fact to shared store: key={}, cause={}",
                        LogSanitizer.value(key),
                        SwallowedExceptionLogger.summary(ex));
            }
        }
        entries.put(key, fact);
    }

    public Optional<ExecutionFact> find(String tenantId, String snapshotRef) {
        if (maxEntries == 0 || EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(snapshotRef)) {
            return Optional.empty();
        }
        String key = entryKey(tenantId, snapshotRef);
        Instant now = Instant.now(clock);
        ExecutionFact fact = entries.getIfPresent(key);
        if (fact != null) {
            if (now.isAfter(fact.expiresAt())) {
                entries.invalidate(key);
            } else {
                return Optional.of(fact);
            }
        }
        if (sharedStore != null) {
            try {
                Optional<ExecutionFact> shared = sharedStore.find(key);
                if (shared != null && shared.isPresent()) {
                    ExecutionFact remoteFact = shared.get();
                    if (!now.isAfter(remoteFact.expiresAt())) {
                        entries.put(key, remoteFact);
                        return Optional.of(remoteFact);
                    }
                }
            } catch (RuntimeException ex) {
                log.warn(
                        "Failed to read diagnosis snapshot execution fact from shared store: key={}, cause={}",
                        LogSanitizer.value(key),
                        SwallowedExceptionLogger.summary(ex));
            }
        }
        return Optional.empty();
    }

    /** 当前本地保留的执行事实条目数（测试与诊断用）。 */
    int localEntryCount() {
        entries.cleanUp();
        return Math.toIntExact(entries.estimatedSize());
    }

    private static String entryKey(String tenantId, String snapshotRef) {
        return tenantId.trim() + ":" + snapshotRef.trim();
    }

    public record ExecutionFact(boolean modelInvoked, boolean degraded, Instant expiresAt) {}

    /** 多节点共享存储端口（如 Redis），允许跨副本共享快照执行事实。 */
    public interface SharedStore {
        void save(String key, ExecutionFact fact, Duration ttl);

        Optional<ExecutionFact> find(String key);
    }
}
