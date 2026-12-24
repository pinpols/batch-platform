package io.github.pinpols.batch.console.domain.ops.application.contract.response;

import java.util.List;

/** 集群诊断 - 热表保留水位与分区健康只读巡检响应。 */
public record ConsoleStorageRetentionResponse(
        Long oldTerminalJobInstances,
        Long oldPublishedOutboxEvents,
        Integer runtimeThresholdDays,
        Integer outboxThresholdDays,
        List<String> missingPolicyTables,
        List<ArchivePolicyItem> archivePolicies,
        List<PartitionedTableItem> partitionedTables,
        Boolean healthy) {

    public record ArchivePolicyItem(
            String targetTable,
            Long policyRows,
            Long archiveEnabledRows,
            Long cleanupEnabledRows,
            Integer minRetentionDays) {}

    public record PartitionedTableItem(
            String tableName, Long partitionCount, String latestPartitionName, Long estimatedRows) {}
}
