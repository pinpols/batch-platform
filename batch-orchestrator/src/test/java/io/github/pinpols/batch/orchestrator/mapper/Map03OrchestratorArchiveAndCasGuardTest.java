package io.github.pinpols.batch.orchestrator.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.time.Instant;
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

import io.github.pinpols.batch.orchestrator.admin.mapper.AdminTestDataCleanupMapper;
import io.github.pinpols.batch.orchestrator.admin.mapper.AdminTestDataCleanupMapper.CleanupTarget;
import io.github.pinpols.batch.orchestrator.admin.mapper.AdminTestDataCleanupMapper.PrefixCleanupScope;
import io.github.pinpols.batch.orchestrator.application.archive.ArchiveIntegrityAlertService;
import io.github.pinpols.batch.orchestrator.application.archive.OutboxArchiveService;
import io.github.pinpols.batch.orchestrator.application.archive.SuccessInstanceArchiveService;
import io.github.pinpols.batch.orchestrator.application.archive.WorkflowArchiveService;
import io.github.pinpols.batch.orchestrator.application.service.PipelineProgressReadService;
import io.github.pinpols.batch.orchestrator.application.service.governance.OutboxOpsApplicationService;
import io.github.pinpols.batch.orchestrator.config.OutboxArchiveProperties;
import io.github.pinpols.batch.orchestrator.config.SuccessInstanceArchiveProperties;
import io.github.pinpols.batch.orchestrator.config.WorkflowArchiveProperties;
import io.github.pinpols.batch.orchestrator.domain.param.TouchHeartbeatParam;
import io.github.pinpols.batch.orchestrator.domain.param.UpdateNodeRunStatusParam;
import io.github.pinpols.batch.orchestrator.domain.param.UpdateWorkflowRunStatusParam;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineBatchClaimView;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileGovernanceRepository;
import io.github.pinpols.batch.orchestrator.infrastructure.progress.PipelineStageProgressCache;
import io.github.pinpols.batch.testing.TestPostgresContainers;

