package io.github.pinpols.batch.console.domain.job.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.application.config.ConsoleConfigCacheInvalidationService;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionRollbackRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDetailResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionSummaryResponse;
import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionVersionEntity;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionVersionMapper;
import io.github.pinpols.batch.console.domain.job.param.JobDefinitionMaintenanceUpdateParam;
import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer;
import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer.CanonicalizedConfig;
import io.github.pinpols.batch.console.domain.job.support.JobResourceAssignmentGuard;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadata;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@ExtendWith(MockitoExtension.class)
@DisplayName("作业定义版本管理服务：追加式回滚与乐观锁校验")
class JobDefinitionVersionServiceTest {

    @Mock
    private JobDefinitionMapper jobDefinitionMapper;

    @Mock
    private JobDefinitionVersionMapper versionMapper;

    @Mock
    private JobDependencyRuleWriter dependencyRuleWriter;

    @Mock
    private JobResourceAssignmentGuard resourceAssignmentGuard;

    @Mock
    private ConsoleConfigCacheInvalidationService cacheInvalidationService;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    private final JobExecutionConfigCanonicalizer canonicalizer = new JobExecutionConfigCanonicalizer();
    private JobDefinitionVersionService service;

    @BeforeEach
    void setUp() {
        service = new JobDefinitionVersionService(
                jobDefinitionMapper,
                versionMapper,
                new JobDefinitionVersionRecorder(versionMapper, canonicalizer),
                canonicalizer,
                dependencyRuleWriter,
                resourceAssignmentGuard,
                cacheInvalidationService,
                tenantId -> tenantId,
                requestMetadataResolver);
    }

    @Test
    @DisplayName("从 v5 追加式回滚至 v2 生成 v6，记录来源版本与原因，且不隐式改变 enabled 状态")
    void shouldAppendNewVersionOnRollbackWithoutChangingEnabledState() {
        JobDefinitionView currentV5 = jobView(5, false, 1800);
        JobDefinitionView v2Source = jobView(2, true, 600);
        CanonicalizedConfig v2Canonical = canonicalizer.fromEntity(v2Source, List.of());

        JobDefinitionVersionEntity v2Entity = new JobDefinitionVersionEntity();
        v2Entity.setTenantId("tenant-a");
        v2Entity.setJobDefinitionId(10L);
        v2Entity.setJobCode("JOB_SETTLE");
        v2Entity.setVersion(2);
        v2Entity.setConfigHash(v2Canonical.configHash());
        v2Entity.setConfigSnapshot(v2Canonical.canonicalJson());
        v2Entity.setChangeType("UPDATE");
        v2Entity.setSavedBy("alice");
        v2Entity.setSavedAt(Instant.now());

        JobDefinitionView afterV6 = jobView(6, false, 600);
        JobDefinitionVersionEntity v6Entity = new JobDefinitionVersionEntity();
        v6Entity.setTenantId("tenant-a");
        v6Entity.setJobDefinitionId(10L);
        v6Entity.setJobCode("JOB_SETTLE");
        v6Entity.setVersion(6);
        v6Entity.setConfigHash(v2Canonical.configHash());
        v6Entity.setConfigSnapshot(v2Canonical.canonicalJson());
        v6Entity.setChangeType("ROLLBACK");
        v6Entity.setSourceVersion(2);
        v6Entity.setChangeReason("回退超时回归");
        v6Entity.setSavedBy("bob");
        v6Entity.setSavedAt(Instant.now());

        when(jobDefinitionMapper.selectById("tenant-a", 10L)).thenReturn(currentV5, afterV6);
        when(versionMapper.findByJobDefinitionIdAndVersion("tenant-a", 10L, 2)).thenReturn(v2Entity);
        when(versionMapper.findByJobDefinitionIdAndVersion("tenant-a", 10L, 6)).thenReturn(v6Entity);
        when(requestMetadataResolver.current())
                .thenReturn(new ConsoleRequestMetadata("req-1", "trace-1", "tenant-a", "bob", null, null));
        when(jobDefinitionMapper.updateJobDefinitionMaintenance(any())).thenReturn(1);

        JobDefinitionRollbackRequest req = new JobDefinitionRollbackRequest();
        req.setTenantId("tenant-a");
        req.setExpectedVersion(5);
        req.setReason("回退超时回归");

        JobDefinitionVersionDetailResponse result = service.rollbackToVersion(10L, 2, req);

        assertThat(result.version()).isEqualTo(6);
        assertThat(result.changeType()).isEqualTo("ROLLBACK");
        assertThat(result.sourceVersion()).isEqualTo(2);
        assertThat(result.timeoutSeconds()).isEqualTo(600);

        ArgumentCaptor<JobDefinitionMaintenanceUpdateParam> updateCaptor =
                ArgumentCaptor.forClass(JobDefinitionMaintenanceUpdateParam.class);
        verify(jobDefinitionMapper).updateJobDefinitionMaintenance(updateCaptor.capture());
        // 红线：回滚只更新执行配置字段（executionOnly=true），绝不回写 enabled/description，防止并发停用被重新启用
        assertThat(updateCaptor.getValue().isExecutionOnly()).isTrue();
        assertThat(updateCaptor.getValue().getEnabled()).isNull();
        assertThat(updateCaptor.getValue().getDescription()).isNull();
        assertThat(updateCaptor.getValue().getBizType()).isEqualTo("SETTLEMENT");
        assertThat(updateCaptor.getValue().getExpectedVersion()).isEqualTo(5);
        assertThat(updateCaptor.getValue().isBumpVersion()).isTrue();
        verify(cacheInvalidationService).evictJobDefinition("tenant-a", "JOB_SETTLE");
    }

