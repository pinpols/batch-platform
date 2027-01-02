# `SIMP-VER-01`～`04` 取证核查与审慎处置记录（2027-01-02）

> 基线提交：`origin/main@ee9796327`；所属方案：[`docs/plans/system-simplification-1x-plan-2027-01-02.md`](../plans/system-simplification-1x-plan-2027-01-02.md)（Phase E）；来源审查：[`docs/review/full-stack-simplification-deep-review-2027-01-02.md`](../review/full-stack-simplification-deep-review-2027-01-02.md)。

## 1. 裁定总览

| 编号 | 候选对象 | 最终裁定 | 代码/契约变更 |
|---|---|---|---|
| `SIMP-VER-01` | `JobTaskResponse` 与内部 OpenAPI | **对齐 OpenAPI 并删除** | `docs/api/orchestrator-internal.openapi.yaml` 对齐为 `ClaimedTaskSummaryResponse`；删除 `JobTaskResponse.java`；更新 `ControllerResponseMappingTest.java` |
| `SIMP-VER-02` | `BatchRetryMessage` / `BatchDeadLetterMessage` | **暂保留，禁盲删** | 0 代码改动；保留 `kafka-event-schema.golden` 契约守卫并明确退役前置条件 |
| `SIMP-VER-03` | `/api/console/file-pipeline-observability` 旧路由 & 旧 dirty 进度流 | **标弃用 + 保留端点；确认 `#1763` 生效** | Controller 标 `@Deprecated`、OpenAPI 标 `deprecated: true`（不删端点、不改行为）；记录 `#1763` 零订阅零 SQL 短路复核与退役观察窗口 |
| `SIMP-VER-04` | `batch-orchestrator` `@Scheduled` 与只读指标采样器 | **严格只读盘点，0 代码改动** | 确认主干实际为 53 个 `@Scheduled` 方法；登记 5 个纯只读 Prometheus 采样器与 `batch.shedlock.*` 观测指标供 Staging 实测 |

---

## 2. 逐项源码取证与处置依据

### 2.1 `SIMP-VER-01`：`JobTaskResponse`（已对齐内部 OpenAPI 并删除）

- **Controller 真实返回类型**：
  - `TaskController#claim`（`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/controller/TaskController.java:69`）返回 `EffectiveTaskConfig`。
  - `WorkerController#claimedTasks`（`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/controller/WorkerController.java:123-129`）对应 `GET /internal/workers/{workerCode}/claimed-tasks`，实际返回 `List<ClaimedTaskSummaryResponse>`（12 个安全摘要字段，不含 `taskPayload` / `resultSummary` / `errorMessage` / `tenantId`）。
- **唯一内部消费方**：
  - `DefaultConsoleWorkerApplicationService#claimedTasks`（`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/ops/infrastructure/DefaultConsoleWorkerApplicationService.java:125`）反序列化目标为 `List<ConsoleWorkerClaimedTaskResponse>`，12 字段与 `ClaimedTaskSummaryResponse` 完全一致。
- **五语言 SDK 与契约夹具**：
  - 扫描 `sdk/{java,go,python,typescript,rust}` 与 `docs/api/sdk-contract-fixtures/`，对 `JobTaskResponse` **0 引用**。
  - `sdk/python/src/batch_worker_sdk/internal/_http.py:25` 明确注明 `GET /internal/workers/{code}/claimed-tasks` 属于 `internal-only` 运维端点，SDK 刻意不接入。
- **文档滞后定位与处置**：
  - `docs/api/orchestrator-internal.openapi.yaml` 原 `:405-411` 与 `:2481-2512` 仍指向 28 字段 `JobTaskResponse`（滞后于 2026-10-26 安全摘要收口，见 `docs/api/console-api-protocol.md:51`）。
  - 同步将内部 OpenAPI `listClaimedTasks` 响应修正为 `ClaimedTaskSummaryResponse` 并移除 `JobTaskResponse` schema；删除 `JobTaskResponse.java`；`ControllerResponseMappingTest.java` 改为断言 `ClaimedTaskSummaryResponse.from(task)` 的 12 个安全字段与敏感字段缺席。
  - `scripts/ci/check-openapi-breaking.sh` 通过（0 ERR，仅 16 条 `response-optional-property-removed` WARN）。

### 2.2 `SIMP-VER-02`：`BatchRetryMessage` / `BatchDeadLetterMessage`（暂保留）

