package io.github.pinpols.batch.orchestrator.application.service.workflow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import io.github.pinpols.batch.common.enums.SystemPipelineCatalog;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;

/**
 * 作业执行快照公共组件。
 *
 * <p>统一管理作业执行配置冻结、快照反序列化与历史快照兼容、身份及版本一致性校验，
 * 供正常工作流执行、单作业执行、作业重跑、工作流重放与等待分片派发复用；各业务场景
 * 继续保留自身的版本选择策略。
 */
public final class JobExecutionSnapshotSupport {

    public static final String KEY_JOB_DEFINITION_ID = "jobDefinitionId";
    public static final String KEY_JOB_CODE = "jobCode";
    public static final String KEY_JOB_TYPE = "jobType";
    public static final String KEY_JOB_DEFINITION_VERSION = "jobDefinitionVersion";
    public static final String KEY_SYSTEM_PIPELINE_CODE = "systemPipelineCode";
    public static final String KEY_SYSTEM_PIPELINE_VERSION = "systemPipelineVersion";
    public static final String KEY_EXECUTION_DEFINITION = "executionDefinition";

    private static final int SCHEMA_V2 = 2;

    /** 冻结快照查找结果状态，用于严格区分无历史快照、匹配成功与版本不匹配三种场景。 */
    public enum FrozenJobMatchStatus {
        NO_FROZEN_SNAPSHOT,
        MATCHED,
        VERSION_MISMATCH
    }

    /** 冻结快照解析结果。 */
    public record FrozenJobResolution(FrozenJobMatchStatus status, JobDefinitionView jobDefinition) {

        public static FrozenJobResolution noFrozenSnapshot() {
            return new FrozenJobResolution(FrozenJobMatchStatus.NO_FROZEN_SNAPSHOT, null);
        }

        public static FrozenJobResolution matched(JobDefinitionView jobDefinition) {
            return new FrozenJobResolution(FrozenJobMatchStatus.MATCHED, jobDefinition);
        }

        public static FrozenJobResolution versionMismatch() {
            return new FrozenJobResolution(FrozenJobMatchStatus.VERSION_MISMATCH, null);
        }

        public boolean isMatched() {
            return status == FrozenJobMatchStatus.MATCHED;
        }

        public boolean isVersionMismatch() {
            return status == FrozenJobMatchStatus.VERSION_MISMATCH;
        }
    }

    private JobExecutionSnapshotSupport() {}

