package io.github.pinpols.batch.worker.core.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.io.InputStream;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import javax.sql.DataSource;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.testing.TestPostgresContainers;
import io.github.pinpols.batch.worker.core.infrastructure.checkpoint.DefaultProcessingPositionStore;
import io.github.pinpols.batch.worker.core.infrastructure.checkpoint.ProcessingStage;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * MAP-03 D1363 回归：PipelineProgressMapper.deleteByInstanceAndStage 代际围栏测试。
 *
 * <p>验证并发接管后（pipeline_instance.started_at 已推进到新认领时间），旧认领携带过期的
 * {@code expectedStartedAt} 删除位点时影响 0 行，不会误删新代际位点。
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("D1363: PipelineProgressMapper.deleteByInstanceAndStage 代际围栏回归")
class PipelineProgressGenerationGuardIntegrationTest {

    @Container
    private static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create();

    private JdbcTemplate jdbc;
    private SqlSessionFactory sqlSessionFactory;

    @BeforeEach
    void setUp() throws Exception {
        DataSource dataSource =
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("drop schema if exists batch cascade");
        jdbc.execute("create schema batch");
        String sqlStatement1 = """
                create table batch.pipeline_instance (
                    id bigint primary key,
                    tenant_id varchar(64) not null,
                    started_at timestamptz not null
                )
                """;
        jdbc.execute(sqlStatement1);
        String sqlStatement2 = """
                create table batch.pipeline_progress (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    pipeline_instance_id bigint not null,
                    stage varchar(32) not null,
                    position_marker varchar(256),
                    processed_count bigint default 0,
                    completed boolean default false,
                    completed_at timestamptz,
                    created_at timestamptz default now(),
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement2);

        Configuration config = new Configuration(new Environment("it", new JdbcTransactionFactory(), dataSource));
        try (InputStream xml = Resources.getResourceAsStream("mapper/PipelineProgressMapper.xml")) {
            new XMLMapperBuilder(xml, config, "mapper/PipelineProgressMapper.xml", config.getSqlFragments()).parse();
        }
        sqlSessionFactory = new SqlSessionFactoryBuilder().build(config);
    }

    @Test
    @DisplayName("过期 expectedStartedAt 影响 0 行，匹配当前代际时仅删本租户本阶段位点")
    void shouldRejectStaleGenerationDeleteAndAllowCurrentGeneration() {
        OffsetDateTime staleStartedAt = OffsetDateTime.of(2027, 1, 2, 10, 0, 0, 0, ZoneOffset.UTC);
        OffsetDateTime currentStartedAt = OffsetDateTime.of(2027, 1, 2, 10, 5, 0, 0, ZoneOffset.UTC);

        jdbc.update(
                "insert into batch.pipeline_instance (id, tenant_id, started_at) values (1001, 'tenant-a', ?), (1002, 'tenant-b', ?)",
                currentStartedAt,
                currentStartedAt);
        String sqlStatement3 = """
                insert into batch.pipeline_progress (tenant_id, pipeline_instance_id, stage, position_marker, processed_count)
                values ('tenant-a', 1001, 'GENERATE', 'new-gen-marker', 50),
                       ('tenant-a', 1001, 'LOAD', 'other-stage', 10),
                       ('tenant-b', 1002, 'GENERATE', 'other-tenant', 20)
                """;
        jdbc.update(sqlStatement3);

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            PipelineProgressMapper mapper = session.getMapper(PipelineProgressMapper.class);
            @SuppressWarnings("unchecked")
            ObjectProvider<MeterRegistry> emptyRegistry = mock(ObjectProvider.class);
            DefaultProcessingPositionStore store = new DefaultProcessingPositionStore(mapper, emptyRegistry);

            // 旧认领携带过期 started_at -> 影响 0 行，新代际位点完整保留
            int staleDeleted = mapper.deleteByInstanceAndStage("tenant-a", 1001L, "GENERATE", staleStartedAt);
            assertThat(staleDeleted).isZero();
            store.deleteStage("tenant-a", 1001L, ProcessingStage.GENERATE, staleStartedAt);
            assertThat(jdbc.queryForObject(
                            "select count(*) from batch.pipeline_progress where tenant_id = 'tenant-a' and stage = 'GENERATE'",
                            Integer.class))
                    .isEqualTo(1);

            // 跨租户 -> 影响 0 行
            assertThat(mapper.deleteByInstanceAndStage("tenant-b", 1001L, "GENERATE", currentStartedAt))
                    .isZero();

            // 匹配当前代际 -> 仅删 tenant-a 的 GENERATE，保留 LOAD 和 tenant-b
            int currentDeleted = mapper.deleteByInstanceAndStage("tenant-a", 1001L, "GENERATE", currentStartedAt);
            assertThat(currentDeleted).isEqualTo(1);
            assertThat(jdbc.queryForObject(
                            "select count(*) from batch.pipeline_progress where tenant_id = 'tenant-a' and stage = 'LOAD'",
                            Integer.class))
                    .isEqualTo(1);
            assertThat(jdbc.queryForObject(
                            "select count(*) from batch.pipeline_progress where tenant_id = 'tenant-b' and stage = 'GENERATE'",
                            Integer.class))
                    .isEqualTo(1);
        }
    }
}
