package io.github.pinpols.batch.orchestrator.admin.config;

import java.util.function.Supplier;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 清理专用事务执行器：内部持有清理数据源的 TransactionTemplate，不作为 PlatformTransactionManager Bean 暴露，
 * 避免 Spring Boot 主事务管理器自动配置退让。
 */
public class AdminTestDataCleanupTransactionExecutor {

    private final TransactionTemplate repeatableReadTemplate;
    private final TransactionTemplate defaultTemplate;

    public AdminTestDataCleanupTransactionExecutor(DataSource dataSource) {
        DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(dataSource);
        this.repeatableReadTemplate = new TransactionTemplate(transactionManager);
        this.repeatableReadTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.defaultTemplate = new TransactionTemplate(transactionManager);
    }

    public static AdminTestDataCleanupTransactionExecutor forDataSource(DataSource dataSource) {
        return new AdminTestDataCleanupTransactionExecutor(dataSource);
    }

    public <T> T executeRepeatableRead(Supplier<T> action) {
        return repeatableReadTemplate.execute(status -> action.get());
    }

    public <T> T execute(Supplier<T> action) {
        return defaultTemplate.execute(status -> action.get());
    }
}
