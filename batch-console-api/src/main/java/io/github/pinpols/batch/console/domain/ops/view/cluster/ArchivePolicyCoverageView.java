package io.github.pinpols.batch.console.domain.ops.view.cluster;

/** 集群诊断 - 归档保留策略覆盖摘要只读投影。 */
public record ArchivePolicyCoverageView(
        String targetTable,
        Long policyRows,
        Long archiveEnabledRows,
        Long cleanupEnabledRows,
        Integer minRetentionDays) {}
