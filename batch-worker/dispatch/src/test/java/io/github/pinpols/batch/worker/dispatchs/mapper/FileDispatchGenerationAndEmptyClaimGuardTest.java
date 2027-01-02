package io.github.pinpols.batch.worker.dispatchs.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.InputStream;
import java.util.List;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.testing.TestPostgresContainers;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.FileDispatchRepository;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.FileDispatchRepository.DispatchAttemptTarget;
import io.github.pinpols.batch.worker.dispatchs.param.FileDispatchReceiptPollClaimByIdsParam;

/**
 * MAP-03 F148 与 D1429 / D1431–1434 回归：回执领取空集合短路与新代际接管后旧写入影响 0 行。
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("F148 & D1429/1431–1434: FileDispatch 空领取短路与代际接管守卫回归")
class FileDispatchGenerationAndEmptyClaimGuardTest {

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
                create table batch.file_dispatch_record (
                    id bigserial primary key,
                    pipeline_instance_id bigint,
                    tenant_id varchar(64) not null,
                    file_id bigint not null,
                    channel_code varchar(128) not null,
                    external_request_id varchar(128),
                    dispatch_status varchar(32) not null,
                    dispatch_attempt integer default 0,
                    receipt_status varchar(32) not null,
                    receipt_code varchar(128),
                    error_code varchar(64),
                    error_message varchar(1024),
                    dispatched_at timestamptz,
                    ack_at timestamptz,
                    receipt_poll_due_at timestamptz,
                    receipt_poll_attempt integer default 0,
                    receipt_poll_claim_token varchar(64),
                    receipt_poll_claim_until timestamptz,
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement1);

        Configuration config = new Configuration(new Environment("it", new JdbcTransactionFactory(), dataSource));
        try (InputStream xml = Resources.getResourceAsStream("mapper/FileDispatchMapper.xml")) {
            new XMLMapperBuilder(xml, config, "mapper/FileDispatchMapper.xml", config.getSqlFragments()).parse();
        }
        sqlSessionFactory = new SqlSessionFactoryBuilder().build(config);
    }

    @Test
    @DisplayName("F148: claimReceiptPollByIds 传 null 或空集合时直接返回空列表，不发出 SQL")
    void shouldShortCircuitEmptyReceiptPollClaimIds() {
        FileDispatchMapper mockMapper = mock(FileDispatchMapper.class);
        FileDispatchRepository repository = new FileDispatchRepository(mockMapper);

        assertThat(repository.claimReceiptPollByIds(null)).isEmpty();
        assertThat(repository.claimReceiptPollByIds(FileDispatchReceiptPollClaimByIdsParam.builder()
                        .ids(List.of())
                        .claimToken("tok-1")
                        .claimLeaseSeconds(30)
                        .build()))
                .isEmpty();

        verify(mockMapper, never()).claimReceiptPollByIds(any());
    }

    @Test
    @DisplayName("D1429 / D1431–1434: 新代际 pipelineInstanceId=200 接管后，旧代际 100 的全部状态回写均影响 0 行")
    void shouldRejectAllStaleGenerationWritesAfterTakeover() {
        String sqlStatement2 = """
                insert into batch.file_dispatch_record
                    (pipeline_instance_id, tenant_id, file_id, channel_code, dispatch_status, dispatch_attempt, receipt_status)
                values
                    (200, 'tenant-a', 501, 'CH_1', 'FAILED', 1, 'FAILED'),
                    (200, 'tenant-b', 501, 'CH_1', 'FAILED', 1, 'FAILED')
                """;
        jdbc.update(sqlStatement2);

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            FileDispatchRepository repo = new FileDispatchRepository(session.getMapper(FileDispatchMapper.class));
            DispatchAttemptTarget staleTarget = new DispatchAttemptTarget("tenant-a", 501L, "CH_1", 100L);
            DispatchAttemptTarget currentTarget = new DispatchAttemptTarget("tenant-a", 501L, "CH_1", 200L);

            // D1429: 旧代际 beginAttempt -> 0 行；当前代际 -> 1 行（进入 CREATED）
            assertThat(repo.beginAttempt(staleTarget)).isZero();
            assertThat(repo.beginAttempt(currentTarget)).isEqualTo(1);

            // D1431: 旧代际 markAttemptFailed -> 0 行
            assertThat(repo.markAttemptFailed(staleTarget, "ERR", "stale")).isZero();

            // D1432: 旧代际 markSent -> 0 行；当前代际 -> 1 行（进入 SENT）
            assertThat(repo.markSent(staleTarget, "ext-stale", null, "PENDING")).isZero();
            assertThat(repo.markSent(currentTarget, "ext-200", null, "PENDING")).isEqualTo(1);

            // D1433: 旧代际 markAcked -> 0 行；当前代际 -> 1 行（进入 ACKED）
            assertThat(repo.markAcked(staleTarget, "rcpt-stale")).isZero();
            assertThat(repo.markAcked(currentTarget, "rcpt-200")).isEqualTo(1);

            // D1434: 旧代际 markFailed -> 0 行，且 tenant-b 同 (file_id, channel_code) 保持原状态 FAILED
            assertThat(repo.markFailed(staleTarget, "ERR", "stale")).isZero();
            assertThat(jdbc.queryForObject(
                            "select dispatch_status from batch.file_dispatch_record where tenant_id = 'tenant-a'",
                            String.class))
                    .isEqualTo("ACKED");
            assertThat(jdbc.queryForObject(
                            "select dispatch_status from batch.file_dispatch_record where tenant_id = 'tenant-b'",
                            String.class))
                    .isEqualTo("FAILED");
        }
    }
}