    @Test
    @DisplayName("回滚时 expectedVersion 与当前版本不一致抛出 409 CONFLICT")
    void shouldRejectRollbackWhenExpectedVersionConflicts() {
        JobDefinitionView currentV5 = jobView(5, true, 1800);
        when(jobDefinitionMapper.selectById("tenant-a", 10L)).thenReturn(currentV5);

        JobDefinitionRollbackRequest req = new JobDefinitionRollbackRequest();
        req.setTenantId("tenant-a");
        req.setExpectedVersion(4);

        BizException thrown = catchThrowableOfType(BizException.class, () -> service.rollbackToVersion(10L, 2, req));

        assertThat(thrown).isNotNull();
        assertThat(thrown.getCode()).isEqualTo(ResultCode.CONFLICT);
        assertThat(thrown.getMessageKey()).isEqualTo("error.job.version_conflict");
    }

    @Test
    @DisplayName("列表返回基于存储快照重算的 canonical hash，不信任历史存储哈希")
    void shouldRecalculateConfigHashFromStoredSnapshotInList() {
        JobDefinitionView current = jobView(2, true, 600);
        CanonicalizedConfig canonical =
                canonicalizer.fromEntity(current, List.of(new JobDependencyRuleRequest("UP_JOB", "SAME_DAY")));
        JobDefinitionVersionEntity stored = new JobDefinitionVersionEntity();
        stored.setTenantId("tenant-a");
        stored.setJobDefinitionId(10L);
        stored.setJobCode("JOB_SETTLE");
        stored.setVersion(2);
        stored.setConfigHash("stale-sql-backfill-hash");
        stored.setConfigSnapshot(canonical.canonicalJson());
        stored.setChangeType("BACKFILL");
        stored.setSavedAt(Instant.now());
        when(jobDefinitionMapper.selectById("tenant-a", 10L)).thenReturn(current);
        when(versionMapper.listByJobDefinitionId("tenant-a", 10L)).thenReturn(List.of(stored));

        List<JobDefinitionVersionSummaryResponse> versions = service.listVersions(10L, "tenant-a");

        assertThat(versions).hasSize(1);
        assertThat(versions.getFirst().configHash())
                .isEqualTo(canonical.configHash())
                .isNotEqualTo("stale-sql-backfill-hash");
    }