- **全仓与跨仓引用核查**：
  - `batch-common/src/main/java/io/github/pinpols/batch/common/kafka/BatchRetryMessage.java:6-21` 与 `BatchDeadLetterMessage.java:6-20` 在后端全部生产代码、五语言 `sdk/` 与配对前端 `../batch-console` 中均 **0 引用**。
  - 唯一引用点为 `KafkaEventSchemaGuardTest.java:38,40` 及 `batch-common/src/test/resources/kafka-event-schema.golden:2,4`。
- **实际发送载荷核查**：
  - `DeadLetterPublisher#serializeEnvelope`（`batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/infrastructure/DeadLetterPublisher.java:155-168`）向 `BatchTopics.TASK_DEAD_LETTER`（`batch.task.dead-letter`）发送的是 6 字段 JSON Map 信封：`envelopeVersion=1`、`originalPayload`、`sourceTopic`、`workerType`、`errorMessage`、`failedAt`，未复用 `BatchDeadLetterMessage`。
  - `BatchTopics.TASK_RETRY`（`batch.task.retry`）登记于 `BatchTopics.java:14`、`BatchMqTopicsProperties.java:28`、`ConsoleEventCatalogService.java:40` 与 `batch-defaults.yml:445`，当前无生产发布器序列化 `BatchRetryMessage`。
- **裁定与可删条件**：
  - **严格保留，不破坏 `kafka-event-schema.golden`**。
  - **后续可删 / 统一条件**：与运维及外部 Kafka 消费方确认无外部 DLQ/Retry 消费者依赖 `BatchRetryMessage` / `BatchDeadLetterMessage` 反序列化契约后，再通过独立 schema 治理 PR 经显式评审同步移除两 record、`KafkaEventSchemaGuardTest` 登记项与 `kafka-event-schema.golden` 对应行（若外部消费方确依赖强类型契约，则走版本化 `.v2` topic 双写迁移而非原地破坏）。

### 2.3 `SIMP-VER-03`：`/api/console/file-pipeline-observability` 旧路由 & 旧 dirty 进度流

- **旧路由 0 调用核实**：
  - 配对前端 `../batch-console/src/` 与 `scripts/` 对 `/api/console/file-pipeline-observability` **0 运行时调用**（仅 `src/types/api.generated.ts:3959,3979` 中由 OpenAPI 生成的类型定义）。
  - 后端仓库 `scripts/` 对该路径 **0 调用**。
- **兼容性弃用处置（不删端点、不改行为）**：
  - `ConsoleFilePipelineObservabilityController`（`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/web/ConsoleFilePipelineObservabilityController.java`）类及两个 `@GetMapping` 方法标 `@Deprecated`，Javadoc 指引迁往 `/api/console/queries/file-pipelines` 与 `/api/console/queries/file-pipelines/{id}`。
  - `docs/api/console-api.openapi.yaml:5947-5986` 为 `GET /api/console/file-pipeline-observability` 与 `GET /api/console/file-pipeline-observability/{id}` 添加 `deprecated: true`。
- **旧 dirty 进度流 `#1763` 主干核实与退役复审说明**：
  - 提交 `c98083175`（`perf(console-api): skip dirty pipeline_progress polling when zero subscribers and route reads to replica (#1763)`）已在 `origin/main@ee9796327` 生效。
  - `ConsolePipelineProgressDirtyPublisher#pollOnce`（`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/realtime/ConsolePipelineProgressDirtyPublisher.java:147-159`）在 `subscriptionPort != null && !subscriptionPort.hasActiveSubscribers(STREAM)` 时直接 `idleSinceLastPoll = true; scanCursor = null; return;`（零 SQL 短路）；由空载恢复订阅时回拨 `lastSeen` 至 `INITIAL_LOOKBACK_SECONDS` 并通过 `queryUpdatedSinceReadOnly` 走从库只读。
  - **退役复审条件**：沿用 `BE-ARCH-0101` 阶段 B 裁定，观察一个完整周期确认无外部 SSE 客户端订阅 `/api/console/stream/pipeline-progress/events` 且前端实时进度策略定型后，再成套退役旧 dirty 流。

### 2.4 `SIMP-VER-04`：`batch-orchestrator` `@Scheduled` 盘点（严格只读）

