package io.github.pinpols.batch.console.domain.job.infrastructure;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Preconditions;
import io.github.pinpols.batch.console.application.config.ConsoleConfigCacheInvalidationService;
import io.github.pinpols.batch.console.domain.job.application.command.JobDefinitionVersionSnapshotCommand;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionRollbackRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDetailResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDiffResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDiffResponse.FieldDiff;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionSummaryResponse;
import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionVersionEntity;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionVersionMapper;
import io.github.pinpols.batch.console.domain.job.param.JobDefinitionMaintenanceUpdateParam;
import io.github.pinpols.batch.console.domain.job.support.JobDependencyRules;
import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer;
import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer.CanonicalizedConfig;
import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer.JobExecutionConfigSnapshot;
import io.github.pinpols.batch.console.domain.job.support.JobResourceAssignmentGuard;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

/**
 * 作业定义不可变版本快照管理服务：查询历史、字段级对比与追加式安全回滚。
 */
@Service
@RequiredArgsConstructor
public class JobDefinitionVersionService {

    public static final String CHANGE_TYPE_CREATE = "CREATE";
    public static final String CHANGE_TYPE_UPDATE = "UPDATE";
    public static final String CHANGE_TYPE_ROLLBACK = "ROLLBACK";
    public static final String CHANGE_TYPE_IMPORT = "IMPORT";

    private static final String INVALID_ARGUMENT_KEY = "error.common.invalid_argument";

    private final JobDefinitionMapper jobDefinitionMapper;
    private final JobDefinitionVersionMapper versionMapper;
    private final JobDefinitionVersionRecorder versionRecorder;
    private final JobExecutionConfigCanonicalizer canonicalizer;
    private final JobDependencyRuleWriter dependencyRuleWriter;
    private final JobResourceAssignmentGuard resourceAssignmentGuard;
    private final ConsoleConfigCacheInvalidationService cacheInvalidationService;
    private final TenantIdResolver tenantGuard;
    private final ConsoleRequestMetadataResolver requestMetadataResolver;

    public void recordSnapshot(JobDefinitionVersionSnapshotCommand command) {
        versionRecorder.recordSnapshot(command);
    }

