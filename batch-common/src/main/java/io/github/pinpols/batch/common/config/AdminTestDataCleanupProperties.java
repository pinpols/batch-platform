package io.github.pinpols.batch.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/**
 * 非生产环境测试数据清理能力开关（{@code batch.admin.test-data-cleanup}）。
 *
 * <p>仅与正向环境白名单配合使用：默认 {@code enabled=false}，生产及未识别 profile 永不装配清理 Bean。
 */
@Data
@ConfigurationProperties(prefix = "batch.admin.test-data-cleanup")
public class AdminTestDataCleanupProperties {

    /** 显式启用开关；全局默认关闭，只有白名单 profile 同时显式开启时才装配。 */
    private boolean enabled = false;

    /** 可选独立清理数据源；未配置 url 时白名单本地/测试环境复用主平台 DataSource。 */
    private CleanupDataSource datasource = new CleanupDataSource();

    @Data
    public static class CleanupDataSource {

        /** 独立清理库 JDBC URL；非空时启用独立小连接池，仅用于清理 Mapper。 */
        private String url;

        private String username;

        private String password;

        /** 清理专用小连接池上限，默认 2。 */
        private int maximumPoolSize = 2;

        private int minimumIdle = 0;

        private long connectionTimeoutMs = 3000L;
    }
}
