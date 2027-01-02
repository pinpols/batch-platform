### Changed

- `SIMP-VER-01`：将 `docs/api/orchestrator-internal.openapi.yaml` 中 `GET /internal/workers/{workerCode}/claimed-tasks` 的响应 schema 对齐为实际返回的 12 字段 `ClaimedTaskSummaryResponse`，并删除零引用的旧 `JobTaskResponse`。
- `SIMP-VER-03`：为确认前端与脚本零调用的兼容别名路由 `GET /api/console/file-pipeline-observability` 与 `GET /api/console/file-pipeline-observability/{id}` 标记 `@Deprecated` 及 OpenAPI `deprecated: true`（保留端点，不改变运行时行为）。
- 同步入库 1.x 系统减法深度审查报告、实施方案及 `SIMP-VER-01`～`04` 取证验证记录（明确保留 `BatchRetryMessage`/`BatchDeadLetterMessage` 与 `kafka-event-schema.golden`，只读盘点 `batch-orchestrator` 53 个 `@Scheduled` 方法与 5 个纯只读指标采样器）。
