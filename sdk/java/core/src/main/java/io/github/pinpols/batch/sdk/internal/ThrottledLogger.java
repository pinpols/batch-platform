package io.github.pinpols.batch.sdk.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;

/**
 * SDK 内部高频日志压制器 — Lane J:在 {@code throttleWindow} 内,同 {@code key} 只输出第一条,后续被抑制并计数, 下一次窗外放行时附 {@code
 * (suppressed N times since ...)} 提示,运维既不会被重复日志干扰,也不会丢失线索。
 *
 * <p>非 public:仅供 SDK 内部 dispatcher / scheduler / consumer 等高频路径使用,不暴露给租户业务代码。
 *
 * <p>线程安全:状态用 {@link ConcurrentHashMap} + {@link AtomicLong},compute 原子判定窗口归位 / 抑制计数, 高并发同 key
 * 不会丢日志也不会重复 "first" 输出。
 *
 * <p>状态键最多保留 1,024 个：超出后先回收已离窗的键，再按最近输出时间淘汰最旧键，避免高基数动态键导致常驻内存增长。
 */
public final class ThrottledLogger {

    private static final int MAX_KEYS = 1024;
    private static final int TRIM_TARGET_KEYS = MAX_KEYS * 3 / 4;

    private final Logger delegate;
    private final Duration throttleWindow;
    private final Clock clock;
    private final Map<String, State> states = new ConcurrentHashMap<>();

    private ThrottledLogger(Logger delegate, Duration throttleWindow, Clock clock) {
        if (delegate == null) throw new IllegalArgumentException("delegate logger required");
        if (throttleWindow == null || throttleWindow.isNegative() || throttleWindow.isZero()) {
            throw new IllegalArgumentException("throttleWindow must be positive");
        }
        this.delegate = delegate;
        this.throttleWindow = throttleWindow;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public static ThrottledLogger create(Logger delegate, Duration throttleWindow) {
        return new ThrottledLogger(delegate, throttleWindow, Clock.systemUTC());
    }

    static ThrottledLogger create(Logger delegate, Duration throttleWindow, Clock clock) {
        return new ThrottledLogger(delegate, throttleWindow, clock);
    }

    /** 按 key 节流的 INFO。同 key 在窗口内首条放行,其余压制(只累加计数,下一次放行时附 suppressed 提示)。 */
    public void info(String key, String format, Object... args) {
        if (delegate.isInfoEnabled()) {
            log(Level.INFO, key, format, args);
        }
    }

    public void warn(String key, String format, Object... args) {
        if (delegate.isWarnEnabled()) {
            log(Level.WARN, key, format, args);
        }
    }

    public void error(String key, String format, Object... args) {
        if (delegate.isErrorEnabled()) {
            log(Level.ERROR, key, format, args);
        }
    }

    private void log(Level level, String key, String format, Object... args) {
        Instant now = clock.instant();
        long windowMillis = throttleWindow.toMillis();
        long[] decisionHolder = new long[] {-1L}; // [0] = -1 抑制,≥0 放行(数值为本轮 suppressed 计数)
        states.compute(key, (k, state) -> {
            long nowMillis = now.toEpochMilli();
            if (state == null) {
                State fresh = new State();
                fresh.lastEmittedEpochMillis = nowMillis;
                fresh.lastAccessEpochMillis = nowMillis;
                decisionHolder[0] = 0L; // 首次放行,无 suppressed
                return fresh;
            }
            state.lastAccessEpochMillis = nowMillis;
            long elapsed = nowMillis - state.lastEmittedEpochMillis;
            if (elapsed >= windowMillis) {
                decisionHolder[0] = state.suppressed.getAndSet(0L);
                state.lastEmittedEpochMillis = nowMillis;
            } else {
                state.suppressed.incrementAndGet();
                decisionHolder[0] = -1L;
            }
            return state;
        });
        if (states.size() > MAX_KEYS) {
            trimStates(now.toEpochMilli());
        }
        long suppressed = decisionHolder[0];
        if (suppressed < 0) {
            // 被抑制 — 不输出,仅累加计数
            return;
        }
        String finalFormat = format;
        Object[] finalArgs = args;
        if (suppressed > 0) {
            finalFormat = format + " (suppressed {} similar log(s) in last {})";
            finalArgs = appendArgs(args, suppressed, throttleWindow);
        }
        switch (level) {
            case INFO -> delegate.info(finalFormat, finalArgs);
            case WARN -> delegate.warn(finalFormat, finalArgs);
            case ERROR -> delegate.error(finalFormat, finalArgs);
        }
    }

    int trackedKeyCount() {
        return states.size();
    }

    private void trimStates(long nowMillis) {
        long windowMillis = throttleWindow.toMillis();
        synchronized (states) {
            if (states.size() <= MAX_KEYS) {
                return;
            }
            // 先按原子 computeIfPresent 回收已离窗键，与 states.compute 串行，避免误删刚刷新的热键
            for (String key : states.keySet()) {
                states.computeIfPresent(
                        key, (k, state) -> nowMillis - state.lastEmittedEpochMillis >= windowMillis ? null : state);
            }
            if (states.size() <= MAX_KEYS) {
                return;
            }
            // 仍超限时优先淘汰最冷键（最久未访问且抑制计数最低）至水位线，避免误伤持续命中的热键
            List<KeyEvictionCandidate> snapshot = new ArrayList<>(states.size());
            for (Map.Entry<String, State> entry : states.entrySet()) {
                State state = entry.getValue();
                snapshot.add(
                        new KeyEvictionCandidate(entry.getKey(), state.lastAccessEpochMillis, state.suppressed.get()));
            }
            snapshot.sort(Comparator.comparingLong(KeyEvictionCandidate::lastAccessEpochMillis)
                    .thenComparingLong(KeyEvictionCandidate::suppressedCount));
            int toRemove = snapshot.size() - TRIM_TARGET_KEYS;
            int removed = 0;
            for (KeyEvictionCandidate candidate : snapshot) {
                if (removed >= toRemove || states.size() <= TRIM_TARGET_KEYS) {
                    break;
                }
                long observedAccess = candidate.lastAccessEpochMillis();
                long observedSuppressed = candidate.suppressedCount();
                State remaining = states.computeIfPresent(candidate.key(), (k, state) -> {
                    boolean unchanged = state.lastAccessEpochMillis == observedAccess
                            && state.suppressed.get() == observedSuppressed;
                    return unchanged ? null : state;
                });
                if (remaining == null) {
                    removed++;
                }
            }
        }
    }

    private static Object[] appendArgs(Object[] base, Object... extras) {
        Object[] merged = new Object[base.length + extras.length];
        System.arraycopy(base, 0, merged, 0, base.length);
        System.arraycopy(extras, 0, merged, base.length, extras.length);
        return merged;
    }

    private enum Level {
        INFO,
        WARN,
        ERROR
    }

    private record KeyEvictionCandidate(String key, long lastAccessEpochMillis, long suppressedCount) {}

    /** 每 key 一份的状态。决策结果走 compute 闭包外的局部 holder 传出,避免跨线程读写。 */
    private static final class State {
        volatile long lastEmittedEpochMillis;
        volatile long lastAccessEpochMillis;
        final AtomicLong suppressed = new AtomicLong(0L);
    }
}
