package io.github.pinpols.batch.console.domain.ops.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.console.application.contract.request.system.UpdateFestiveConfigRequest;
import io.github.pinpols.batch.console.application.contract.response.FestiveConfigResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleFestiveConfigService;
import io.github.pinpols.batch.console.domain.ops.entity.PlatformFestiveConfigEntity;
import io.github.pinpols.batch.console.domain.ops.mapper.PlatformFestiveConfigMapper;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@DisplayName("平台全站节日氛围总开关接口与缓存收敛")
class ConsoleFestiveConfigControllerTest {

    private PlatformFestiveConfigMapper mapper;
    private ConsoleQueryCacheService cacheService;
    private ConsoleFestiveConfigController controller;

    @BeforeEach
    void setUp() {
        mapper = mock(PlatformFestiveConfigMapper.class);
        cacheService = mock(ConsoleQueryCacheService.class);
        when(cacheService.getOrLoad(any(), any(), eq(FestiveConfigResponse.class), any()))
                .thenAnswer(inv -> {
                    Supplier<FestiveConfigResponse> loader = inv.getArgument(3);
                    return loader.get();
                });
        ConsoleFestiveConfigService service = new ConsoleFestiveConfigService(mapper, cacheService);
        controller = new ConsoleFestiveConfigController(
                service, new ConsoleResponseFactory(new ConsoleRequestMetadataResolver(new MockHttpServletRequest())));
    }

    @Test
    @DisplayName("数据库无记录时默认返回全站开启")
    void shouldDefaultEnabledWhenRowMissing() {
        when(mapper.selectSingleton()).thenReturn(null);
        CommonResponse<FestiveConfigResponse> resp = controller.get();
        assertThat(resp.data()).isNotNull();
        assertThat(resp.data().enabled()).isTrue();
    }

    @Test
    @DisplayName("管理员切换开关写入数据库并主动失效 Redis 缓存")
    void shouldPersistAndEvictCacheOnAdminUpdate() {
        PlatformFestiveConfigEntity entity = new PlatformFestiveConfigEntity();
        entity.setId(1);
        entity.setEnabled(false);
        entity.setUpdatedBy("admin");
        entity.setUpdatedAt(Instant.parse("2026-12-24T00:00:00Z"));
        when(mapper.selectSingleton()).thenReturn(entity);

        CommonResponse<FestiveConfigResponse> resp = controller.update(new UpdateFestiveConfigRequest(false));

        verify(mapper).upsertSingleton(eq(false), any());
        verify(cacheService).evictByPrefix("system:festive-config");
        assertThat(resp.data().enabled()).isFalse();
        assertThat(resp.data().updatedBy()).isEqualTo("admin");
    }

    @Test
    @DisplayName("数据库异常时静默降级为默认开启，不阻塞登录页")
    void shouldFallbackGracefullyOnDatabaseFailure() {
        when(mapper.selectSingleton()).thenThrow(new RuntimeException("db down"));
        CommonResponse<FestiveConfigResponse> resp = controller.get();
        assertThat(resp.data().enabled()).isTrue();
    }
}
