package io.github.pinpols.batch.console.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("强制主库切面: ScopedValue 提示的进入、嵌套保留、异常还原与虚拟线程隔离")
class RouteToPrimaryAspectTest {

    @Test
    @DisplayName("切面在调用期间开启强制主库提示,调用结束后自动解除绑定")
    void shouldSetHintDuringInvocation_andRestoreAfterReturning() throws Throwable {
        RouteToPrimaryAspect aspect = new RouteToPrimaryAspect();
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        boolean[] insideHint = new boolean[1];
        when(pjp.proceed()).thenAnswer(inv -> {
            insideHint[0] = RoutingHints.isForcePrimary();
            return "ok";
        });

        Object result = aspect.wrap(pjp);

        assertThat(result).isEqualTo("ok");
        assertThat(insideHint[0]).isTrue();
        assertThat(RoutingHints.isForcePrimary()).isFalse();
    }

    @Test
    @DisplayName("嵌套调用返回后,外层已开启的强制主库提示仍然保留")
    void shouldRestorePriorHint_whenInvocationIsNested() throws Throwable {
        RouteToPrimaryAspect aspect = new RouteToPrimaryAspect();
        RoutingHints.callForcePrimary(() -> {
            ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
            when(pjp.proceed()).thenReturn("inner");

            aspect.wrap(pjp);

            // 内部作用域退出后，外层作用域绑定仍应保持。
            assertThat(RoutingHints.isForcePrimary()).isTrue();
            return null;
        });
        assertThat(RoutingHints.isForcePrimary()).isFalse();
    }

    @Test
    @DisplayName("被通知方法抛出异常时,强制主库提示同样自动解除绑定")
    void shouldRestoreHint_whenInvocationThrows() throws Throwable {
        RouteToPrimaryAspect aspect = new RouteToPrimaryAspect();
        ProceedingJoinPoint pjp = mock(ProceedingJoinPoint.class);
        when(pjp.proceed()).thenThrow(new RuntimeException("boom"));

        try {
            aspect.wrap(pjp);
        } catch (RuntimeException ignored) {
            // 符合预期
        }

        assertThat(RoutingHints.isForcePrimary()).isFalse();
    }

    @Test
    @DisplayName("高并发虚拟线程下强制主库提示严格按作用域隔离,不发生跨线程串联")
    void shouldIsolateForcePrimaryHintAcrossConcurrentVirtualThreads() throws Exception {
        int workers = 32;
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> futures = new ArrayList<>(workers);
            for (int i = 0; i < workers; i++) {
                boolean shouldForce = (i % 2 == 0);
                futures.add(executor.submit(() -> {
                    assertThat(RoutingHints.isForcePrimary()).isFalse();
                    if (shouldForce) {
                        boolean inside = RoutingHints.callForcePrimary(() -> {
                            Thread.yield();
                            return RoutingHints.isForcePrimary();
                        });
                        assertThat(RoutingHints.isForcePrimary()).isFalse();
                        return inside;
                    }
                    Thread.yield();
                    return !RoutingHints.isForcePrimary();
                }));
            }
            for (Future<Boolean> future : futures) {
                assertThat(future.get()).isTrue();
            }
        }
        assertThat(RoutingHints.isForcePrimary()).isFalse();
    }
}
