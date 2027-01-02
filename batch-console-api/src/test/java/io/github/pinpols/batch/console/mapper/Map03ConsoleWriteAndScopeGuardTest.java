package io.github.pinpols.batch.console.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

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

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.console.application.config.ConsoleConfigCacheInvalidationService;
import io.github.pinpols.batch.console.domain.job.application.contract.request.BatchEnabledPatchRequest;
import io.github.pinpols.batch.console.domain.job.infrastructure.DefaultConsoleJobDefinitionApplicationService;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.job.param.JobDefinitionMaintenanceUpdateParam;
import io.github.pinpols.batch.console.domain.notification.mapper.ConsoleWebhookDeliveryLogMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowEdgeMapper;
import io.github.pinpols.batch.console.domain.workflow.mapper.WorkflowNodeMapper;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowEdgeQuery;
import io.github.pinpols.batch.console.domain.workflow.query.WorkflowNodeQuery;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;
import io.github.pinpols.batch.testing.TestPostgresContainers;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;

/**
 * MAP-03 / MAP-05 Console 写入边界、CAS 版本守卫与租户作用域隔离回归测试。
 *
 * <p>覆盖 F014、F020、D0326–327、D0429、D0585/587、D0598/600。
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("MAP-03 Console 写入边界、CAS 守卫与租户隔离真实 PG 回归")
class Map03ConsoleWriteAndScopeGuardTest {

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
        jdbc.execute("drop schema if exists archive cascade");
        jdbc.execute("create schema batch");
        jdbc.execute("create schema archive");

        String sqlStatement1 = """
                create table batch.job_definition (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    job_code varchar(128) not null,
                    depends_on_job_code varchar(128),
                    job_name varchar(128),
                    biz_type varchar(64),
                    dag_enabled boolean default false,
                    queue_code varchar(64),
                    worker_group varchar(64),
                    window_code varchar(64),
                    retry_policy varchar(32),
                    retry_max_count int,
                    timeout_seconds int,
                    shard_strategy varchar(32),
                    execution_mode varchar(32),
                    watermark_field varchar(64),
                    execution_handler varchar(128),
                    param_schema jsonb,
                    default_params jsonb,
                    priority int,
                    trigger_mode varchar(32),
                    schedule_expr varchar(128),
                    calendar_code varchar(64),
                    enabled boolean default true,
                    description text,
                    version int not null default 1,
                    updated_by varchar(64),
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement1);

        String sqlStatement2 = """
                create table batch.webhook_delivery_log (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    subscription_id bigint not null,
                    event_type varchar(64) not null,
                    event_payload jsonb,
                    delivery_status varchar(32) not null,
                    http_status int,
                    response_body text,
                    attempt int default 0,
                    next_retry_at timestamptz,
                    terminal_event_key varchar(128),
                    created_at timestamptz default now(),
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement2);

        String sqlStatement3 = """
                create table batch.console_user_account (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    username varchar(128) not null,
                    display_name varchar(128),
                    authorities_csv varchar(256) not null,
                    enabled boolean default true,
                    must_change_password boolean default false,
                    created_at timestamptz default now(),
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement3);

        String sqlStatement4 = """
                create table batch.workflow_definition (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    workflow_code varchar(128) not null
                )
                """;
        jdbc.execute(sqlStatement4);
        String sqlStatement5 = """
                create table batch.workflow_node (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    workflow_definition_id bigint not null,
                    node_code varchar(128) not null,
                    node_name varchar(128),
                    node_type varchar(32),
                    related_job_code varchar(128),
                    worker_group varchar(64),
                    window_code varchar(64),
                    node_order int default 0,
                    retry_policy varchar(32),
                    retry_max_count int,
                    timeout_seconds int,
                    node_params text,
                    cross_day_dependencies text,
                    cross_day_dependency_timeout_seconds int,
                    enabled boolean default true,
                    created_at timestamptz default now(),
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement5);
        String sqlStatement6 = """
                create table batch.workflow_edge (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    workflow_definition_id bigint not null,
                    from_node_code varchar(128) not null,
                    to_node_code varchar(128) not null,
                    edge_type varchar(32) not null,
                    condition_expr text,
                    enabled boolean default true,
                    created_at timestamptz default now(),
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement6);

        Configuration config = new Configuration(new Environment("it", new JdbcTransactionFactory(), dataSource));
        for (String resource : List.of(
                "mapper/CommonFragments.xml",
                "mapper/JobDefinitionMapper.xml",
                "mapper/ConsoleWebhookDeliveryLogMapper.xml",
                "mapper/ConsoleUserAccountMapper.xml",
                "mapper/WorkflowNodeMapper.xml",
                "mapper/WorkflowEdgeMapper.xml")) {
            try (InputStream xml = Resources.getResourceAsStream(resource)) {
                new XMLMapperBuilder(xml, config, resource, config.getSqlFragments()).parse();
            }
        }
        sqlSessionFactory = new SqlSessionFactoryBuilder().build(config);
    }

    @Test
    @DisplayName("F020: batchToggle 拒绝空集合与含 null 元素，不查库且不清空缓存；请求体校验拒绝 null 元素")
    void shouldRejectEmptyOrNullElementIdsInBatchToggle() {
        JobDefinitionMapper mapper = mock(JobDefinitionMapper.class);
        TenantIdResolver tenantGuard = mock(TenantIdResolver.class);
        ConsoleRequestMetadataResolver metadataResolver = mock(ConsoleRequestMetadataResolver.class);
        ConsoleConfigCacheInvalidationService cacheInvalidation = mock(ConsoleConfigCacheInvalidationService.class);
        when(tenantGuard.resolveTenant("tenant-a")).thenReturn("tenant-a");
        when(metadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("op-1", "ADMIN", "req-1", "trace-1", "127.0.0.1", "ua"));

        DefaultConsoleJobDefinitionApplicationService service = new DefaultConsoleJobDefinitionApplicationService(
                mapper, null, tenantGuard, metadataResolver, cacheInvalidation, null, null, null, null, null, null);

        assertThatThrownBy(() -> service.batchToggle("tenant-a", null, false))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.INVALID_ARGUMENT);
        assertThatThrownBy(() -> service.batchToggle("tenant-a", List.of(), false))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.INVALID_ARGUMENT);
        assertThatThrownBy(() -> service.batchToggle("tenant-a", Arrays.asList(1L, null), false))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.INVALID_ARGUMENT);

        verify(mapper, never()).batchToggleEnabled(any(), any(), any(), any());
        verify(cacheInvalidation, never()).evictAllJobDefinitions(any());

        Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
        BatchEnabledPatchRequest reqWithNullElement = new BatchEnabledPatchRequest();
        reqWithNullElement.setTenantId("tenant-a");
        reqWithNullElement.setEnabled(false);
        reqWithNullElement.setIds(Arrays.asList(1L, null));
        Set<ConstraintViolation<BatchEnabledPatchRequest>> violations = validator.validate(reqWithNullElement);
        assertThat(violations).isNotEmpty();
    }

    @Test
    @DisplayName("F020 & D0429: batchToggleEnabled 双租户同码隔离，updateJobDefinitionMaintenance 过期版本影响 0 行")
    void shouldIsolateTenantsAndEnforceVersionCasOnJobDefinitionUpdates() {
        jdbc.update(
                "insert into batch.job_definition (id, tenant_id, job_code, enabled, version) values (10, 'tenant-a', 'SAME_JOB', true, 2)");
        jdbc.update(
                "insert into batch.job_definition (id, tenant_id, job_code, enabled, version) values (20, 'tenant-b', 'SAME_JOB', true, 2)");

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            JobDefinitionMapper mapper = session.getMapper(JobDefinitionMapper.class);

            // tenant-a 尝试批量修改含 tenant-b 的 ID，仅影响 tenant-a 自身 1 行
            int toggled = mapper.batchToggleEnabled("tenant-a", List.of(10L, 20L), false, "op-a");
            assertThat(toggled).isEqualTo(1);
            assertThat(jdbc.queryForObject("select enabled from batch.job_definition where id = 10", Boolean.class))
                    .isFalse();
            assertThat(jdbc.queryForObject("select enabled from batch.job_definition where id = 20", Boolean.class))
                    .isTrue();

            // D0429: expectedVersion 过期时影响 0 行，版本号不变
            JobDefinitionMaintenanceUpdateParam staleParam = new JobDefinitionMaintenanceUpdateParam();
            staleParam.setTenantId("tenant-a");
            staleParam.setJobCode("SAME_JOB");
            staleParam.setExpectedVersion(1);
            staleParam.setBumpVersion(true);
            staleParam.setUpdatedBy("op-a");
            assertThat(mapper.updateJobDefinitionMaintenance(staleParam)).isZero();

            // 匹配 expectedVersion=2 时影响 1 行且版本号升为 3，不影响 tenant-b 同码记录
            JobDefinitionMaintenanceUpdateParam validParam = new JobDefinitionMaintenanceUpdateParam();
            validParam.setTenantId("tenant-a");
            validParam.setJobCode("SAME_JOB");
            validParam.setExpectedVersion(2);
            validParam.setBumpVersion(true);
            validParam.setUpdatedBy("op-a");
            assertThat(mapper.updateJobDefinitionMaintenance(validParam)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select version from batch.job_definition where id = 10", Integer.class))
                    .isEqualTo(3);
            assertThat(jdbc.queryForObject("select version from batch.job_definition where id = 20", Integer.class))
                    .isEqualTo(2);
        }
    }

    @Test
    @DisplayName("F014: ConsoleWebhookDeliveryLogMapper.claimForRetry 仅抢占可重试状态且防重复抢占")
    void shouldClaimOnlyEligibleWebhookRetriesOnce() {
        String sqlStatement7 = """
                insert into batch.webhook_delivery_log (id, tenant_id, subscription_id, event_type, delivery_status, next_retry_at)
                values (101, 'tenant-a', 1, 'JOB_FAILED', 'PENDING', now() - interval '1 minute'),
                       (102, 'tenant-a', 1, 'JOB_FAILED', 'SUCCESS', now() - interval '1 minute')
                """;
        jdbc.update(sqlStatement7);

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            ConsoleWebhookDeliveryLogMapper mapper = session.getMapper(ConsoleWebhookDeliveryLogMapper.class);

            assertThat(mapper.claimForRetry(101L)).isEqualTo(1);
            // 二次抢占（next_retry_at 已被置空）必须影响 0 行
            assertThat(mapper.claimForRetry(101L)).isZero();
            // 非可重试状态（SUCCESS）必须影响 0 行
            assertThat(mapper.claimForRetry(102L)).isZero();
        }
    }

    @Test
    @DisplayName("D0326–327: ConsoleUserAccountMapper 租户列表与计数同口径且与全局查询分离")
    void shouldMatchListAndCountForTenantAndGlobalAccountQueries() {
        String sqlStatement8 = """
                insert into batch.console_user_account (id, tenant_id, username, display_name, authorities_csv, enabled)
                values (1, 'tenant-a', 'u1', 'U1', 'ROLE_TENANT_USER', true),
                       (2, 'tenant-b', 'u2', 'U2', 'ROLE_TENANT_USER', true)
                """;
        jdbc.update(sqlStatement8);

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            ConsoleUserAccountMapper mapper = session.getMapper(ConsoleUserAccountMapper.class);
            PageRequest page = new PageRequest(1, 15);

            var tenantRows = mapper.selectByQuery("tenant-a", null, null, page);
            long tenantTotal = mapper.countByQuery("tenant-a", null, null);
            assertThat(tenantRows).hasSize(1);
            assertThat(tenantTotal).isEqualTo(1L);
            assertThat(tenantRows.get(0).tenantId()).isEqualTo("tenant-a");

            var globalRows = mapper.selectByQuery(null, null, null, page);
            long globalTotal = mapper.countByQuery(null, null, null);
            assertThat(globalRows).hasSize(2);
            assertThat(globalTotal).isEqualTo(2L);
        }
    }

    @Test
    @DisplayName("D0585/587 & D0598/600: WorkflowNode/Edge 跨租户传入对方 definitionId 时返回 0 行且计数为 0")
    void shouldIsolateWorkflowNodesAndEdgesAcrossTenants() {
        jdbc.update(
                "insert into batch.workflow_definition (id, tenant_id, workflow_code) values (1, 'tenant-a', 'WF_1'), (2, 'tenant-b', 'WF_1')");
        jdbc.update(
                "insert into batch.workflow_node (id, tenant_id, workflow_definition_id, node_code) values (11, 'tenant-a', 1, 'N1'), (22, 'tenant-b', 2, 'N1')");
        jdbc.update(
                "insert into batch.workflow_edge (id, tenant_id, workflow_definition_id, from_node_code, to_node_code, edge_type) values (111, 'tenant-a', 1, 'N1', 'N2', 'NORMAL'), (222, 'tenant-b', 2, 'N1', 'N2', 'NORMAL')");

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            WorkflowNodeMapper nodeMapper = session.getMapper(WorkflowNodeMapper.class);
            WorkflowEdgeMapper edgeMapper = session.getMapper(WorkflowEdgeMapper.class);
            PageRequest page = new PageRequest(1, 15);

            // tenant-a 传入 tenant-b 的 workflowDefinitionId=2 -> 0 行 & count=0
            WorkflowNodeQuery crossTenantNodeQuery = WorkflowNodeQuery.ofDefinition("tenant-a", 2L, page);
            assertThat(nodeMapper.selectByQuery(crossTenantNodeQuery)).isEmpty();
            assertThat(nodeMapper.countByQuery(crossTenantNodeQuery)).isZero();

            WorkflowEdgeQuery crossTenantEdgeQuery = WorkflowEdgeQuery.ofDefinition("tenant-a", 2L, page);
            assertThat(edgeMapper.selectByQuery(crossTenantEdgeQuery)).isEmpty();
            assertThat(edgeMapper.countByQuery(crossTenantEdgeQuery)).isZero();

            // 同 workflowCode 下只返回本租户记录
            WorkflowNodeQuery ownNodeQuery = WorkflowNodeQuery.builder()
                    .tenantId("tenant-a")
                    .workflowCode("WF_1")
                    .pageRequest(page)
                    .build();
            assertThat(nodeMapper.selectByQuery(ownNodeQuery)).hasSize(1);
            assertThat(nodeMapper.countByQuery(ownNodeQuery)).isEqualTo(1L);
        }
    }
}
