package io.github.pinpols.batch.common.logging;

import java.time.Duration;
import java.util.function.LongSupplier;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

/**
 * 按 key 节流的日志门控。
 *
 * <p>用法:对"重复性高、单次价值递减"的 WARN(如调度找不到 worker、配置错任务反复失败), 把决策委托给 {@link #evaluate(String)}——首次或冷却到期返回
 * {@code shouldLog=true} 并带上窗口内已抑制次数;否则返回 {@code shouldLog=false},内部累计 suppressed。
 *
 * <p>调用方自行决定 WARN/INFO 级别与上下文字段;本类不持有 SLF4J 引用,因此 logger 仍按调用类。
 *
 * <p>状态按 key 有界保留：默认最多 4,096 个键，并在冷却期 4 倍的空闲时间后自动过期。容量或空闲驱逐会丢弃该键的冷却与累计抑制计数，
 * 下一次同键调用按首次事件输出，避免高基数动态键导致常驻内存持续增长。
 */
public final class ThrottledLogger {

    private static final long DEFAULT_MAX_KEYS = 4_096L;

    private final long cooldownNanos;
    private final LongSupplier clock;
    private final Cache<String, State> states;

    public ThrottledLogger(Duration cooldown) {
        this(cooldown, System::nanoTime);
    }

    /** 测试入口:允许注入虚拟时钟。 */
    public ThrottledLogger(Duration cooldown, LongSupplier nanoClock) {
        if (cooldown == null || cooldown.isNegative() || cooldown.isZero()) {
            throw new IllegalArgumentException("cooldown must be positive");
        }
        this.cooldownNanos = cooldown.toNanos();
        this.clock = nanoClock;
        this.states = Caffeine.newBuilder()
                .maximumSize(DEFAULT_MAX_KEYS)
                .expireAfterAccess(cooldown.multipliedBy(4))
                .ticker(nanoClock::getAsLong)
                .build();
    }

    /** 评估 key 是否应该立即输出日志。 */
    public Decision evaluate(String key) {
        if (key == null) {
            return new Decision(true, 0L);
        }
        long now = clock.getAsLong();
        State s = states.get(key, k -> new State());
        synchronized (s) {
            if (now >= s.nextAllowedAt) {
                long suppressed = s.suppressedCount;
                s.suppressedCount = 0L;
                s.nextAllowedAt = now + cooldownNanos;
                return new Decision(true, suppressed);
            }
            s.suppressedCount++;
            return new Decision(false, 0L);
        }
    }

    /** 清除指定 key 的冷却与抑制状态，使下一次事件立即输出。 */
    public void reset(String key) {
        if (key != null) {
            states.invalidate(key);
        }
    }

    /** 当前保留的键数量（测试与诊断用）。 */
    int trackedKeyCount() {
        states.cleanUp();
        return Math.toIntExact(states.estimatedSize());
    }

    /** 节流决策。{@code suppressedSincePrevious} 仅在 {@code shouldLog=true} 时有意义(本次输出之前累计抑制条数)。 */
    public record Decision(boolean shouldLog, long suppressedSincePrevious) {}

    private static final class State {
        long nextAllowedAt; // nanoTime
        long suppressedCount;
    }
}
