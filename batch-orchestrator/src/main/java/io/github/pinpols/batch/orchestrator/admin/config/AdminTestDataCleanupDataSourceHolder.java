package io.github.pinpols.batch.orchestrator.admin.config;

import javax.sql.DataSource;

import org.springframework.core.env.Environment;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import io.github.pinpols.batch.common.config.AdminTestDataCleanupProperties.CleanupDataSource;
import io.github.pinpols.batch.common.config.ApplicationNameProvider;
import io.github.pinpols.batch.common.config.BatchPgSessionProperties;
import io.github.pinpols.batch.common.config.HikariPgSessionSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;

/** 清理专用数据源持有者：配置了独立 URL 时创建小连接池，否则复用主平台数据源。 */
final class AdminTestDataCleanupDataSourceHolder implements AutoCloseable {

    private final DataSource dataSource;
    private final HikariDataSource ownedDataSource;

    private AdminTestDataCleanupDataSourceHolder(DataSource dataSource, HikariDataSource ownedDataSource) {
        this.dataSource = dataSource;
        this.ownedDataSource = ownedDataSource;
    }

    static AdminTestDataCleanupDataSourceHolder create(
            CleanupDataSource properties,
            DataSource primaryDataSource,
            BatchPgSessionProperties pgSessionProperties,
            Environment environment) {
        if (EmptyValues.isBlank(properties.getUrl())) {
            return new AdminTestDataCleanupDataSourceHolder(primaryDataSource, null);
        }
        HikariConfig hikariConfig = new HikariConfig();
        hikariConfig.setJdbcUrl(properties.getUrl());
        hikariConfig.setUsername(properties.getUsername());
        hikariConfig.setPassword(properties.getPassword());
        hikariConfig.setMaximumPoolSize(properties.getMaximumPoolSize());
        hikariConfig.setMinimumIdle(properties.getMinimumIdle());
        hikariConfig.setConnectionTimeout(properties.getConnectionTimeoutMs());
        hikariConfig.setPoolName("admin-test-data-cleanup");
        HikariPgSessionSupport.applyPlatform(
                hikariConfig,
                pgSessionProperties,
                ApplicationNameProvider.resolve(environment, "batch-orchestrator") + "-cleanup");
        HikariDataSource dataSource = new HikariDataSource(hikariConfig);
        return new AdminTestDataCleanupDataSourceHolder(dataSource, dataSource);
    }

    DataSource dataSource() {
        return dataSource;
    }

    @Override
    public void close() {
        if (ownedDataSource != null) {
            ownedDataSource.close();
        }
    }
}
