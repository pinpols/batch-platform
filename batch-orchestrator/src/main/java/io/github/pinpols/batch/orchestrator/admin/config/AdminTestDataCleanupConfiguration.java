package io.github.pinpols.batch.orchestrator.admin.config;

import javax.sql.DataSource;

import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import io.github.pinpols.batch.common.config.AdminTestDataCleanupCondition;
import io.github.pinpols.batch.common.config.AdminTestDataCleanupProperties;
import io.github.pinpols.batch.common.config.BatchPgSessionProperties;
import io.github.pinpols.batch.orchestrator.admin.mapper.AdminTestDataCleanupMapper;

/**
 * 测试数据清理独立装配：仅白名单 profile + 显式开关开启时注册清理 Mapper 与专用事务执行器。
 *
 * <p>不向容器暴露第二个 PlatformTransactionManager / SqlSessionTemplate，避免 Spring Boot 与 MyBatis 主自动配置退让；
 * 配置 {@code batch.admin.test-data-cleanup.datasource.url} 时使用独立清理小连接池（Staging/E2E 可切受限 cleanup
 * 角色），未配置时回退复用主平台 DataSource（local/test/e2e）。
 */
@Configuration(proxyBeanMethods = false)
@Conditional(AdminTestDataCleanupCondition.class)
@EnableConfigurationProperties(AdminTestDataCleanupProperties.class)
public class AdminTestDataCleanupConfiguration {

    @Bean(name = "adminTestDataCleanupDataSourceHolder", destroyMethod = "close")
    public AdminTestDataCleanupDataSourceHolder adminTestDataCleanupDataSourceHolder(
            AdminTestDataCleanupProperties properties,
            DataSource primaryDataSource,
            BatchPgSessionProperties pgSessionProperties,
            Environment environment) {
        return AdminTestDataCleanupDataSourceHolder.create(
                properties.getDatasource(), primaryDataSource, pgSessionProperties, environment);
    }

    @Bean(name = "adminTestDataCleanupMapper")
    public AdminTestDataCleanupMapper adminTestDataCleanupMapper(
            @Qualifier("adminTestDataCleanupDataSourceHolder") AdminTestDataCleanupDataSourceHolder dataSourceHolder)
            throws Exception {
        SqlSessionFactoryBean factoryBean = new SqlSessionFactoryBean();
        factoryBean.setDataSource(dataSourceHolder.dataSource());
        factoryBean.setMapperLocations(new PathMatchingResourcePatternResolver()
                .getResources("classpath*:mapper/AdminTestDataCleanupMapper.xml"));
        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        return new SqlSessionTemplate(sqlSessionFactory).getMapper(AdminTestDataCleanupMapper.class);
    }

    @Bean(name = "adminTestDataCleanupTransactionExecutor")
    public AdminTestDataCleanupTransactionExecutor adminTestDataCleanupTransactionExecutor(
            @Qualifier("adminTestDataCleanupDataSourceHolder") AdminTestDataCleanupDataSourceHolder dataSourceHolder) {
        return new AdminTestDataCleanupTransactionExecutor(dataSourceHolder.dataSource());
    }
}