    /**
     * 冻结单个作业定义快照条目，统一组装定义身份、系统流水线版本及完整执行定义。
     */
    public static Map<String, Object> freezeJobDefinitionEntry(JobDefinitionView job) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put(KEY_JOB_DEFINITION_ID, job.id());
        identity.put(KEY_JOB_CODE, job.jobCode());
        identity.put(KEY_JOB_TYPE, job.jobType());
        identity.put(KEY_JOB_DEFINITION_VERSION, job.version());
        SystemPipelineCatalog.forJobType(job.jobType()).ifPresent(pipeline -> {
            identity.put(KEY_SYSTEM_PIPELINE_CODE, pipeline.code());
            identity.put(KEY_SYSTEM_PIPELINE_VERSION, pipeline.semanticVersion());
        });
        identity.put(KEY_EXECUTION_DEFINITION, job);
        return identity;
    }

    /**
     * 解析工作流运行实例持有的冻结执行快照；无快照或历史空快照时返回 {@code null} 以保持向后兼容。
     */
    public static WorkflowRunExecutionSnapshot parseWorkflowRunSnapshot(WorkflowRunEntity run) {
        return WorkflowRunExecutionSnapshot.from(run);
    }

    /**
     * 判断快照是否包含已冻结的作业定义映射。
     */
    public static boolean hasFrozenJobDefinitions(WorkflowRunExecutionSnapshot snapshot) {
        return snapshot != null && snapshot.jobDefinitions() != null;
    }

    /**
     * 判断快照是否为 schema v2 及以上版本（历史 v1 快照不包含完整作业冻结定义）。
     */
    public static boolean isSchemaV2OrHigher(WorkflowRunExecutionSnapshot snapshot) {
        return snapshot != null && snapshot.schemaVersion() != null && snapshot.schemaVersion() >= SCHEMA_V2;
    }

    /**
     * 校验候选作业定义与目标身份及版本是否一致；当 {@code expectedVersion} 为空时仅校验定义 ID 与编码。
     */
    public static boolean matchesJobIdentity(
            JobDefinitionView candidate, Long jobDefinitionId, String jobCode, Integer expectedVersion) {
        if (candidate == null) {
            return false;
        }
        boolean idMatches = Objects.equals(candidate.id(), jobDefinitionId);
        boolean codeMatches = Objects.equals(candidate.jobCode(), jobCode);
        boolean versionMatches = expectedVersion == null || Objects.equals(candidate.version(), expectedVersion);
        return idMatches && codeMatches && versionMatches;
    }

    /**
     * 从冻结快照中按定义 ID、编码与期望版本查找匹配的作业定义。
     */
    public static JobDefinitionView findFrozenJob(
            WorkflowRunExecutionSnapshot snapshot, Long jobDefinitionId, String jobCode, Integer expectedVersion) {
        if (!hasFrozenJobDefinitions(snapshot)) {
            return null;
        }
        for (JobDefinitionView candidate : snapshot.jobDefinitions().values()) {
            if (matchesJobIdentity(candidate, jobDefinitionId, jobCode, expectedVersion)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 解析父工作流运行实例中的冻结作业定义，显式区分：无冻结快照、匹配成功、已有快照但版本不匹配。
     */
    public static FrozenJobResolution resolveFrozenJob(
            WorkflowRunEntity run, Long jobDefinitionId, String jobCode, Integer expectedVersion) {
        if (run == null) {
            return FrozenJobResolution.noFrozenSnapshot();
        }
        WorkflowRunExecutionSnapshot snapshot = parseWorkflowRunSnapshot(run);
        if (!hasFrozenJobDefinitions(snapshot)) {
            return FrozenJobResolution.noFrozenSnapshot();
        }
        JobDefinitionView matched = findFrozenJob(snapshot, jobDefinitionId, jobCode, expectedVersion);
        return matched != null ? FrozenJobResolution.matched(matched) : FrozenJobResolution.versionMismatch();
    }

    /**
     * 从冻结快照中查找唯一匹配的作业定义（存在多条匹配或无匹配时返回 {@code null}，避免歧义）。
     */
    public static JobDefinitionView findUniqueFrozenJob(
            WorkflowRunExecutionSnapshot snapshot, Long jobDefinitionId, String jobCode) {
        if (!hasFrozenJobDefinitions(snapshot)) {
            return null;
        }
        List<JobDefinitionView> matches = snapshot.jobDefinitions().values().stream()
                .filter(candidate -> matchesJobIdentity(candidate, jobDefinitionId, jobCode, null))
                .toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    /**
     * 校验父工作流冻结快照的 schema 版本、租户归属、工作流定义身份、节点与作业编码一致性，
     * 通过后返回对应节点冻结的作业执行定义，任意一项不匹配则返回 {@code null}。
     */
    public static JobDefinitionView resolveNodeFrozenJob(
            WorkflowRunEntity run,
            WorkflowRunExecutionSnapshot snapshot,
            String nodeCode,
            String expectedTenantId,
            String expectedJobCode) {
        if (run == null || !isSchemaV2OrHigher(snapshot) || nodeCode == null) {
            return null;
        }
        if (!Objects.equals(expectedTenantId, run.getTenantId())
                || !Objects.equals(run.getWorkflowDefinitionId(), snapshot.workflowDefinitionId())) {
            return null;
        }
        WorkflowNodeEntity node = snapshot.node(nodeCode);
        JobDefinitionView definition = snapshot.jobDefinition(nodeCode);
        if (node == null || definition == null) {
            return null;
        }
        boolean nodeReferencesJob = Objects.equals(node.getRelatedJobCode(), expectedJobCode);
        boolean definitionMatchesTenantAndJob = Objects.equals(expectedTenantId, definition.tenantId())
                && Objects.equals(expectedJobCode, definition.jobCode());
        return nodeReferencesJob && definitionMatchesTenantAndJob ? definition : null;
    }

    /**
     * 校验作业定义与快照元数据中的身份字段（ID、编码、类型、版本）是否完全一致。
     */
    public static boolean isJobMetadataConsistent(JobDefinitionView job, Map<?, ?> metadata) {
        if (job == null || metadata == null) {
            return false;
        }
        Long snapshotJobDefinitionId = parseLong(metadata.get(KEY_JOB_DEFINITION_ID));
        Integer snapshotJobDefinitionVersion = parseInteger(metadata.get(KEY_JOB_DEFINITION_VERSION));
        return Objects.equals(job.id(), snapshotJobDefinitionId)
                && Objects.equals(job.jobCode(), metadata.get(KEY_JOB_CODE))
                && Objects.equals(job.jobType(), metadata.get(KEY_JOB_TYPE))
                && Objects.equals(job.version(), snapshotJobDefinitionVersion);
    }

    private static Long parseLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return null;
    }

    private static Integer parseInteger(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        return null;
    }
}
