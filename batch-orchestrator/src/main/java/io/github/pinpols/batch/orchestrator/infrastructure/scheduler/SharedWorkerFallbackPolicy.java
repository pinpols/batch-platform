package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.config.ResourceSchedulerProperties;
import io.github.pinpols.batch.orchestrator.mapper.TenantDirectoryMapper;

/**
 * 共享 Worker 池两层回退策略：平台总开关（{@code batch.resource-scheduler.shared-tenant-fallback}）+
 * 租户级开关（{@code batch.tenant.allow_shared_worker_fallback}）。
 *
 * <p>调度选机（{@link DefaultWorkerSelector}）与任务认领（{@code DefaultTaskAssignmentService}）统一经本类判定，
 * 保证两处语义对称；租户开关使用短 TTL 有界内存缓存（默认 10s，最多 {@value #MAX_CACHE_ENTRIES} 条），避免热路径逐任务查库及满容整表清空抖动。
 */
@Component
public class SharedWorkerFallbackPolicy {

    private static final Duration CACHE_TTL = Duration.ofSeconds(10);
    static final int MAX_CACHE_ENTRIES = 4096;

    private final ResourceSchedulerProperties resourceSchedulerProperties;
    private final TenantDirectoryMapper tenantDirectoryMapper;
    private final Cache<String, Boolean> tenantAllowCache;

    @Autowired
    public SharedWorkerFallbackPolicy(
            ResourceSchedulerProperties resourceSchedulerProperties,
            ObjectProvider<TenantDirectoryMapper> tenantDirectoryMapperProvider) {
        this(
                resourceSchedulerProperties,
                tenantDirectoryMapperProvider == null ? null : tenantDirectoryMapperProvider.getIfAvailable(),
                Clock.systemUTC());
    }

    public SharedWorkerFallbackPolicy(
            ResourceSchedulerProperties resourceSchedulerProperties,
            TenantDirectoryMapper tenantDirectoryMapper,
            Clock clock) {
        this.resourceSchedulerProperties = resourceSchedulerProperties;
        this.tenantDirectoryMapper = tenantDirectoryMapper;
        Clock effectiveClock = clock == null ? Clock.systemUTC() : clock;
        Instant baseInstant = effectiveClock.instant();
        this.tenantAllowCache = Caffeine.newBuilder()
                .expireAfterWrite(CACHE_TTL)
                .maximumSize(MAX_CACHE_ENTRIES)
                .ticker(() -> Math.max(
                        0L,
                        Duration.between(baseInstant, effectiveClock.instant()).toNanos()))
                .build();
    }

    /** 仅基于平台静态配置构造（供不涉及租户表的单元测试使用）。 */
    public static SharedWorkerFallbackPolicy of(ResourceSchedulerProperties resourceSchedulerProperties) {
        return new SharedWorkerFallbackPolicy(
                resourceSchedulerProperties, (TenantDirectoryMapper) null, Clock.systemUTC());
    }

    /**
     * 解析指定租户可回退的共享池租户 ID；若平台未开启共享池、请求租户本身即共享池或该租户显式关闭了共享池回退，返回 {@code null}。
     */
    public String resolveFallbackTenant(String tenantId) {
        if (!EmptyValues.hasText(tenantId)) {
            return null;
        }
        String fallbackTenant = resourceSchedulerProperties.getSharedTenantFallback();
        if (EmptyValues.isBlank(fallbackTenant) || fallbackTenant.equals(tenantId)) {
            return null;
        }
        if (!isTenantFallbackAllowed(tenantId)) {
            return null;
        }
        return fallbackTenant;
    }

    private boolean isTenantFallbackAllowed(String tenantId) {
        if (tenantDirectoryMapper == null) {
            return true;
        }
        Boolean cached = tenantAllowCache.getIfPresent(tenantId);
        if (cached != null) {
            return cached;
        }
        Boolean dbValue = tenantDirectoryMapper.selectAllowSharedWorkerFallback(tenantId);
        // 列定义为 NOT NULL DEFAULT TRUE；仅当显式为 false 时拒绝回退，未命中行时按默认允许处理以兼容测试夹具。
        boolean allowed = !Boolean.FALSE.equals(dbValue);
        tenantAllowCache.put(tenantId, allowed);
        return allowed;
    }

    public void evictAll() {
        tenantAllowCache.invalidateAll();
    }

    void cleanUpCache() {
        tenantAllowCache.cleanUp();
    }

    long cachedTenantCount() {
        return tenantAllowCache.estimatedSize();
    }
}
