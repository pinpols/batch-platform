package io.github.pinpols.batch.worker.atomic.config;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import com.zaxxer.hikari.HikariConfig;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.ApplicationNameProvider;
import io.github.pinpols.batch.common.config.BatchPgSessionProperties;
import io.github.pinpols.batch.common.config.BusinessDataSourceProperties;
import io.github.pinpols.batch.common.config.BusinessRoutingProperties;
import io.github.pinpols.batch.common.mapper.BusinessTenantPlacementMapper;
import io.github.pinpols.batch.worker.core.config.WorkerDataSourceSupport;

/**
 * 原子 Worker 业务库数据源（{@code atomicBusinessDataSource}），供 SQL / stored-proc 执行器使用。
 *
 * <p>原子任务只能连接业务库，不能回落到平台库 {@code dataSource}；{@code AtomicExecutorProductionGuard} 要求执行器显式配置
 * {@code data-source-bean-name} 且白名单不得包含平台库 bean。本配置复用 {@link WorkerDataSourceSupport} 的统一业务库装配逻辑。
 */
@Configuration(value = "atomicWorkerBusinessDataSourceConfiguration", proxyBeanMethods = false)
@EnableConfigurationProperties({BusinessDataSourceProperties.class, BusinessRoutingProperties.class})
@RequiredArgsConstructor
public class AtomicBusinessDataSourceConfiguration {

    private final BatchPgSessionProperties pgSessionProperties;
    private final Environment environment;

    @Bean(name = "atomicBusinessHikariConfig")
    @ConfigurationProperties("batch.datasource.business.hikari")
    public HikariConfig atomicBusinessHikariConfig() {
        return new HikariConfig();
    }

    @Bean(name = "atomicBusinessDataSource", destroyMethod = "close")
    public DataSource atomicBusinessDataSource(
            BusinessDataSourceProperties properties,
            BusinessRoutingProperties routingProperties,
            BusinessTenantPlacementMapper placementMapper,
            @Qualifier("atomicBusinessHikariConfig") HikariConfig hikariConfig) {
        String appName = ApplicationNameProvider.resolve(environment, "batch-worker-atomic");
        return WorkerDataSourceSupport.buildBusinessDataSource(
                hikariConfig, properties, pgSessionProperties, routingProperties, placementMapper, appName);
    }
}
