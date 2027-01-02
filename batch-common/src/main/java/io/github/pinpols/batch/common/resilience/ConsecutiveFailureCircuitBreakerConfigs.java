package io.github.pinpols.batch.common.resilience;

import java.time.Duration;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;

/**
 * 纯 Resilience4j 连续失败滑动窗口配置辅助工具（不注册任何 Spring Bean）。
 *
 * <p>用 {@code COUNT_BASED} 滑动窗口 + {@code slidingWindowSize = minimumNumberOfCalls = consecutiveFailures}
 * + {@code failureRateThreshold = 100%} 精确表达「连续 N 次调用全部失败才打开熔断」语义；
 * 同时关闭后台自动转 {@code HALF_OPEN}，由冷却期满后的真实请求承载探测。
 */
public final class ConsecutiveFailureCircuitBreakerConfigs {

    private static final float ALL_FAILED_THRESHOLD_PERCENT = 100.0f;
    private static final Duration MIN_WAIT_DURATION_IN_OPEN_STATE = Duration.ofMillis(1L);

    private ConsecutiveFailureCircuitBreakerConfigs() {}

    /**
     * 构造连续失败滑动窗口的 {@link CircuitBreakerConfig.Builder}，调用方可按需追加 {@code recordExceptions} 等专属规则。
     */
    public static CircuitBreakerConfig.Builder consecutiveFailureBuilder(
            int consecutiveFailures, Duration waitDurationInOpenState, int permittedCallsInHalfOpenState) {
        int window = Math.max(1, consecutiveFailures);
        Duration effectiveOpenWindow = waitDurationInOpenState == null
                        || waitDurationInOpenState.compareTo(MIN_WAIT_DURATION_IN_OPEN_STATE) < 0
                ? MIN_WAIT_DURATION_IN_OPEN_STATE
                : waitDurationInOpenState;
        int halfOpenCalls = Math.max(1, permittedCallsInHalfOpenState);
        return CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(window)
                .minimumNumberOfCalls(window)
                .failureRateThreshold(ALL_FAILED_THRESHOLD_PERCENT)
                .waitDurationInOpenState(effectiveOpenWindow)
                .permittedNumberOfCallsInHalfOpenState(halfOpenCalls)
                .automaticTransitionFromOpenToHalfOpenEnabled(false);
    }

    /** 构造不限定异常类型的连续失败熔断器配置。 */
    public static CircuitBreakerConfig consecutiveFailure(
            int consecutiveFailures, Duration waitDurationInOpenState, int permittedCallsInHalfOpenState) {
        return consecutiveFailureBuilder(consecutiveFailures, waitDurationInOpenState, permittedCallsInHalfOpenState)
                .build();
    }
}
