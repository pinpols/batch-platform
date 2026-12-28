package io.github.pinpols.batch.console.domain.job.application.contract.response;

import java.time.Instant;

/** 作业定义版本历史摘要响应。 */
public record JobDefinitionVersionSummaryResponse(
        Integer version,
        String changeType,
        Integer sourceVersion,
        String changeReason,
        String configHash,
        String savedBy,
        Instant savedAt,
        boolean current) {}
