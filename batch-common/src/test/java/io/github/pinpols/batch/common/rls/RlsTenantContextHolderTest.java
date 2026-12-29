package io.github.pinpols.batch.common.rls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("RLS 租户上下文（JDK 25 ScopedValue）: 作用域绑定、嵌套遮蔽、异常还原与虚拟线程隔离")
class RlsTenantContextHolderTest {

    @AfterEach
    void cleanup() {
        RlsTenantContextHolder.clear();
    }

    @Test
    @DisplayName("嵌套 runWithTenant 正确绑定并在退出内层与外层后还原")
    void shouldBindAndRestoreNestedTenants_whenUsingRunWithTenant() {
        assertThat(RlsTenantContextHolder.get()).isNull();

        String outerResult = RlsTenantContextHolder.runWithTenant("ta", () -> {
            assertThat(RlsTenantContextHolder.get()).isEqualTo("ta");
            String innerResult = RlsTenantContextHolder.runWithTenant("tb", () -> {
                assertThat(RlsTenantContextHolder.get()).isEqualTo("tb");
                return "inner:" + RlsTenantContextHolder.get();
            });
            assertThat(RlsTenantContextHolder.get()).isEqualTo("ta");
            return innerResult + "|outer:" + RlsTenantContextHolder.get();
        });

        assertThat(outerResult).isEqualTo("inner:tb|outer:ta");
        assertThat(RlsTenantContextHolder.get()).isNull();
    }

    @Test
    @DisplayName("内层传入 null 或空白租户时遮蔽外层租户并在退出后恢复")
    void shouldShadowOuterTenantWithNull_whenInnerTenantIsNullOrBlank() {
        RlsTenantContextHolder.runWithTenant("ta", () -> {
            RlsTenantContextHolder.runWithTenant(
                    null, () -> assertThat(RlsTenantContextHolder.get()).isNull());
            assertThat(RlsTenantContextHolder.get()).isEqualTo("ta");

            RlsTenantContextHolder.runWithTenant(
                    "   ", () -> assertThat(RlsTenantContextHolder.get()).isNull());
            assertThat(RlsTenantContextHolder.get()).isEqualTo("ta");
        });
        assertThat(RlsTenantContextHolder.get()).isNull();
    }

    @Test
    @DisplayName("作用域回调抛出异常时自动解绑不泄漏租户上下文")
    void shouldAutoUnbind_whenScopedActionThrows() {
        assertThatThrownBy(() -> RlsTenantContextHolder.runWithTenant("ta", () -> {
                    assertThat(RlsTenantContextHolder.get()).isEqualTo("ta");
                    throw new IllegalStateException("boom");
                }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");

        assertThat(RlsTenantContextHolder.get()).isNull();
    }

    @Test
    @DisplayName("runWithTenant 安全遮蔽兼容层 ThreadLocal 并在退出后恢复原值")
    void shouldShadowAndRestoreLegacyThreadLocal_whenCombinedWithSetAndClear() {
        RlsTenantContextHolder.set("legacy-tenant");
        assertThat(RlsTenantContextHolder.get()).isEqualTo("legacy-tenant");

        RlsTenantContextHolder.runWithTenant("scoped-tenant", () -> {
            assertThat(RlsTenantContextHolder.get()).isEqualTo("scoped-tenant");
        });
        assertThat(RlsTenantContextHolder.get()).isEqualTo("legacy-tenant");

        RlsTenantContextHolder.runWithTenant(
                null, () -> assertThat(RlsTenantContextHolder.get()).isNull());
        assertThat(RlsTenantContextHolder.get()).isEqualTo("legacy-tenant");

        RlsTenantContextHolder.clear();
        assertThat(RlsTenantContextHolder.get()).isNull();
    }

    @Test
    @DisplayName("32 个并发虚拟线程各自隔离租户作用域且退出后归零")
    void shouldIsolateTenantsAcrossConcurrentVirtualThreads() throws InterruptedException {
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            String expectedTenant = "vt-tenant-" + i;
            Thread vt = Thread.ofVirtual().start(() -> {
                try {
                    RlsTenantContextHolder.runWithTenant(expectedTenant, () -> {
                        assertThat(RlsTenantContextHolder.get()).isEqualTo(expectedTenant);
                        Thread.yield();
                        assertThat(RlsTenantContextHolder.get()).isEqualTo(expectedTenant);
                    });
                    assertThat(RlsTenantContextHolder.get()).isNull();
                } catch (Throwable ex) {
                    errors.add(ex);
                }
            });
            threads.add(vt);
        }
        for (Thread vt : threads) {
            vt.join();
        }
        assertThat(errors).isEmpty();
    }
}
