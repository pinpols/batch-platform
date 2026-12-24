package io.github.pinpols.batch.console.application.observability;

import java.time.Duration;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.contract.request.system.UpdateFestiveConfigRequest;
import io.github.pinpols.batch.console.application.contract.response.FestiveConfigResponse;
import io.github.pinpols.batch.console.domain.ops.entity.PlatformFestiveConfigEntity;
import io.github.pinpols.batch.console.domain.ops.mapper.PlatformFestiveConfigMapper;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;

/**
 * 平台全站节日氛围总开关服务。
 *
 * <p>跨所有租户与登录页生效，默认开启；读路径走 Redis 缓存（TTL 5 分钟），管理员更新后立即失效缓存。
 * 查库异常时静默降级返回默认开启，不阻塞登录页或业务首屏。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConsoleFestiveConfigService {

    static final String CACHE_KEY = "system:festive-config";
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);
    private static final String DEFAULT_OPERATOR = "console-admin";

    private final PlatformFestiveConfigMapper mapper;
    private final ConsoleQueryCacheService cacheService;

    public FestiveConfigResponse current() {
        return cacheService.getOrLoad(CACHE_KEY, CACHE_TTL, FestiveConfigResponse.class, this::loadFromStore);
    }

    @Transactional
    public FestiveConfigResponse update(UpdateFestiveConfigRequest request) {
        boolean enabled = Boolean.TRUE.equals(request.enabled());
        String operator = resolveOperator();
        mapper.upsertSingleton(enabled, operator);
        cacheService.evictByPrefix(CACHE_KEY);
        return loadFromStore();
    }

    private FestiveConfigResponse loadFromStore() {
        try {
            PlatformFestiveConfigEntity entity = mapper.selectSingleton();
            if (entity == null) {
                return FestiveConfigResponse.defaultEnabled();
            }
            return new FestiveConfigResponse(entity.isEnabled(), entity.getUpdatedBy(), entity.getUpdatedAt());
        } catch (RuntimeException ex) {
            log.warn("读取全站节日氛围总开关失败，降级使用默认开启", ex);
            return FestiveConfigResponse.defaultEnabled();
        }
    }

    private static String resolveOperator() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return DEFAULT_OPERATOR;
        }
        if (auth.getPrincipal() instanceof ConsolePrincipal principal && EmptyValues.hasText(principal.username())) {
            return principal.username();
        }
        if (EmptyValues.hasText(auth.getName())) {
            return auth.getName();
        }
        return DEFAULT_OPERATOR;
    }
}
