package io.github.pinpols.batch.console.domain.job.infrastructure;

import java.util.List;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;
import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionEntity;
import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionVersionEntity;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionVersionMapper;
import io.github.pinpols.batch.console.domain.job.param.JobDefinitionMaintenanceUpdateParam;
import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer;
import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer.CanonicalizedConfig;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;

/** 写入作业定义不可变版本快照，供 API 写路径与配置导入写路径共用。 */
@Component
@RequiredArgsConstructor
public class JobDefinitionVersionRecorder {

    private final JobDefinitionVersionMapper versionMapper;
    private final JobExecutionConfigCanonicalizer canonicalizer;

    public CanonicalizedConfig canonicalizeEntity(
            JobDefinitionEntity entity, List<JobDependencyRuleRequest> dependencyRules) {
        return canonicalizer.fromEntity(entity, dependencyRules);
    }

    public CanonicalizedConfig canonicalizeMaintenance(
            JobDefinitionView existing,
            JobDefinitionMaintenanceUpdateParam param,
            List<JobDependencyRuleRequest> dependencyRules) {
        return canonicalizer.fromMaintenance(existing, param, dependencyRules);
    }

    public void recordSnapshot(
            String tenantId,
            Long jobDefinitionId,
            String jobCode,
            Integer version,
            CanonicalizedConfig canonicalized,
            String changeType,
            Integer sourceVersion,
            String changeReason,
            String savedBy) {
        JobDefinitionVersionEntity entity = new JobDefinitionVersionEntity();
        entity.setTenantId(tenantId);
        entity.setJobDefinitionId(jobDefinitionId);
        entity.setJobCode(jobCode);
        entity.setVersion(version);
        entity.setConfigHash(canonicalized.configHash());
        entity.setConfigSnapshot(canonicalized.canonicalJson());
        entity.setChangeType(changeType);
        entity.setSourceVersion(sourceVersion);
        entity.setChangeReason(EmptyValues.hasText(changeReason) ? changeReason.trim() : null);
        entity.setSavedBy(savedBy);
        versionMapper.insertVersionSnapshot(entity);
    }
}
