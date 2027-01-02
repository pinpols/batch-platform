package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.console.domain.job.entity.JobInstanceEntity;
import io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper;
import io.github.pinpols.batch.console.domain.job.service.ConsoleSelfServiceJobService;
import io.github.pinpols.batch.console.domain.job.service.ConsoleSelfServiceJobService.CompensationParam;
import io.github.pinpols.batch.console.shared.approval.OrchestratorApprovalClient;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.testing.TestPostgresContainers;

@DisplayName("JobInstanceMapper.selectByInstanceNos: 真实 PostgreSQL 空集保护、租户隔离、排序与自助补偿单值路径")
class JobInstanceBatchStatusMapperIntegrationTest {

    private static final PostgreSQLContainer POSTGRES = TestPostgresContainers.platform();
    private static SqlSessionFactory sessionFactory;

    @BeforeAll
    static void initialize() throws Exception {
        POSTGRES.start();
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        String schemaSql = """
                CREATE SCHEMA batch;
                CREATE TABLE batch.trigger_request (
                  id bigint,
                  tenant_id text,
                  trigger_type text,
                  parent_workflow_run_id bigint
                );
                CREATE TABLE batch.workflow_run (
                  id bigint,
                  tenant_id text,
                  trigger_request_id bigint
                );
                CREATE TABLE batch.job_partition (
                  id bigint,
                  tenant_id text,
                  job_instance_id bigint,
                  job_instance_biz_date date,
                  partition_status text
                );
                CREATE TABLE batch.job_instance (
                  id bigint,
                  tenant_id text,
                  job_code text,
                  instance_no text,
                  biz_date date,
                  trigger_type text,
                  instance_status text,
                  batch_no text,
                  operator_id text,
                  rerun_flag boolean,
                  retry_flag boolean,
                  rerun_reason text,
                  related_file_id bigint,
                  parent_instance_id bigint,
                  queue_code text,
                  worker_group text,
                  priority integer,
                  trace_id text,
                  params_snapshot text,
                  high_water_mark_in text,
                  high_water_mark_out text,
                  result_summary text,
                  deadline_at timestamptz,
                  expected_duration_seconds integer,
                  sla_alerted_at timestamptz,
                  started_at timestamptz,
                  execution_started_at timestamptz,
                  finished_at timestamptz,
                  dry_run boolean,
                  failure_class text,
                  dedup_key text,
                  run_attempt integer,
                  trigger_request_id bigint
                );
                """;
        jdbc.execute(schemaSql);
        String fixtureSql = """
                INSERT INTO batch.job_instance
                  (id, tenant_id, job_code, instance_no, biz_date, trigger_type, instance_status, dry_run, run_attempt)
                VALUES
                  (101, 'tenant-a', 'JOB_A', 'INS-001', DATE '2027-01-02', 'MANUAL', 'SUCCESS', false, 1),
                  (105, 'tenant-a', 'JOB_B', 'INS-002', DATE '2027-01-02', 'SCHEDULED', 'RUNNING', false, 1),
                  (109, 'tenant-a', 'JOB_C', 'INS-003', DATE '2027-01-02', 'MANUAL', 'FAILED', false, 1),
                  (201, 'tenant-b', 'JOB_A', 'INS-001', DATE '2027-01-02', 'MANUAL', 'FAILED', false, 1),
                  (205, 'tenant-b', 'JOB_B', 'INS-002', DATE '2027-01-02', 'MANUAL', 'SUCCESS', false, 1);
                """;
        jdbc.execute(fixtureSql);

        Configuration configuration =
                new Configuration(new Environment("job-instance-batch", new JdbcTransactionFactory(), dataSource));
        configuration.setMapUnderscoreToCamelCase(false);
        for (String resource : List.of("mapper/CommonFragments.xml", "mapper/JobInstanceMapper.xml")) {
            try (InputStream stream = Resources.getResourceAsStream(resource)) {
                new XMLMapperBuilder(stream, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
        sessionFactory = new SqlSessionFactoryBuilder().build(configuration);
    }

    @AfterAll
    static void tearDown() {
        POSTGRES.stop();
    }

    @Test
    @DisplayName("空列表与 null 返回零行且不扩大为全租户查询")
    void shouldReturnEmptyForEmptyOrNullInstanceNos() {
        try (SqlSession session = sessionFactory.openSession()) {
            JobInstanceMapper mapper = session.getMapper(JobInstanceMapper.class);

            assertThat(mapper.selectByInstanceNos("tenant-a", List.of())).isEmpty();
            assertThat(mapper.selectByInstanceNos("tenant-a", null)).isEmpty();
        }
    }

    @Test
    @DisplayName("单值、多值与重复值遵守租户隔离并按 id 倒序返回")
    void shouldRespectTenantIsolationOrderingAndDuplicates() {
        try (SqlSession session = sessionFactory.openSession()) {
            JobInstanceMapper mapper = session.getMapper(JobInstanceMapper.class);

            List<JobInstanceEntity> single = mapper.selectByInstanceNos("tenant-a", List.of("INS-001"));
            assertThat(single).extracting(JobInstanceEntity::getId).containsExactly(101L);
            assertThat(single).extracting(JobInstanceEntity::getTenantId).containsOnly("tenant-a");

            List<JobInstanceEntity> multi =
                    mapper.selectByInstanceNos("tenant-a", List.of("INS-001", "INS-003", "INS-002"));
            assertThat(multi).extracting(JobInstanceEntity::getId).containsExactly(109L, 105L, 101L);
            assertThat(multi).extracting(JobInstanceEntity::getTenantId).containsOnly("tenant-a");

            List<JobInstanceEntity> duplicates =
                    mapper.selectByInstanceNos("tenant-a", List.of("INS-002", "INS-001", "INS-002"));
            assertThat(duplicates).extracting(JobInstanceEntity::getId).containsExactly(105L, 101L);
            assertThat(duplicates).extracting(JobInstanceEntity::getInstanceNo).containsExactly("INS-002", "INS-001");

            List<JobInstanceEntity> otherTenant = mapper.selectByInstanceNos("tenant-b", List.of("INS-001"));
            assertThat(otherTenant).extracting(JobInstanceEntity::getId).containsExactly(201L);
            assertThat(otherTenant).extracting(JobInstanceEntity::getTenantId).containsOnly("tenant-b");
        }
    }

    @Test
    @DisplayName("自助补偿单值路径经真实 Mapper 命中当前租户唯一目标实例")
    void shouldResolveSelfServiceCompensationSingleValuePath() {
        try (SqlSession session = sessionFactory.openSession()) {
            JobInstanceMapper mapper = session.getMapper(JobInstanceMapper.class);
            OrchestratorApprovalClient approvalClient = mock(OrchestratorApprovalClient.class);
            when(approvalClient.submitApproval(any())).thenReturn("APR-COMP-101");
            TenantIdResolver tenantResolver = requested -> requested;

            ConsoleSelfServiceJobService selfService =
                    new ConsoleSelfServiceJobService(approvalClient, tenantResolver, mapper);
            String approvalNo = selfService.requestCompensation(
                    new CompensationParam(
                            "tenant-a",
                            "JOB_A",
                            LocalDate.of(2027, 1, 2).toString(),
                            "JOB",
                            "INS-001",
                            "verify single value path"),
                    "operator-1",
                    "idem-comp-101");

            assertThat(approvalNo).isEqualTo("APR-COMP-101");
        }
    }
}
