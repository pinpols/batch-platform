package io.github.pinpols.batch.console.domain.ops.view.cluster;

/** 集群诊断 - 分区表覆盖与估算行数只读投影。 */
public record PartitionedTableSummaryView(
        String tableName, Long partitionCount, String latestPartitionName, Long estimatedRows) {}
