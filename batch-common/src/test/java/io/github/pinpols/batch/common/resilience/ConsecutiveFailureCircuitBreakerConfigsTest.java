package io.github.pinpols.batch.common.resilience;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

@DisplayName("连续失败滑动窗口 Resilience4j 配置辅助类")
class ConsecutiveFailureCircuitBreakerConfigsTest {

    @Test
    @DisplayName("按连续失败语义构建 COUNT_BASED 100% 阈值配置并钳制非正参数")
    void shouldBuildConsecutiveFailureConfigAndClampNonPositiveValues() {
        CircuitBreakerConfig config =
                ConsecutiveFailureCircuitBreakerConfigs.consecutiveFailure(5, Duration.ofSeconds(15), 2);

        assertThat(config.getSlidingWindowType()).isEqualTo(SlidingWindowType.COUNT_BASED);
        assertThat(config.getSlidingWindowSize()).isEqualTo(5);
        assertThat(config.getMinimumNumberOfCalls()).isEqualTo(5);
        assertThat(config.getFailureRateThreshold()).isEqualTo(100.0f);
        assertThat(config.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(2);
        assertThat(config.isAutomaticTransitionFromOpenToHalfOpenEnabled()).isFalse();

        CircuitBreakerConfig clamped = ConsecutiveFailureCircuitBreakerConfigs.consecutiveFailure(0, Duration.ZERO, 0);
        assertThat(clamped.getSlidingWindowSize()).isEqualTo(1);
        assertThat(clamped.getMinimumNumberOfCalls()).isEqualTo(1);
        assertThat(clamped.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(1);
    }

    @Test
    @DisplayName("窗口内任一成功打断连续失败计数，连续 N 次全失败才打开熔断")
    void shouldOpenOnlyAfterConsecutiveFailures() {
        CircuitBreakerConfig config =
                ConsecutiveFailureCircuitBreakerConfigs.consecutiveFailure(3, Duration.ofSeconds(10), 1);
        CircuitBreaker breaker = CircuitBreakerRegistry.ofDefaults().circuitBreaker("test-consecutive", config);

        RuntimeException failure = new RuntimeException("boom");
        breaker.onError(0L, TimeUnit.NANOSECONDS, failure);
        breaker.onError(0L, TimeUnit.NANOSECONDS, failure);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);

        // 一次成功打断连续失败
        breaker.onSuccess(0L, TimeUnit.NANOSECONDS);
        breaker.onError(0L, TimeUnit.NANOSECONDS, failure);
        breaker.onError(0L, TimeUnit.NANOSECONDS, failure);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);

        // 第 3 次连续失败触发 OPEN
        breaker.onError(0L, TimeUnit.NANOSECONDS, failure);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }
}
