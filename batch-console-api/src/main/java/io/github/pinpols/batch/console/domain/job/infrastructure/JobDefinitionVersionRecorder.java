package io.github.pinpols.batch.console.domain.job.infrastructure;

import java.util.List;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.job.application.command.JobDefinitionVersionSnapshotCommand;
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

    public void recordSnapshot(JobDefinitionVersionSnapshotCommand command) {
        JobDefinitionVersionEntity entity = new JobDefinitionVersionEntity();
        entity.setTenantId(command.tenantId());
        entity.setJobDefinitionId(command.jobDefinitionId());
        entity.setJobCode(command.jobCode());
        entity.setVersion(command.version());
        entity.setConfigHash(command.canonicalized().configHash());
        entity.setConfigSnapshot(command.canonicalized().canonicalJson());
        entity.setChangeType(command.changeType());
        entity.setSourceVersion(command.sourceVersion());
        entity.setChangeReason(
                EmptyValues.hasText(command.changeReason())
                        ? command.changeReason().trim()
                        : null);
        entity.setSavedBy(command.savedBy());
        versionMapper.insertVersionSnapshot(entity);
    }
}