    @Transactional(readOnly = true)
    public List<JobDefinitionVersionSummaryResponse> listVersions(Long id, String tenantId) {
        String resolvedTenant = tenantGuard.resolveTenant(tenantId);
        JobDefinitionView job = requireJob(resolvedTenant, id);
        List<JobDefinitionVersionEntity> rows = versionMapper.listByJobDefinitionId(resolvedTenant, id);
        Integer currentVersion = toIntVersion(job.getVersion());
        if (EmptyValues.isEmpty(rows)) {
            CanonicalizedConfig fallback = canonicalizer.fromEntity(job, extractExistingDependencyRules(job));
            JobDefinitionVersionSummaryResponse summary = new JobDefinitionVersionSummaryResponse(
                    currentVersion,
                    "BACKFILL",
                    null,
                    null,
                    fallback.configHash(),
                    job.getUpdatedBy(),
                    job.getUpdatedAt(),
                    true);
            return List.of(summary);
        }
        return rows.stream()
                .map(row -> {
                    CanonicalizedConfig canonical = canonicalizeStored(row);
                    return new JobDefinitionVersionSummaryResponse(
                            row.getVersion(),
                            row.getChangeType(),
                            row.getSourceVersion(),
                            row.getChangeReason(),
                            canonical.configHash(),
                            row.getSavedBy(),
                            row.getSavedAt(),
                            row.getVersion().equals(currentVersion));
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public JobDefinitionVersionDetailResponse getVersion(Long id, String tenantId, Integer version) {
        String resolvedTenant = tenantGuard.resolveTenant(tenantId);
        JobDefinitionView job = requireJob(resolvedTenant, id);
        JobDefinitionVersionEntity stored = versionMapper.findByJobDefinitionIdAndVersion(resolvedTenant, id, version);
        Integer currentVersion = toIntVersion(job.getVersion());
        if (stored == null) {
            if (version != null && version.equals(currentVersion)) {
                CanonicalizedConfig current = canonicalizer.fromEntity(job, extractExistingDependencyRules(job));
                JobExecutionConfigSnapshot masked = canonicalizer.maskedForDisplay(current.snapshot());
                VersionDetailMeta meta = new VersionDetailMeta(
                        version,
                        "BACKFILL",
                        null,
                        null,
                        current.configHash(),
                        job.getUpdatedBy(),
                        job.getUpdatedAt(),
                        true);
                return toDetailResponse(job, meta, masked);
            }
            throw BizException.of(ResultCode.NOT_FOUND, "error.job.version_not_found", id, version);
        }
        CanonicalizedConfig canonical = canonicalizeStored(stored);
        JobExecutionConfigSnapshot masked = canonicalizer.maskedForDisplay(canonical.snapshot());
        VersionDetailMeta meta = new VersionDetailMeta(
                stored.getVersion(),
                stored.getChangeType(),
                stored.getSourceVersion(),
                stored.getChangeReason(),
                canonical.configHash(),
                stored.getSavedBy(),
                stored.getSavedAt(),
                stored.getVersion().equals(currentVersion));
        return toDetailResponse(job, meta, masked);
    }

    @Transactional(readOnly = true)
    public JobDefinitionVersionDiffResponse diffVersions(
            Long id, String tenantId, Integer fromVersion, Integer toVersion) {
        String resolvedTenant = tenantGuard.resolveTenant(tenantId);
        JobDefinitionView job = requireJob(resolvedTenant, id);
        CanonicalizedConfig fromConfig = loadCanonicalizedVersion(resolvedTenant, job, fromVersion);
        CanonicalizedConfig toConfig = loadCanonicalizedVersion(resolvedTenant, job, toVersion);
        List<FieldDiff> differences = canonicalizer.diff(fromConfig.snapshot(), toConfig.snapshot());
        return new JobDefinitionVersionDiffResponse(
                job.getId(),
                resolvedTenant,
                job.getJobCode(),
                fromVersion,
                toVersion,
                fromConfig.configHash(),
                toConfig.configHash(),
                EmptyValues.isEmpty(differences),
                differences);
    }

    /**
     * 追加式不可变版本回滚：基于 targetVersion 快照生成 version = currentVersion + 1，
     * 保留全部历史版本，校验资源与依赖兼容性，且绝不隐式改变 enabled 启停状态。
     */
    @Transactional
    public JobDefinitionVersionDetailResponse rollbackToVersion(
            Long id, Integer targetVersion, JobDefinitionRollbackRequest request) {
        String resolvedTenant = tenantGuard.resolveTenant(request.getTenantId());
        JobDefinitionView existing = requireJob(resolvedTenant, id);
        int currentVersion = toIntVersion(existing.getVersion());
        if (request.getExpectedVersion() != null
                && !request.getExpectedVersion().equals(currentVersion)) {
            throw BizException.of(
                    ResultCode.CONFLICT, "error.job.version_conflict", request.getExpectedVersion(), currentVersion);
        }
        JobDefinitionVersionEntity targetEntity =
                versionMapper.findByJobDefinitionIdAndVersion(resolvedTenant, id, targetVersion);
        if (targetEntity == null) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.job.version_not_found", id, targetVersion);
        }
        JobExecutionConfigSnapshot targetSnapshot = canonicalizer.parseSnapshot(targetEntity.getConfigSnapshot());
        CanonicalizedConfig canonicalTarget = canonicalizer.fromSnapshot(targetSnapshot);
        JobExecutionConfigSnapshot snapshot = canonicalTarget.snapshot();

        // 回滚前校验依赖资源与上游作业存在性（不绕过权限或资源边界）
        resourceAssignmentGuard.assertUpdateAllowed(
                snapshot.queueCode(), snapshot.workerGroup(), existing.getQueueCode(), existing.getWorkerGroup());
        validateRollbackDependencies(resolvedTenant, existing.getJobCode(), snapshot.dependencyRules());

        String operator = requestMetadataResolver.current().operatorId();
        Integer expectedVersion = request.getExpectedVersion() != null ? request.getExpectedVersion() : currentVersion;
        JobDefinitionMaintenanceUpdateParam param =
                buildRollbackParam(resolvedTenant, existing, snapshot, expectedVersion, operator);

        int updatedRows = jobDefinitionMapper.updateJobDefinitionMaintenance(param);
        if (updatedRows == 0) {
            throw BizException.of(ResultCode.CONFLICT, "error.job.version_conflict", expectedVersion, currentVersion);
        }
        dependencyRuleWriter.replace(resolvedTenant, existing.getJobCode(), snapshot.dependencyRules());
        int newVersion = currentVersion + 1;
        String reason = EmptyValues.hasText(request.getReason())
                ? request.getReason().trim()
                : "Rollback to version " + targetVersion;
        JobDefinitionVersionSnapshotCommand snapshotCommand = JobDefinitionVersionSnapshotCommand.builder()
                .tenantId(resolvedTenant)
                .jobDefinitionId(existing.getId())
                .jobCode(existing.getJobCode())
                .version(newVersion)
                .canonicalized(canonicalTarget)
                .changeType(CHANGE_TYPE_ROLLBACK)
                .sourceVersion(targetVersion)
                .changeReason(reason)
                .savedBy(operator)
                .build();
        recordSnapshot(snapshotCommand);
        cacheInvalidationService.evictJobDefinition(resolvedTenant, existing.getJobCode());
        return getVersion(id, resolvedTenant, newVersion);
    }

    private JobDefinitionMaintenanceUpdateParam buildRollbackParam(
            String tenantId,
            JobDefinitionView existing,
            JobExecutionConfigSnapshot snapshot,
            Integer expectedVersion,
            String operator) {
        String firstUpstream = EmptyValues.isEmpty(snapshot.dependencyRules())
                ? null
                : snapshot.dependencyRules().getFirst().upstreamJobCode();
        JobDefinitionMaintenanceUpdateParam param = new JobDefinitionMaintenanceUpdateParam();
        param.setTenantId(tenantId);
        param.setJobCode(existing.getJobCode());
        param.setDependsOnJobCode(firstUpstream);
        param.setJobName(existing.getJobName());
        param.setQueueCode(snapshot.queueCode());
        param.setWorkerGroup(snapshot.workerGroup());
        param.setScheduleExpr(existing.getScheduleExpr());
        param.setTriggerMode(existing.getTriggerMode());
        param.setCalendarCode(existing.getCalendarCode());
        param.setWindowCode(snapshot.windowCode());
        param.setRetryPolicy(snapshot.retryPolicy());
        param.setRetryMaxCount(snapshot.retryMaxCount());
        param.setTimeoutSeconds(snapshot.timeoutSeconds());
        param.setShardStrategy(snapshot.shardStrategy());
        param.setExecutionMode(snapshot.executionMode());
        param.setWatermarkField(snapshot.watermarkField());
        param.setExecutionHandler(snapshot.executionHandler());
        param.setParamSchema(snapshot.paramSchema());
        param.setPriority(snapshot.priority());
        param.setDefaultParams(snapshot.defaultParams());
        param.setDefaultParamsSpecified(true);
        // 红线：回滚绝不隐式改变启停状态，保留当前 enabled 与 description
        param.setEnabled(existing.getEnabled());
        param.setDescription(existing.getDescription());
        param.setExpectedVersion(expectedVersion);
        param.setBumpVersion(true);
        param.setUpdatedBy(operator);
        return param;
    }

    private void validateRollbackDependencies(String tenantId, String jobCode, List<JobDependencyRuleRequest> rules) {
        if (EmptyValues.isEmpty(rules)) {
            return;
        }
        jobDefinitionMapper.lockDependencyGraph(tenantId);
        Map<String, Set<String>> graph = new HashMap<>();
        for (JobDefinitionMapper.JobDependencyEdge edge : jobDefinitionMapper.selectAllDependencies(tenantId)) {
            if (!jobCode.equals(edge.downstreamJobCode())) {
                graph.computeIfAbsent(edge.downstreamJobCode(), ignored -> new LinkedHashSet<>())
                        .add(edge.upstreamJobCode());
            }
        }
        for (JobDependencyRuleRequest rule : rules) {
            String upstreamCode = rule.upstreamJobCode();
            boolean dependencyIsInvalid = jobCode.equals(upstreamCode)
                    || jobDefinitionMapper.selectByUniqueKey(tenantId, upstreamCode) == null
                    || reachesDependency(graph, upstreamCode, jobCode, new HashSet<>());
            if (dependencyIsInvalid) {
                throw BizException.of(ResultCode.INVALID_ARGUMENT, INVALID_ARGUMENT_KEY);
            }
        }
    }

    private static boolean reachesDependency(
            Map<String, Set<String>> graph, String current, String target, Set<String> visited) {
        if (current.equals(target)) {
            return true;
        }
        if (!visited.add(current)) {
            return false;
        }
        for (String upstream : graph.getOrDefault(current, Set.of())) {
            if (reachesDependency(graph, upstream, target, visited)) {
                return true;
            }
        }
        return false;
    }

    private CanonicalizedConfig loadCanonicalizedVersion(String tenantId, JobDefinitionView job, Integer version) {
        JobDefinitionVersionEntity stored =
                versionMapper.findByJobDefinitionIdAndVersion(tenantId, job.getId(), version);
        if (stored == null) {
            if (version != null && version.equals(toIntVersion(job.getVersion()))) {
                return canonicalizer.fromEntity(job, extractExistingDependencyRules(job));
            }
            throw BizException.of(ResultCode.NOT_FOUND, "error.job.version_not_found", job.getId(), version);
        }
        return canonicalizeStored(stored);
    }

    private CanonicalizedConfig canonicalizeStored(JobDefinitionVersionEntity stored) {
        String snapshotJson = stored.getConfigSnapshot();
        JobExecutionConfigSnapshot snapshot = canonicalizer.parseSnapshot(snapshotJson);
        return canonicalizer.fromSnapshot(snapshot);
    }

    private static int toIntVersion(Long version) {
        return version == null ? 1 : Math.toIntExact(version);
    }

    private JobDefinitionView requireJob(String tenantId, Long id) {
        JobDefinitionView selected = jobDefinitionMapper.selectById(tenantId, id);
        return Preconditions.requireFound(selected, "job definition not found");
    }

    private List<JobDependencyRuleRequest> extractExistingDependencyRules(JobDefinitionView job) {
        return JobDependencyRules.existingRules(job);
    }

    private static JobDefinitionVersionDetailResponse toDetailResponse(
            JobDefinitionView job, VersionDetailMeta meta, JobExecutionConfigSnapshot snapshot) {
        return new JobDefinitionVersionDetailResponse(
                job.getId(),
                job.getTenantId(),
                job.getJobCode(),
                meta.version(),
                meta.changeType(),
                meta.sourceVersion(),
                meta.changeReason(),
                meta.configHash(),
                meta.savedBy(),
                meta.savedAt(),
                meta.current(),
                snapshot.jobType(),
                snapshot.bizType(),
                snapshot.queueCode(),
                snapshot.workerGroup(),
                snapshot.windowCode(),
                snapshot.dagEnabled(),
                snapshot.retryPolicy(),
                snapshot.retryMaxCount(),
                snapshot.timeoutSeconds(),
                snapshot.shardStrategy(),
                snapshot.executionMode(),
                snapshot.watermarkField(),
                snapshot.executionHandler(),
                snapshot.paramSchema(),
                snapshot.defaultParams(),
                snapshot.priority(),
                snapshot.dependencyRules());
    }

    private record VersionDetailMeta(
            Integer version,
            String changeType,
            Integer sourceVersion,
            String changeReason,
            String configHash,
            String savedBy,
            Instant savedAt,
            boolean current) {}
}
