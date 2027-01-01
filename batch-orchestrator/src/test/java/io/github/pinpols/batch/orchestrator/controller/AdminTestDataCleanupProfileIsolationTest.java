package io.github.pinpols.batch.orchestrator.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import io.github.pinpols.batch.orchestrator.admin.config.AdminTestDataCleanupTransactionExecutor;
import io.github.pinpols.batch.orchestrator.admin.mapper.AdminTestDataCleanupMapper;
import io.github.pinpols.batch.orchestrator.application.service.governance.AdminTestDataCleanupService;
import io.github.pinpols.batch.orchestrator.infrastructure.admin.AdminTestDataCleanupRepository;

/** BE-ARCH-0101：生产/未授权 profile 下 Orchestrator 清理 Bean 不装配，内部 HTTP 端点返回 404。 */
@DisplayName("Orchestrator 测试数据清理正向白名单与默认关闭守卫")
class AdminTestDataCleanupProfileIsolationTest {

    @Test
    @DisplayName("生产 profile 即使显式开启也不注册清理 Bean 且端点 404")
    void shouldNotRegisterCleanupBeansInProd() throws Exception {
        assertCleanupAbsent("prod", "true");
    }

    @Test
    @DisplayName("共享 staging profile 即使显式开启也不注册清理 Bean 且端点 404")
    void shouldNotRegisterCleanupBeansInStaging() throws Exception {
        assertCleanupAbsent("staging", "true");
    }

    @Test
    @DisplayName("白名单 profile 但开关默认关闭时不注册清理 Bean 且端点 404")
    void shouldNotRegisterCleanupBeansWhenSwitchDisabled() throws Exception {
        assertCleanupAbsent("test", "false");
    }

    @Test
    @DisplayName("未知 profile 即使显式开启也不注册清理 Bean 且端点 404")
    void shouldNotRegisterCleanupBeansForUnknownProfile() throws Exception {
        assertCleanupAbsent("unknown-env", "true");
    }

    @Test
    @DisplayName("白名单 profile 且显式开启时端点可用")
    void shouldExposeCleanupEndpointWhenWhitelistedAndEnabled() throws Exception {
        try (AnnotationConfigWebApplicationContext context = newContext("e2e", "true")) {
            assertThat(context.getBeanNamesForType(AdminTestDataCleanupController.class))
                    .hasSize(1);
            assertThat(context.getBeanNamesForType(AdminTestDataCleanupService.class))
                    .hasSize(1);
            assertThat(context.getBeanNamesForType(AdminTestDataCleanupRepository.class))
                    .hasSize(1);
            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
            mockMvc.perform(delete("/internal/admin/test-data").param("prefix", "e2e"))
                    .andExpect(status().isOk());
        }
    }

    private static void assertCleanupAbsent(String profile, String enabled) throws Exception {
        try (AnnotationConfigWebApplicationContext context = newContext(profile, enabled)) {
            assertThat(context.getBeanNamesForType(AdminTestDataCleanupController.class))
                    .isEmpty();
            assertThat(context.getBeanNamesForType(AdminTestDataCleanupService.class))
                    .isEmpty();
            assertThat(context.getBeanNamesForType(AdminTestDataCleanupRepository.class))
                    .isEmpty();
            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
            mockMvc.perform(delete("/internal/admin/test-data").param("prefix", "e2e"))
                    .andExpect(status().isNotFound());
        }
    }

    private static AnnotationConfigWebApplicationContext newContext(String profile, String enabled) {
        AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getEnvironment().setActiveProfiles(profile);
        context.getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource(
                        "test-override", Map.of("batch.admin.test-data-cleanup.enabled", enabled)));
        context.register(TestConfig.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({
        AdminTestDataCleanupController.class,
        AdminTestDataCleanupService.class,
        AdminTestDataCleanupRepository.class
    })
    static class TestConfig {

        @Bean
        AdminTestDataCleanupMapper adminTestDataCleanupMapper() {
            AdminTestDataCleanupMapper mapper = mock(AdminTestDataCleanupMapper.class);
            when(mapper.findWorkflowRunIdsByPrefix(any())).thenReturn(List.of());
            when(mapper.findTriggerRequestIdsByPrefix(any())).thenReturn(List.of());
            when(mapper.findOutboxEventsByPrefix(any())).thenReturn(List.of());
            when(mapper.hasAmbiguousJobInstanceIds(any())).thenReturn(false);
            when(mapper.cleanupByPrefix(any(), any())).thenReturn(0);
            when(mapper.cleanupByTenantIds(any(), any())).thenReturn(0);
            return mapper;
        }

        @Bean
        AdminTestDataCleanupTransactionExecutor adminTestDataCleanupTransactionExecutor() {
            AdminTestDataCleanupTransactionExecutor executor = mock(AdminTestDataCleanupTransactionExecutor.class);
            when(executor.executeRepeatableRead(any()))
                    .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
            when(executor.execute(any())).thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
            return executor;
        }
    }
}
