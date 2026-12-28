package io.github.pinpols.batch.console.domain.job.application.contract.response;

import java.util.List;

/** 作业定义两个版本之间的字段级对比响应。 */
public record JobDefinitionVersionDiffResponse(
        Long jobDefinitionId,
        String tenantId,
        String jobCode,
        Integer fromVersion,
        Integer toVersion,
        String fromConfigHash,
        String toConfigHash,
        boolean identical,
        List<FieldDiff> differences) {

    public record FieldDiff(String field, Object fromValue, Object toValue) {}
}
