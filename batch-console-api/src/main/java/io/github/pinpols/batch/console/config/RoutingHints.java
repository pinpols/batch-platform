package io.github.pinpols.batch.console.config;

/**
 * 读写分离作用域路由提示（基于 JDK 25 {@link ScopedValue}，JEP 506）。
 *
 * <ul>
 *   <li><b>force-primary 旁路</b>：read-after-write 等强一致场景用 {@link #forcePrimary(Runnable)}、{@link
 *       #callForcePrimary(ScopedValue.CallableOp)} 或 {@link RouteToPrimary @RouteToPrimary}
 *       注解，强制当前词法作用域走主库而绕过 readOnly 默认路由
 *   <li><b>零泄漏与虚拟线程友好</b>：使用不可变 {@link ScopedValue} 替代 {@code ThreadLocal}，作用域退出或抛出异常时自动解除绑定，
 *       天然适配嵌套调用与虚拟线程（不向无结构异步子线程隐式传播）
 * </ul>
 */
public final class RoutingHints {

    private static final ScopedValue<Boolean> FORCE_PRIMARY = ScopedValue.newInstance();

    private RoutingHints() {}

    /** 当前执行作用域是否声明强制走主库（{@code true}）。 */
    public static boolean isForcePrimary() {
        return Boolean.TRUE.equals(FORCE_PRIMARY.orElse(Boolean.FALSE));
    }

    /** 在指定 {@link Runnable} 的词法作用域内强制走主库，退出作用域时自动还原。 */
    public static void forcePrimary(Runnable runnable) {
        ScopedValue.where(FORCE_PRIMARY, Boolean.TRUE).run(runnable);
    }

    /** 在指定可抛异常动作的词法作用域内强制走主库并返回结果，供 AOP 切面及受检异常调用方使用。 */
    public static <T, X extends Throwable> T callForcePrimary(ScopedValue.CallableOp<T, X> action) throws X {
        return ScopedValue.where(FORCE_PRIMARY, Boolean.TRUE).call(action);
    }
}
