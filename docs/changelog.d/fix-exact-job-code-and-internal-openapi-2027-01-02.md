### Fixed

- 将 `JobDefinitionQueryRequest` 与 `JobInstanceQueryRequest` 的 `exactJobCode` 参数长度上限统一对齐为 `128`（同步 `docs/api/console-api.openapi.yaml` 的 `maxLength: 128`），避免 65–128 字符合法作业编码在精确查询时被误拒。
- 补齐 `docs/api/orchestrator-internal.openapi.yaml` 中 `ClaimedTaskSummaryResponse.jobPartitionId` 的 `nullable: true` 与 `taskSeq` 的 `format: int32`。
