package io.github.pinpols.batch.console.domain.ops.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.console.application.contract.request.system.UpdateFestiveConfigRequest;
import io.github.pinpols.batch.console.application.contract.response.FestiveConfigResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleFestiveConfigService;
import io.github.pinpols.batch.console.domain.ops.entity.PlatformFestiveConfigEntity;
import io.github.pinpols.batch.console.domain.ops.mapper.PlatformFestiveConfigMapper;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;
import io.github.pinpols.batch.console.support.web.Idempotent;

@DisplayName("平台全站节日氛围总开关接口、操作人解析与缓存收敛")
class ConsoleFestiveConfigControllerTest {

    private PlatformFestiveConfigMapper mapper;
    private ConsoleQueryCacheService cacheService;
    private ConsoleFestiveConfigController controller;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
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

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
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
    @DisplayName("管理员切换开关优先提取 ConsolePrincipal.username 并主动失效 Redis 缓存")
    void shouldExtractConsolePrincipalUsernameAndEvictCacheOnAdminUpdate() {
        ConsolePrincipal principal = new ConsolePrincipal("ops-alice", "t1", Set.of("ROLE_ADMIN"));
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        principal, null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));

        PlatformFestiveConfigEntity entity = new PlatformFestiveConfigEntity();
        entity.setId(1);
        entity.setEnabled(false);
        entity.setUpdatedBy("ops-alice");
        entity.setUpdatedAt(Instant.parse("2026-12-24T00:00:00Z"));
        when(mapper.selectSingleton()).thenReturn(entity);

        CommonResponse<FestiveConfigResponse> resp = controller.update(new UpdateFestiveConfigRequest(false));

        verify(mapper).upsertSingleton(false, "ops-alice");
        verify(cacheService).evictByPrefix("system:festive-config");
        assertThat(resp.data().enabled()).isFalse();
        assertThat(resp.data().updatedBy()).isEqualTo("ops-alice");
    }

    @Test
    @DisplayName("非 ConsolePrincipal 认证上下文回退读取 Authentication.getName")
    void shouldFallbackToAuthenticationNameWhenPrincipalIsNotConsolePrincipal() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "legacy-admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        when(mapper.selectSingleton()).thenReturn(null);

        controller.update(new UpdateFestiveConfigRequest(true));

        verify(mapper).upsertSingleton(true, "legacy-admin");
    }

    @Test
    @DisplayName("认证上下文为空或用户名为空白时回退默认操作人 console-admin")
    void shouldFallbackToDefaultOperatorWhenAuthMissingOrBlank() {
        when(mapper.selectSingleton()).thenReturn(null);

        controller.update(new UpdateFestiveConfigRequest(false));
        verify(mapper).upsertSingleton(false, "console-admin");

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "   ", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        controller.update(new UpdateFestiveConfigRequest(true));
        verify(mapper).upsertSingleton(true, "console-admin");
    }

    @Test
    @DisplayName("数据库异常时静默降级为默认开启，不阻塞登录页")
    void shouldFallbackGracefullyOnDatabaseFailure() {
        when(mapper.selectSingleton()).thenThrow(new RuntimeException("db down"));
        CommonResponse<FestiveConfigResponse> resp = controller.get();
        assertThat(resp.data().enabled()).isTrue();
    }

    @Test
    @DisplayName("写接口声明管理员鉴权与幂等保护，读接口保持匿名可读以支持登录页")
    void shouldDeclareAdminAuthAndIdempotencyOnWriteEndpointOnly() throws NoSuchMethodException {
        Method updateMethod =
                ConsoleFestiveConfigController.class.getMethod("update", UpdateFestiveConfigRequest.class);
        PreAuthorize preAuthorize = updateMethod.getAnnotation(PreAuthorize.class);
        assertThat(preAuthorize).isNotNull();
        assertThat(preAuthorize.value()).contains("ADMIN");
        assertThat(updateMethod.getAnnotation(Idempotent.class)).isNotNull();

        Method getMethod = ConsoleFestiveConfigController.class.getMethod("get");
        assertThat(getMethod.getAnnotation(PreAuthorize.class)).isNull();
    }
}
