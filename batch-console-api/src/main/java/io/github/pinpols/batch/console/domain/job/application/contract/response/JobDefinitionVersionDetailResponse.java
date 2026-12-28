package io.github.pinpols.batch.console.domain.job.application.contract.response;

import java.time.Instant;
import java.util.List;

import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;

/** 作业定义单个不可变版本快照详情响应（defaultParams 已脱敏）。 */
public record JobDefinitionVersionDetailResponse(
        Long jobDefinitionId,
        String tenantId,
        String jobCode,
        Integer version,
        String changeType,
        Integer sourceVersion,
        String changeReason,
        String configHash,
        String savedBy,
        Instant savedAt,
        boolean current,
        String jobType,
        String bizType,
        String queueCode,
        String workerGroup,
        String windowCode,
        Boolean dagEnabled,
        String retryPolicy,
        Integer retryMaxCount,
        Integer timeoutSeconds,
        String shardStrategy,
        String executionMode,
        String watermarkField,
        String executionHandler,
        String paramSchema,
        String defaultParams,
        Integer priority,
        List<JobDependencyRuleRequest> dependencyRules) {}