- **全量盘点基线**：`origin/main@ee9796327` 上 `batch-orchestrator/src/main/java` 共 **53 个 `@Scheduled` 方法**（不含注释引用，另有编程式 `OutboxPollScheduler`；严禁合并任何状态推进类调度器）。
- **5 个纯只读 Prometheus 指标采样器**（均位于 `io.github.pinpols.batch.orchestrator.infrastructure.metrics`）：

| 类名 | 方法与行号 | 调度间隔配置（默认值） | ShedLock 配置 | 暴露指标 |
|---|---|---|---|---|
| `BatchBacklogMetricsScheduler` | `sample()` (`:77-79`) | `${batch.metrics.backlog.poll-interval-millis:30000}`（30s） | `batch_backlog_metrics` (`PT1M` / `PT15S`) | `batch.outbox.pending.events`、`batch.outbox.publishing.stale.events`、`batch.outbox.duplicate.event_keys`、`batch.dead_letter.tasks.pending` |
| `JobDependencyWaitMetricsScheduler` | `sample()` (`:44-46`) | `${batch.metrics.job-dependency-wait.poll-interval-millis:30000}`（30s） | `job_dependency_wait_metrics` (`PT1M` / `PT5S`) | `batch.job_dependency.waiting`、`batch.job_dependency.wait.oldest_age_seconds`、`batch.job_dependency.wait.metrics.failures` |
| `RuntimeConsistencyMetricsScheduler` | `sample()` (`:49-53`) | `${batch.metrics.runtime-consistency.poll-interval-millis:${batch.metrics.worker-registry.poll-interval-millis:30000}}`（30s） | `runtime_consistency_metrics` (`PT1M` / `PT10S`) | `batch.worker.registry.stale_online.count`、`batch.worker.registry.draining_overdue.count`、`batch.worker.registry.decommissioned_active_claims.count`、`batch.job_instance.terminal_active_children.count` |
| `SchedulerQueueBacklogMetricsScheduler` | `sample()` (`:55-57`) | `${batch.metrics.scheduler-queue.poll-interval-millis:30000}`（30s） | `scheduler_queue_backlog_metrics` (`PT1M` / `PT10S`) | `batch.orchestrator.scheduler.queue.{created,waiting,ready,running,retrying,queued}.partitions`、`batch.orchestrator.scheduler.queue.oldest_wait.seconds` |
| `TriggerLaunchContinuityMetricsScheduler` | `sample()` (`:55-57`) | `${batch.trigger.launch.metrics.poll-interval-millis:30000}`（30s） | `trigger_launch_continuity_metrics` (`PT1M` / `PT5S`) | `batch.trigger.launch.stale_accepted.count`、`batch.trigger.launch.stale_accepted.oldest_age.seconds`、`batch.trigger.launch.request_to_instance.samples`、`batch.trigger.launch.request_to_instance.p95.seconds`、`batch.trigger.launch.continuity.metrics.failures` |

- **`batch.shedlock` 观测指标与评估基线**：
  - `MeteredLockProvider`（`batch-common/src/main/java/io/github/pinpols/batch/common/config/MeteredLockProvider.java:23-24`）暴露：`batch.shedlock.acquire.failed.total`（Counter，标签 `provider`、`reason`）与 `batch.shedlock.provider.healthy`（Gauge，标签 `provider`，`1`=健康 / `0`=异常）。
  - 生产默认后端为 Redis（`batch.shedlock.provider=redis`，`BatchShedLockAutoConfiguration.java:74`）；降级 JDBC 时落表 `batch.shedlock`（可通过 `ConsoleClusterDiagnosticMapper#shedlockAll()` 观测）。
  - 后续仅在 Staging / `BF-20261120-01` 实测证实 ShedLock 写入频次或连接池存在明显空转放大时，才评估对上述 5 个纯只读指标采样器做组内顺序编排（单子项 `try-catch` 隔离）。

---

## 3. 本地验证记录

- `bash scripts/ci/check-openapi-breaking.sh`：PASS（`console-api.openapi.yaml` 与 `orchestrator-internal.openapi.yaml` 均为 0 ERR）。
- 定向单测、SDK 契约测试、`spotless:apply` 与 `scripts/local/pre-commit-checks.sh`：见本 PR 提交说明与最终复核记录（仅代表本地单测与静态门禁通过，不替代 Staging 实测与远端 CI）。
