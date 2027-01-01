package io.github.pinpols.batch.console.domain.ops.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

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

import io.github.pinpols.batch.console.application.ops.ConsoleOrchestratorPort;
import io.github.pinpols.batch.console.domain.ops.application.ConsoleAdminTestDataApplicationService;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/** BE-ARCH-0101：生产/未授权 profile 下测试数据清理 Bean 不装配，HTTP 端点返回 404。 */
@DisplayName("Console 测试数据清理正向白名单与默认关闭守卫")
class ConsoleAdminTestDataProfileIsolationTest {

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
        assertCleanupAbsent("custom-prod", "true");
    }

    @Test
    @DisplayName("白名单 profile 且显式开启时端点可用")
    void shouldExposeCleanupEndpointWhenWhitelistedAndEnabled() throws Exception {
        try (AnnotationConfigWebApplicationContext context = newContext("e2e", "true")) {
            assertThat(context.getBeanNamesForType(ConsoleAdminTestDataController.class))
                    .hasSize(1);
            assertThat(context.getBeanNamesForType(ConsoleAdminTestDataApplicationService.class))
                    .hasSize(1);
            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
            mockMvc.perform(delete("/api/console/admin/test-data").param("prefix", "e2e"))
                    .andExpect(status().isOk());
        }
    }

    private static void assertCleanupAbsent(String profile, String enabled) throws Exception {
        try (AnnotationConfigWebApplicationContext context = newContext(profile, enabled)) {
            assertThat(context.getBeanNamesForType(ConsoleAdminTestDataController.class))
                    .isEmpty();
            assertThat(context.getBeanNamesForType(ConsoleAdminTestDataApplicationService.class))
                    .isEmpty();
            MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
            mockMvc.perform(delete("/api/console/admin/test-data").param("prefix", "e2e"))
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
    @Import({ConsoleAdminTestDataController.class, ConsoleAdminTestDataApplicationService.class})
    static class TestConfig {

        @Bean
        ConsoleRequestMetadataResolver consoleRequestMetadataResolver() {
            return mock(ConsoleRequestMetadataResolver.class);
        }

        @Bean
        ConsoleResponseFactory consoleResponseFactory(ConsoleRequestMetadataResolver resolver) {
            return new ConsoleResponseFactory(resolver);
        }

        @Bean
        ConsoleOrchestratorPort consoleOrchestratorPort() {
            ConsoleOrchestratorPort port = mock(ConsoleOrchestratorPort.class);
            when(port.adminTestDataCleanupByPrefix("e2e")).thenReturn(Map.of("job_definition", 1));
            return port;
        }
    }
}