/**
 * MAP-03 / MAP-05 Orchestrator 归档短路、清理隔离与状态/归属 CAS 真实 PG 回归测试。
 *
 * <p>覆盖 F040–044、F055–056、F075–076、F078–085、F087–125、F128–131、F138–143、D1238。
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("MAP-03 Orchestrator 归档短路、清理隔离与 CAS 守卫真实 PG 回归")
class Map03OrchestratorArchiveAndCasGuardTest {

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
                create table batch.job_instance (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    job_code varchar(128) not null,
                    parent_instance_id bigint,
                    trigger_request_id bigint
                )
                """;
        jdbc.execute(sqlStatement1);
        String sqlStatement2 = """
                create table batch.trigger_request (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    request_id varchar(128) not null,
                    request_status varchar(32) not null,
                    related_job_instance_id bigint,
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement2);
        String sqlStatement3 = """
                create table batch.worker_registry (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    worker_code varchar(128) not null,
                    status varchar(32) not null,
                    heartbeat_at timestamptz not null,
                    current_load int default 0,
                    capability_tags jsonb,
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement3);
        String sqlStatement4 = """
                create table batch.workflow_run (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    run_status varchar(32) not null,
                    current_node_code varchar(128),
                    finished_at timestamptz,
                    updated_at timestamptz default now()
                )
                """;
        jdbc.execute(sqlStatement4);
        String sqlStatement5 = """
                create table batch.workflow_node_run (
                    id bigserial primary key,
                    workflow_run_id bigint not null,
                    node_code varchar(128) not null,
                    node_status varchar(32) not null,
                    error_code varchar(64),
                    error_message varchar(1024),
                    error_key varchar(128),
                    error_args jsonb,
                    skip_reason_code varchar(64),
                    skip_reason varchar(256),
                    duration_ms bigint,
                    finished_at timestamptz,
                    output jsonb
                )
                """;
        jdbc.execute(sqlStatement5);
        String sqlStatement6 = """
                create table batch.job_definition (
                    id bigserial primary key,
                    tenant_id varchar(64) not null,
                    job_code varchar(128) not null
                )
                """;
        jdbc.execute(sqlStatement6);

        Configuration config = new Configuration(new Environment("it", new JdbcTransactionFactory(), dataSource));
        for (String resource : List.of(
                "mapper/CommonFragments.xml",
                "mapper/TriggerRequestMapper.xml",
                "mapper/WorkerRegistryMapper.xml",
                "mapper/WorkflowRunMapper.xml",
                "mapper/WorkflowNodeRunMapper.xml",
                "mapper/AdminTestDataCleanupMapper.xml")) {
            try (InputStream xml = Resources.getResourceAsStream(resource)) {
                new XMLMapperBuilder(xml, config, resource, config.getSqlFragments()).parse();
            }
        }
        sqlSessionFactory = new SqlSessionFactoryBuilder().build(config);
    }

    @Test
    @DisplayName("F078–083 / F087–125 / F139–143: 三大归档服务空候选集发 0 条复制与删除 SQL；有父无流水线子集跳过子表")
    void shouldIssueZeroCopyOrDeleteSqlsWhenArchiveCandidatesEmpty() {
        // 1. OutboxArchiveService (F078–083)
        OutboxEventMapper outboxMapper = mock(OutboxEventMapper.class);
        OutboxArchiveProperties outboxProps = new OutboxArchiveProperties();
        outboxProps.setEnabled(true);
        when(outboxMapper.selectArchivableIds(anyString(), any(Instant.class), anyInt()))
                .thenReturn(List.of());
        OutboxArchiveService outboxService = new OutboxArchiveService(outboxMapper, outboxProps);

        assertThat(outboxService.archivePublished().candidates()).isZero();
        verify(outboxMapper, never()).archiveEventDeliveryLogsByOutboxIds(any());
        verify(outboxMapper, never()).archiveEventOutboxRetriesByOutboxIds(any());
        verify(outboxMapper, never()).archiveOutboxEventsByIds(any());
        verify(outboxMapper, never()).deleteEventDeliveryLogsByOutboxIds(any());
        verify(outboxMapper, never()).deleteEventOutboxRetriesByOutboxIds(any());
        verify(outboxMapper, never()).deleteByIds(any());

        // 2. WorkflowArchiveService (F139–143)
        WorkflowRunMapper workflowRunMapper = mock(WorkflowRunMapper.class);
        WorkflowArchiveProperties wfProps = new WorkflowArchiveProperties();
        wfProps.setEnabled(true);
        when(workflowRunMapper.selectArchivableIds(any(Instant.class), anyInt()))
                .thenReturn(List.of());
        WorkflowArchiveService wfService = new WorkflowArchiveService(workflowRunMapper, wfProps);

        assertThat(wfService.archiveOnce().candidates()).isZero();
        verify(workflowRunMapper, never()).archiveWorkflowNodeRunsByWorkflowRunIds(any());
        verify(workflowRunMapper, never()).archiveWorkflowRunsByIds(any());
        verify(workflowRunMapper, never()).countArchiveCopyMismatches(any());
        verify(workflowRunMapper, never()).deleteNodeRunsByWorkflowRunIds(any());
        verify(workflowRunMapper, never()).deleteByIds(any());

        // 3. SuccessInstanceArchiveService (F087–125): 空父集发 0 条锁定/复制/删除 SQL
        SuccessInstanceArchiveMapper archiveMapper = mock(SuccessInstanceArchiveMapper.class);
        SuccessInstanceArchiveProperties siProps = new SuccessInstanceArchiveProperties();
        siProps.setEnabled(true);
        when(archiveMapper.selectArchivableInstanceIds(any(Instant.class), anyInt()))
                .thenReturn(List.of());
        SuccessInstanceArchiveService siService =
                new SuccessInstanceArchiveService(archiveMapper, siProps, mock(ArchiveIntegrityAlertService.class));

        assertThat(siService.archiveNextBatch().candidates()).isZero();
        verify(archiveMapper).disableJitForCurrentTransaction();
        verify(archiveMapper).selectArchivableInstanceIds(any(Instant.class), anyInt());
        verifyNoMoreInteractions(archiveMapper);

        // 4. SuccessInstanceArchiveService: 有父无 pipeline 子集时跳过全部 pipeline_progress 归档与删除
        SuccessInstanceArchiveMapper parentOnlyMapper = mock(SuccessInstanceArchiveMapper.class);
        when(parentOnlyMapper.selectArchivableInstanceIds(any(Instant.class), anyInt()))
                .thenReturn(List.of(501L));
        when(parentOnlyMapper.selectPipelineInstanceIdsForUpdate(List.of(501L))).thenReturn(List.of());
        when(parentOnlyMapper.deleteJobInstancesByIds(List.of(501L))).thenReturn(1);
        SuccessInstanceArchiveService parentOnlyService =
                new SuccessInstanceArchiveService(parentOnlyMapper, siProps, mock(ArchiveIntegrityAlertService.class));

        assertThat(parentOnlyService.archiveNextBatch().instancesDeleted()).isEqualTo(1);
        verify(parentOnlyMapper, never()).selectPipelineProgressIdsForUpdate(any());
        verify(parentOnlyMapper, never()).archivePipelineProgressByPipelineIds(any());
        verify(parentOnlyMapper, never()).countPipelineCheckpointArchiveMismatches(any());
        verify(parentOnlyMapper, never()).deletePipelineProgressByPipelineIds(any());
    }

    @Test
    @DisplayName("F055–056 / F075–076 / F084–085: 必选集合短路与零交集不发悬空 IN SQL")
    void shouldShortCircuitMandatoryCollectionsAndZeroIntersection() {
        // F055–056 FileGovernanceRepository
        FileGovernanceMapper fgMapper = mock(FileGovernanceMapper.class);
        FileGovernanceRepository fgRepo = new FileGovernanceRepository(fgMapper, null, null);
        assertThat(fgRepo.updateArrivalGroupMetadataIfInStates("tenant-a", 10L, List.of(), null))
                .isZero();
        assertThat(fgRepo.markRunningPipelineStepsFailedForInstances("tenant-a", List.of()))
                .isZero();
        verify(fgMapper, never()).updateArrivalGroupMetadataIfInStates(any(), any(), any(), any());
        verify(fgMapper, never()).markRunningPipelineStepsFailedForInstances(any());

        // F075–076 OutboxOpsApplicationService
        OutboxEventMapper outboxMapper = mock(OutboxEventMapper.class);
        OutboxOpsApplicationService opsService =
                new OutboxOpsApplicationService(outboxMapper, mock(JobExecutionLogMapper.class));
        assertThat(opsService
                        .republish("tenant-a", List.of(), true, "op", "test")
                        .reset())
                .isZero();
        assertThat(opsService
                        .republish("tenant-a", List.of(), false, "op", "test")
                        .reset())
                .isZero();
        verify(outboxMapper, never()).countResettable(any(), any(), any());
        verify(outboxMapper, never()).resetToNew(any(), any(), any());

        // F084–085 PipelineProgressReadService 零交集短路
        PipelineProgressClaimMapper claimMapper = mock(PipelineProgressClaimMapper.class);
        PipelineStageProgressCache cache = mock(PipelineStageProgressCache.class);
        when(claimMapper.selectLiveClaimsByPipelines("tenant-a", List.of(10L)))
                .thenReturn(List.of(new PipelineBatchClaimView(999L, 77L, "w-1", "inv-1")));
        PipelineProgressReadService readService = new PipelineProgressReadService(claimMapper, cache);

        assertThat(readService.snapshotBatch("tenant-a", List.of(10L))).isEmpty();
        verify(claimMapper, never()).selectRunningStagesByPipelines(any(), any());
    }

    @Test
    @DisplayName("F128–129: TriggerRequestMapper 保护态与期望态 CAS 不允许覆写终态或跨租户")
    void shouldEnforceTriggerRequestStatusCasAndTenantIsolation() {
        jdbc.update(
                "insert into batch.job_instance (id, tenant_id, job_code) values (100, 'tenant-a', 'J1'), (200, 'tenant-b', 'J1')");
        String sqlStatement7 = """
                insert into batch.trigger_request (id, tenant_id, request_id, request_status, related_job_instance_id)
                values (1, 'tenant-a', 'REQ-1', 'LAUNCHED', 100),
                       (2, 'tenant-a', 'REQ-2', 'ACCEPTED', null),
                       (3, 'tenant-b', 'REQ-2', 'ACCEPTED', null)
                """;
        jdbc.update(sqlStatement7);

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            TriggerRequestMapper mapper = session.getMapper(TriggerRequestMapper.class);

            // F128: 已 LAUNCHED 且已绑定实例的请求受 protectedStatuses 保护，改写为 REJECTED 影响 0 行
            assertThat(mapper.updateAcceptance("tenant-a", "REQ-1", "REJECTED", null))
                    .isZero();
            // F129: reconcileLaunched 仅影响 tenant-a 自身，且二次调用影响 0 行
            assertThat(mapper.reconcileLaunched("tenant-a", "REQ-2", 100L)).isEqualTo(1);
            assertThat(mapper.reconcileLaunched("tenant-a", "REQ-2", 100L)).isZero();
            // tenant-b 同 request_id 保持 ACCEPTED 不受影响
            assertThat(jdbc.queryForObject(
                            "select request_status from batch.trigger_request where id = 3", String.class))
                    .isEqualTo("ACCEPTED");
        }
    }

    @Test
    @DisplayName("F130–131: WorkerRegistryMapper 心跳保留 DRAINING/DECOMMISSIONED，离线扫描不动 DECOMMISSIONED")
    void shouldPreserveWorkerStatusesOnHeartbeatAndStaleSweep() {
        String sqlStatement8 = """
                insert into batch.worker_registry (id, tenant_id, worker_code, status, heartbeat_at)
                values (1, 'tenant-a', 'W1', 'DRAINING', now() - interval '10 minutes'),
                       (2, 'tenant-a', 'W2', 'DECOMMISSIONED', now() - interval '10 minutes'),
                       (3, 'tenant-a', 'W3', 'ONLINE', now() - interval '10 minutes')
                """;
        jdbc.update(sqlStatement8);

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            WorkerRegistryMapper mapper = session.getMapper(WorkerRegistryMapper.class);

            // F130: DRAINING 收到心跳保持 DRAINING（不被覆盖为 ONLINE）
            mapper.touchHeartbeat(TouchHeartbeatParam.builder()
                    .tenantId("tenant-a")
                    .workerCode("W1")
                    .nextStatus("ONLINE")
                    .preservedStatuses(List.of("DRAINING", "DECOMMISSIONED"))
                    .currentLoad(2)
                    .build());
            assertThat(jdbc.queryForObject("select status from batch.worker_registry where id = 1", String.class))
                    .isEqualTo("DRAINING");

            // F131: 过期扫描只降级 ONLINE/DRAINING（W3），不动 DECOMMISSIONED（W2）和刚续命的 W1
            int offlined = mapper.markStaleHeartbeatsOffline(60L);
            assertThat(offlined).isEqualTo(1);
            assertThat(jdbc.queryForObject("select status from batch.worker_registry where id = 2", String.class))
                    .isEqualTo("DECOMMISSIONED");
            assertThat(jdbc.queryForObject("select status from batch.worker_registry where id = 3", String.class))
                    .isEqualTo("OFFLINE");
        }
    }

    @Test
    @DisplayName("F138 & D1238: WorkflowRun 与 WorkflowNodeRun 的 CAS 及终态保护不丢失")
    void shouldProtectTerminalStatesOnWorkflowRunAndNodeRunUpdates() {
        jdbc.update(
                "insert into batch.workflow_run (id, tenant_id, run_status) values (1, 'tenant-a', 'TERMINATED'), (2, 'tenant-a', 'RUNNING')");
        jdbc.update(
                "insert into batch.workflow_node_run (id, workflow_run_id, node_code, node_status) values (10, 2, 'N1', 'SUCCESS'), (11, 2, 'N2', 'FAILED')");

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            WorkflowRunMapper runMapper = session.getMapper(WorkflowRunMapper.class);
            WorkflowNodeRunMapper nodeMapper = session.getMapper(WorkflowNodeRunMapper.class);

            // F138: 显式 expectedStatuses 不匹配 -> 0 行
            assertThat(runMapper.updateStatus(UpdateWorkflowRunStatusParam.builder()
                            .tenantId("tenant-a")
                            .id(1L)
                            .runStatus("SUCCESS")
                            .expectedStatuses(List.of("RUNNING"))
                            .build()))
                    .isZero();
            // F138: 空 expectedStatuses 回退分支仍保护终态 TERMINATED -> 0 行
            assertThat(runMapper.updateStatus(UpdateWorkflowRunStatusParam.builder()
                            .tenantId("tenant-a")
                            .id(1L)
                            .runStatus("SUCCESS")
                            .expectedStatuses(List.of())
                            .build()))
                    .isZero();
            // 跨租户 -> 0 行
            assertThat(runMapper.updateStatus(UpdateWorkflowRunStatusParam.builder()
                            .tenantId("tenant-b")
                            .id(2L)
                            .runStatus("SUCCESS")
                            .expectedStatuses(List.of("RUNNING"))
                            .build()))
                    .isZero();

            // D1238: 显式 expectedStatus 不匹配 -> 0 行
            assertThat(nodeMapper.updateStatus(UpdateNodeRunStatusParam.builder()
                            .id(10L)
                            .nodeStatus("FAILED")
                            .expectedStatus("RUNNING")
                            .build()))
                    .isZero();
            // D1238: 回退分支保护 SUCCESS 不被迟到 FAILED 覆写 -> 0 行
            assertThat(nodeMapper.updateStatus(UpdateNodeRunStatusParam.builder()
                            .id(10L)
                            .nodeStatus("FAILED")
                            .build()))
                    .isZero();
            // D1238: 回退分支允许 FAILED -> SKIPPED
            assertThat(nodeMapper.updateStatus(UpdateNodeRunStatusParam.builder()
                            .id(11L)
                            .nodeStatus("SKIPPED")
                            .build()))
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("F040–044: AdminTestDataCleanupMapper 双租户同码隔离与空关联快照安全清理")
    void shouldIsolateTwoTenantsWithSameJobCodeDuringCleanup() {
        jdbc.update(
                "insert into batch.job_definition (id, tenant_id, job_code) values (1, 'tenant-a', 'SHARED_JOB'), (2, 'tenant-b', 'SHARED_JOB')");

        try (SqlSession session = sqlSessionFactory.openSession(true)) {
            AdminTestDataCleanupMapper cleanupMapper = session.getMapper(AdminTestDataCleanupMapper.class);

            int deleted = cleanupMapper.cleanupByTenantIds(CleanupTarget.JOB_DEFINITION, List.of("tenant-a"));
            assertThat(deleted).isEqualTo(1);
            assertThat(jdbc.queryForObject(
                            "select count(*) from batch.job_definition where tenant_id = 'tenant-b'", Integer.class))
                    .isEqualTo(1);

            PrefixCleanupScope emptyScope =
                    new PrefixCleanupScope("no-match-%", "op-no-match-%", List.of(), List.of(), List.of());
            assertThat(cleanupMapper.cleanupByPrefix(CleanupTarget.JOB_DEFINITION, emptyScope))
                    .isZero();
            assertThat(jdbc.queryForObject(
                            "select count(*) from batch.job_definition where tenant_id = 'tenant-b'", Integer.class))
                    .isEqualTo(1);
        }
    }
}