    @Test
    @DisplayName("回滚校验拒绝自依赖、不存在的上游与成环依赖")
    void shouldRejectInvalidRollbackDependencies() {
        JobDefinitionView current = jobView(5, true, 1800);
        when(jobDefinitionMapper.selectById("tenant-a", 10L)).thenReturn(current);

        assertRollbackDependencyRejected(
                List.of(new JobDependencyRuleRequest("JOB_SETTLE", "SAME_DAY")), List.of(), null);

        assertRollbackDependencyRejected(
                List.of(new JobDependencyRuleRequest("MISSING_UPSTREAM", "SAME_DAY")), List.of(), null);

        JobDefinitionView upstream = jobView(1, true, 600);
        upstream.setJobCode("UP_JOB");
        assertRollbackDependencyRejected(
                List.of(new JobDependencyRuleRequest("UP_JOB", "SAME_DAY")),
                List.of(new JobDefinitionMapper.JobDependencyEdge("UP_JOB", "JOB_SETTLE")),
                upstream);

        verify(jobDefinitionMapper, times(3)).lockDependencyGraph("tenant-a");
        verify(jobDefinitionMapper, never()).updateJobDefinitionMaintenance(any());
        verify(versionMapper, never()).insertVersionSnapshot(any());
    }

    private void assertRollbackDependencyRejected(
            List<JobDependencyRuleRequest> dependencyRules,
            List<JobDefinitionMapper.JobDependencyEdge> edges,
            JobDefinitionView upstream) {
        JobDefinitionView v2 = jobView(2, true, 600);
        CanonicalizedConfig v2Canonical = canonicalizer.fromEntity(v2, dependencyRules);
        JobDefinitionVersionEntity v2Entity = new JobDefinitionVersionEntity();
        v2Entity.setTenantId("tenant-a");
        v2Entity.setJobDefinitionId(10L);
        v2Entity.setJobCode("JOB_SETTLE");
        v2Entity.setVersion(2);
        v2Entity.setConfigHash(v2Canonical.configHash());
        v2Entity.setConfigSnapshot(v2Canonical.canonicalJson());
        v2Entity.setChangeType("UPDATE");
        when(versionMapper.findByJobDefinitionIdAndVersion("tenant-a", 10L, 2)).thenReturn(v2Entity);
        when(jobDefinitionMapper.selectAllDependencies("tenant-a")).thenReturn(edges);
        if (upstream != null) {
            when(jobDefinitionMapper.selectByUniqueKey("tenant-a", upstream.getJobCode()))
                    .thenReturn(upstream);
        }

        JobDefinitionRollbackRequest req = new JobDefinitionRollbackRequest();
        req.setTenantId("tenant-a");
        req.setExpectedVersion(5);

        BizException thrown = catchThrowableOfType(BizException.class, () -> service.rollbackToVersion(10L, 2, req));
        assertThat(thrown).isNotNull();
        assertThat(thrown.getCode()).isEqualTo(ResultCode.INVALID_ARGUMENT);
        assertThat(thrown.getMessageKey()).isEqualTo("error.common.invalid_argument");
    }

    private static JobDefinitionView jobView(int version, boolean enabled, int timeoutSeconds) {
        JobDefinitionView view = new JobDefinitionView();
        view.setId(10L);
        view.setTenantId("tenant-a");
        view.setJobCode("JOB_SETTLE");
        view.setJobName("Settle Job");
        view.setJobType("GENERAL");
        view.setBizType("SETTLEMENT");
        view.setQueueCode("default_queue");
        view.setWorkerGroup("GENERAL");
        view.setRetryPolicy("FIXED");
        view.setRetryMaxCount(1);
        view.setTimeoutSeconds(timeoutSeconds);
        view.setShardStrategy("NONE");
        view.setExecutionMode("FULL");
        view.setExecutionHandler("com.example.SettleHandler");
        view.setPriority(5);
        view.setVersion((long) version);
        view.setEnabled(enabled);
        return view;
    }
}
