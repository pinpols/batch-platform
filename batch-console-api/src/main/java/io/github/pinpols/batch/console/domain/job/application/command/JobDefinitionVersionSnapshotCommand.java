package io.github.pinpols.batch.console.domain.job.application.command;

import lombok.Builder;

import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer.CanonicalizedConfig;

/** 一次已保存作业定义的不可变版本快照写入输入。 */
@Builder
public record JobDefinitionVersionSnapshotCommand(
        String tenantId,
        Long jobDefinitionId,
        String jobCode,
        Integer version,
        CanonicalizedConfig canonicalized,
        String changeType,
        Integer sourceVersion,
        String changeReason,
        String savedBy) {}
