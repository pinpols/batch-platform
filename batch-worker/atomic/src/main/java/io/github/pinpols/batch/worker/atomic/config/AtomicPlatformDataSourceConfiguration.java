package io.github.pinpols.batch.worker.atomic.config;

import java.util.Set;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.BatchPgSessionProperties;
import io.github.pinpols.batch.worker.core.config.WorkerDataSourceSupport;

/**
 * 原子 Worker 平台数据源，对外保持 {@code dataSource} 名称（claim/lease/report、{@code WorkerReportOutboxBackendGuard}
 * 与 guard 的平台库 bean 契约）。
 *
 * <p>同时存在 {@code atomicBusinessDataSource} 后，Spring Boot 的 DataSourceAutoConfiguration 会因已有 DataSource bean 回退，
 * 因此平台库必须在此显式装配。底层池 {@code atomicPlatformDataSource} 已由 {@link WorkerDataSourceSupport} 应用
 * pg-session；{@code dataSource} 返回 {@link DelegatingDataSource}，避免 {@code BatchPgSessionAutoConfiguration} 对
 * beanName=dataSource 的 HikariDataSource 二次应用导致已 sealed 配置报错。
 */
@Configuration(value = "atomicWorkerPlatformDataSourceConfiguration", proxyBeanMethods = false)
@EnableConfigurationProperties(DataSourceProperties.class)
@RequiredArgsConstructor
public class AtomicPlatformDataSourceConfiguration {

    /** 对外保持的平台库主数据源 bean 名（claim/lease/report 与 guard 契约）。 */
    public static final String PLATFORM_DATA_SOURCE_BEAN = "dataSource";

    /** 底层平台库 HikariDataSource bean 名，同样指向平台库，原子任务不得使用。 */
    public static final String ATOMIC_PLATFORM_DATA_SOURCE_BEAN = "atomicPlatformDataSource";

    /** 所有已知平台库数据源 bean 名集合，供生产隔离守卫统一拦截。 */
    public static final Set<String> PLATFORM_DATA_SOURCE_BEANS =
            Set.of(PLATFORM_DATA_SOURCE_BEAN, ATOMIC_PLATFORM_DATA_SOURCE_BEAN);

    private final BatchPgSessionProperties pgSessionProperties;
    private final Environment environment;

    @Bean(name = "atomicPlatformHikariConfig")
    @ConfigurationProperties("spring.datasource.hikari")
    public HikariConfig atomicPlatformHikariConfig() {
        return new HikariConfig();
    }

    @Bean(name = ATOMIC_PLATFORM_DATA_SOURCE_BEAN, destroyMethod = "close")
    public HikariDataSource atomicPlatformDataSource(
            DataSourceProperties properties, @Qualifier("atomicPlatformHikariConfig") HikariConfig hikariConfig) {
        return (HikariDataSource) WorkerDataSourceSupport.buildPlatformDataSource(
                properties, hikariConfig, pgSessionProperties, environment, "batch-worker-atomic");
    }

    @Bean(name = PLATFORM_DATA_SOURCE_BEAN)
    @Primary
    public DataSource dataSource(@Qualifier(ATOMIC_PLATFORM_DATA_SOURCE_BEAN) DataSource atomicPlatformDataSource) {
        return new DelegatingDataSource(atomicPlatformDataSource);
    }
}
