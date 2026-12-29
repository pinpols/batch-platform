package io.github.pinpols.batch.common.rls;

import java.util.function.Supplier;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * RLS(Row-Level Security)租户上下文 — 持有当前执行作用域的 `tenant_id`,供 {@link
 * RlsTenantSessionSupport#applyIfPresent} 在事务起点写到 PostgreSQL session 变量 `app.tenant_id`,触发 biz.*
 * 表上的 RLS policy 强制过滤。
 *
 * <p>典型使用(worker / scheduler / console 写入入口):
 *
 * <pre>{@code
 * RlsTenantContextHolder.runWithTenant(jobInstance.getTenantId(), () -> {
 *   loadStep.execute(ctx);  // 内部所有 INSERT/UPDATE/SELECT 走 biz DS 时被 RLS 过滤
 * });
 * }</pre>
 *
 * <p>设计（JDK 25 / JEP 506）:{@link #runWithTenant} 使用不可变 {@link ScopedValue} 词法作用域绑定，
 * 退出作用域（含异常路径）自动解绑且对虚拟线程友好；同时保留 {@link #set}/{@link #clear} 的 {@link ThreadLocal}
 * 兼容层供既有集成测试显式夹具调用。当外层存在绑定而内层传入空值时，通过哨兵值遮蔽外层租户，防止跨租户误继承。
 *
 * <p>详见 ADR 多租隔离 plan: {@code docs/plans/multi-tenant-isolation-plan-2026-05-31.md} §Phase A
 */
public final class RlsTenantContextHolder {

    /** 空字符串哨兵：表示内层作用域显式声明“无租户”，遮蔽外层 ScopedValue 或 ThreadLocal 绑定。 */
    private static final String UNSET_SENTINEL = "";

    private static final ScopedValue<String> SCOPED_HOLDER = ScopedValue.newInstance();
    private static final ThreadLocal<String> LEGACY_HOLDER = new ThreadLocal<>();

    private RlsTenantContextHolder() {}

    /** 取当前作用域内的 tenant_id;未设返 null。 */
    public static String get() {
        if (SCOPED_HOLDER.isBound()) {
            String scoped = SCOPED_HOLDER.get();
            return UNSET_SENTINEL.equals(scoped) ? null : scoped;
        }
        return LEGACY_HOLDER.get();
    }

    /** 强制设值(慎用，仅限测试夹具)— 生产代码统一走 {@link #runWithTenant} 自动清理。 */
    public static void set(String tenantId) {
        if (EmptyValues.hasText(tenantId)) {
            LEGACY_HOLDER.set(tenantId);
        } else {
            LEGACY_HOLDER.remove();
        }
    }

    /** 清空兼容层 ThreadLocal(线程返还池前显式清,防泄漏)。 */
    public static void clear() {
        LEGACY_HOLDER.remove();
    }

    /** 推荐用法:在不可变 ScopedValue 词法作用域内绑定 tenant_id，退出时自动还原外层上下文。 */
    public static <T> T runWithTenant(String tenantId, Supplier<T> action) {
        String bound = EmptyValues.hasText(tenantId) ? tenantId : UNSET_SENTINEL;
        return ScopedValue.where(SCOPED_HOLDER, bound).call(action::get);
    }

    /** void 重载。 */
    public static void runWithTenant(String tenantId, Runnable action) {
        String bound = EmptyValues.hasText(tenantId) ? tenantId : UNSET_SENTINEL;
        ScopedValue.where(SCOPED_HOLDER, bound).run(action);
    }
}
