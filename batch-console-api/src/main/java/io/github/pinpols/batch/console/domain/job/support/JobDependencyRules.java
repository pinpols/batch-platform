package io.github.pinpols.batch.console.domain.job.support;

import java.util.List;

import io.github.pinpols.batch.common.utils.CodeNormalizer;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;

/** 从作业定义查询投影解析当前完整依赖规则，兼容规范边表与旧版单值列。 */
public final class JobDependencyRules {

    private JobDependencyRules() {}

    public static List<JobDependencyRuleRequest> existingRules(JobDefinitionView job) {
        if (job.getJobDependencyRules() != null && EmptyValues.isNotEmpty(job.getJobDependencyRules())) {
            return job.getJobDependencyRules().stream()
                    .map(rule -> new JobDependencyRuleRequest(rule.upstreamJobCode(), rule.bizDateAlignment()))
                    .toList();
        }
        if (job.getDependsOnJobCodes() != null && EmptyValues.isNotEmpty(job.getDependsOnJobCodes())) {
            return job.getDependsOnJobCodes().stream()
                    .map(code -> new JobDependencyRuleRequest(code, "SAME_DAY"))
                    .toList();
        }
        String legacy = CodeNormalizer.trimToNull(job.getDependsOnJobCode());
        return legacy == null ? List.of() : List.of(new JobDependencyRuleRequest(legacy, "SAME_DAY"));
    }
}
