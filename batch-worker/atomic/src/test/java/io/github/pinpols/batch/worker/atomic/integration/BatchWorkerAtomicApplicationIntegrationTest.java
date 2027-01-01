package io.github.pinpols.batch.worker.atomic.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import io.github.pinpols.batch.common.mapper.BusinessTenantPlacementMapper;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;
import io.github.pinpols.batch.testing.OrchestratorWireMockSupport;
import io.github.pinpols.batch.worker.atomic.BatchWorkerAtomicApplication;
import io.github.pinpols.batch.worker.atomic.config.AtomicPlatformDataSourceConfiguration;
import io.github.pinpols.batch.worker.atomic.runtime.AtomicExecutorProductionGuard;
import io.github.pinpols.batch.worker.core.mapper.BizTableSchemaMapper;
import io.github.pinpols.batch.worker.core.mapper.PipelineProgressMapper;
import io.github.pinpols.batch.worker.core.mapper.PlatformFileRuntimeMapper;
import io.github.pinpols.batch.worker.core.mapper.StepRegistryMapper;
import io.github.pinpols.batch.worker.core.mapper.runtime.WorkerReportOutboxPgMapper;
import io.github.pinpols.batch.worker.core.support.AbstractWorkerLoop;

/**
 * 专用原子任务 worker context-load 冒烟:验证 worker 能用真实 PG/Kafka(testcontainers)启动 —— consumer / loop /
 * route adapter / datasource / kafka 全部正确装配。executor 默认全关(@ConditionalOnProperty),本测 只验运行时骨架能起来。
 */
@SpringBootTest(
        classes = BatchWorkerAtomicApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("原子 Worker 应用上下文: 真实中间件下的启动装配冒烟")
class BatchWorkerAtomicApplicationIntegrationTest extends AbstractIntegrationTest {

    @DynamicPropertySource
    static void orchestratorStub(DynamicPropertyRegistry registry) {
        OrchestratorWireMockSupport.registerOrchestratorBaseUrls(registry);
    }

    @Autowired
    ApplicationContext applicationContext;

    @Test
    @DisplayName("Worker 注册端口与主服务真实绑定端口一致")
    void shouldRegisterActualBoundPort() {
        Integer boundPort = applicationContext.getEnvironment().getProperty("local.server.port", Integer.class);
        assertThat(boundPort).isNotNull().isPositive();
        assertThat(applicationContext
                        .getBean(AbstractWorkerLoop.class)
                        .ensureStarted()
                        .getPort())
                .isEqualTo(boundPort);
    }

    @Test
    @DisplayName("原子业务库 DataSource 独立于平台库 dataSource 且可连接业务库")
    void shouldProvideSeparateBusinessDataSource() throws Exception {
        DataSource platformDataSource = applicationContext.getBean(
                AtomicPlatformDataSourceConfiguration.PLATFORM_DATA_SOURCE_BEAN, DataSource.class);
        DataSource rawPlatformDataSource = applicationContext.getBean(
                AtomicPlatformDataSourceConfiguration.ATOMIC_PLATFORM_DATA_SOURCE_BEAN, DataSource.class);
        DataSource businessDataSource = applicationContext.getBean("atomicBusinessDataSource", DataSource.class);
        assertThat(businessDataSource).isNotSameAs(platformDataSource);
        assertThat(businessDataSource).isNotSameAs(rawPlatformDataSource);
        try (Connection connection = businessDataSource.getConnection()) {
            assertThat(connection.isValid(2)).isTrue();
        }
        assertThat(applicationContext.getBean(AtomicExecutorProductionGuard.class))
                .isNotNull();
    }

    @Test
    @DisplayName("最小权限边界：仅装配通用运行时 Mapper，不注册任何文件流水线 Mapper")
    void shouldRegisterOnlyRuntimeMappers_andExcludeFilePipelineMappers() {
        assertThat(applicationContext
                        .getBeanProvider(WorkerReportOutboxPgMapper.class)
                        .getIfAvailable())
                .isNotNull();
        assertThat(applicationContext
                        .getBeanProvider(BusinessTenantPlacementMapper.class)
                        .getIfAvailable())
                .isNotNull();
        assertThat(applicationContext.getBeansOfType(PlatformFileRuntimeMapper.class))
                .isEmpty();
        assertThat(applicationContext.getBeansOfType(PipelineProgressMapper.class))
                .isEmpty();
        assertThat(applicationContext.getBeansOfType(StepRegistryMapper.class)).isEmpty();
        assertThat(applicationContext.getBeansOfType(BizTableSchemaMapper.class))
                .isEmpty();
    }
}
