package io.github.pinpols.batch.worker.core.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.testing.TestPostgresContainers;
import io.github.pinpols.batch.worker.core.mapper.StepRegistryMapper;

@Testcontainers(disabledWithoutDocker = true)
@DisplayName("StepRegistry 多副本并发启动注册（真实 PG 19 验证）")
class StepRegistryConcurrentStartupIntegrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = TestPostgresContainers.platform();

    private record DummyStep(String code) {}

    @Test
    @DisplayName("6 个 Worker 副本并发刷新同一 module 时不发生唯一键冲突或死锁且最终目录完整")
    void shouldSerializeConcurrentModuleRefreshWithoutUniqueViolationOrDeadlock_onRealPostgres19() throws Exception {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());

        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS batch");
        String createTableSql = """
                CREATE TABLE IF NOT EXISTS batch.step_registry (
                    id bigserial PRIMARY KEY,
                    module varchar(32) NOT NULL,
                    impl_code varchar(128) NOT NULL,
                    impl_class varchar(256) NOT NULL,
                    registered_at timestamptz NOT NULL DEFAULT current_timestamp,
                    last_seen_at timestamptz NOT NULL DEFAULT current_timestamp,
                    CONSTRAINT uk_step_registry_module_code UNIQUE (module, impl_code)
                )
                """;
        jdbc.execute(createTableSql);
        jdbc.execute("TRUNCATE TABLE batch.step_registry");

        Configuration configuration = new Configuration(
                new Environment("pg19-step-registry", new SpringManagedTransactionFactory(), dataSource));
        try (InputStream xml = Resources.getResourceAsStream("mapper/StepRegistryMapper.xml")) {
            new XMLMapperBuilder(xml, configuration, "mapper/StepRegistryMapper.xml", configuration.getSqlFragments())
                    .parse();
        }
        SqlSessionFactory sqlSessionFactory = new SqlSessionFactoryBuilder().build(configuration);
        SqlSessionTemplate sqlSessionTemplate = new SqlSessionTemplate(sqlSessionFactory);
        StepRegistryMapper mapper = sqlSessionTemplate.getMapper(StepRegistryMapper.class);
        DataSourceTransactionManager txManager = new DataSourceTransactionManager(dataSource);

        StaticApplicationContext ctx = new StaticApplicationContext();
        List<String> codes = List.of("EXPORT_A", "EXPORT_B", "EXPORT_C", "EXPORT_D", "EXPORT_E");
        for (String code : codes) {
            ctx.getBeanFactory().registerSingleton("step_" + code, new DummyStep(code));
        }
        ctx.refresh();

        AbstractStepBeanRegistrar<DummyStep> registrar = new AbstractStepBeanRegistrar<>(
                ctx,
                mapper,
                txManager,
                "EXPORT",
                List.of(new AbstractStepBeanRegistrar.BeanTypeBinding<>(DummyStep.class, DummyStep::code))) {};
        int replicas = 6;
        int rounds = 5;
        AtomicInteger failures = new AtomicInteger(0);
        List<Throwable> errors = new ArrayList<>();
        ExecutorService pool = Executors.newFixedThreadPool(replicas);
        try {
            for (int r = 0; r < rounds; r++) {
                CountDownLatch ready = new CountDownLatch(replicas);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < replicas; i++) {
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        try {
                            start.await();
                            registrar.registerStepBeansOnStartup();
                        } catch (Throwable ex) {
                            failures.incrementAndGet();
                            synchronized (errors) {
                                errors.add(ex);
                            }
                        }
                    }));
                }
                ready.await();
                start.countDown();
                for (Future<?> f : futures) {
                    f.get();
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(failures.get()).as("errors=%s", errors).isZero();
        Integer count =
                jdbc.queryForObject("SELECT count(*) FROM batch.step_registry WHERE module = 'EXPORT'", Integer.class);
        assertThat(count).isEqualTo(codes.size());

        // 直接在并发事务中不吞异常地执行 acquireModuleLock + delete + insert，证明零 23505 / 40P01 SQL 错误。
        AtomicInteger rawSqlFailures = new AtomicInteger(0);
        List<Throwable> rawSqlErrors = new ArrayList<>();
        ExecutorService rawPool = Executors.newFixedThreadPool(replicas);
        try {
            for (int r = 0; r < rounds; r++) {
                CountDownLatch ready = new CountDownLatch(replicas);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < replicas; i++) {
                    futures.add(rawPool.submit(() -> {
                        ready.countDown();
                        try {
                            start.await();
                            TransactionTemplate tx = new TransactionTemplate(txManager);
                            tx.executeWithoutResult(status -> {
                                mapper.acquireModuleLock("EXPORT");
                                mapper.deleteByModule("EXPORT");
                                for (String code : codes) {
                                    mapper.insertEntry("EXPORT", code, DummyStep.class.getName());
                                }
                            });
                        } catch (Throwable ex) {
                            rawSqlFailures.incrementAndGet();
                            synchronized (rawSqlErrors) {
                                rawSqlErrors.add(ex);
                            }
                        }
                    }));
                }
                ready.await();
                start.countDown();
                for (Future<?> f : futures) {
                    f.get();
                }
            }
        } finally {
            rawPool.shutdownNow();
        }
        assertThat(rawSqlFailures.get()).as("rawSqlErrors=%s", rawSqlErrors).isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM batch.step_registry WHERE module = 'EXPORT'", Integer.class))
                .isEqualTo(codes.size());
    }
}
