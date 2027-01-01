# ADR-015 · Worker 端本地 outbox — report 重投与防重复执行

> **当前适用性（2026-10-24）**：REPORT 重投只重放已完成结果，不授权再次执行业务副作用。业务提交成功而报告丢失/结果未知的恢复须保留原 invocation、结果证据并按 ADR-049 核对；本地 outbox 不构成平台库与业务库的分布式原子提交。 原决策与历史阶段记录保留。

- **Status**: Accepted（2026-05-03）：HTTP REPORT 耗尽重试后写入 **平台 PG**（默认，`batch.worker_report_outbox` / Flyway **V96**）或 **SQLite**（`storage=SQLITE`）；poller `SKIP LOCKED` 多副本抢占、`PUBLISHING` 陈旧回收、续租熔断协同；Kafka offset 仍在 listener 成功后提交（与 durable outbox 顺序一致）。业务 JDBC 与 outbox **同一 PG 事务**未实现（executor 线程模型限制）。
- **Date**: 2026-05-03
- **Related**: ADR-014 (CLAIM 幂等) / docs/analysis/worker-vs-industry-2026-05-03.md P1-10

---

## 背景

当前 `DefaultTaskExecutionWrapper.execute` 路径:

```
CLAIM → 业务 execute → REPORT (HTTP POST orch)
                          ↓ 失败
                       AbstractTaskConsumer.doConsume catch
                          ↓
                       publishToDlqSafely → DLQ
                          ↓
                       运维 replay → 重新派 task → 重新 execute → 业务跑两次
```

**漏洞**:

- 业务**已成功执行**,但 REPORT 因网络抖动 / orch GC pause / 短暂不可达失败
- 当前流程把它当成"任务失败"处理,送 DLQ → 运维 replay → orch 重派 → 业务重复执行
- `LeaseRenewer` 的熔断 (P1-8) 减轻了 orch 长不可达的连锁,但**业务已成功这种情况无关熔断**

业务结果的唯一可靠来源是 `REPORT` 落到 orch 的 `job_task_result`。REPORT 失败 = 结果丢失。

## Phase 1–2（已实现）

- **开关**：`batch.worker.report-outbox.enabled`（默认 `false`）；`**storage`**：`PLATFORM_PG`（默认，依赖 orchestrator Flyway **V96**）或 `SQLITE`（`sqlite-path`）。
- **写**：`HttpTaskExecutionClient.report` 在内置 HTTP 重试耗尽后，若开关开启且 outbox UPSERT 成功，则计量 `batch.worker.report.duration{outcome=deferred_outbox}` 并返回（不向调用方抛异常）。
- **读**：短事务内 **抢占**（NEW→`PUBLISHING`）；PostgreSQL 使用 `**FOR UPDATE SKIP LOCKED`**；SQLite 双语句近似独占。随后调用 `submitReportOverHttp`；成功 DELETE；失败退避并将状态回到 NEW，直至 `**max-publish-attempts`** → `**GIVE_UP**`。
- **陈旧恢复**：定时将超时仍停在 `**PUBLISHING`** 的行重置为 **NEW**（进程崩溃回退）。
- **续租熔断**：`pause-poll-when-renew-circuit-open=true`（默认）时，`WorkerTaskLeaseRenewer` 熔断 OPEN 则跳过 poll，避免 orch 不可达时无效 hammer。
- **未纳入**：业务 `**TaskExecutionPool`** 线程内 JDBC 与 outbox **同一数据库事务**（需更大重构）；Kafka **EOS / 事务型 producer** 未引入。

## 业界对比


| 系统                | 机制                                                                                   |
| ----------------- | ------------------------------------------------------------------------------------ |
| **Temporal**      | activity 完成后 worker 持久化结果到本地,SDK 自动 retry (exponential backoff) 直到 server 接收         |
| **Kafka Streams** | EOS (exactly-once semantics) 通过 transactional producer + sink 端 atomic offset commit |
| **Airflow**       | task instance 状态写本地 SQLite,scheduler 拉取 (polling) — 与本系统反向                           |


## 决策提案

**worker 端引入 outbox**：默认持久化至 **平台 PostgreSQL**（`batch.worker_report_outbox`），可选 **SQLite** 本地文件。

### 数据流（落地）

```
业务 execute → REPORT orch →（HTTP 请求失败）UPSERT outbox（PG 或 SQLite）
                  ↓ listener 成功返回
              Kafka ack offset
              outbox poll（SKIP LOCKED）→ HTTP REPORT orch → 成功 DELETE / 失败退避
```

### 关键语义

- orch 重派路径仍由 ADR-014 **invocation_id** 回退（过期 REPORT 被拒）。
- REPORT 重试与业务线程解耦；进程重启后 PG/SQLite 未投递行由 poller 续推。
- **同事务业务 JDBC + outbox** 未纳入（见上文「不变量（落地版）」）。

### 技术选型（落地）

- **PLATFORM_PG（默认）**：`batch.worker_report_outbox`，与 worker 既有 `**JdbcTemplate`/平台 datasource** 对齐；Flyway **V96**。
- **SQLITE（可选）**：无共享 PG / 沙箱场景；需持久卷指向 `sqlite-path`。

## 影响面

**正面**:

- 业务结果不再因 REPORT 失败而丢失 → 重派/重复执行场景大幅减少
- 与 ADR-014 invocation_id 协同:重派的"过期 invocation" REPORT 被 orch 拒收,不污染 active invocation

**负面**:

- worker 容器加 SQLite 文件依赖 (volume 挂载 / persistent storage)
- 本地 outbox poll loop + 状态机
- worker 进程崩溃后本地 outbox 文件不丢失才能保证 → K8s ephemeral pod 需要 PVC
- 工时:2-3 天
  - SQLite schema + mapper
  - Worker 端 outbox writer + poller + retry
  - 与现有 LeaseRenewer 熔断协同(orch 不可达时不浪费 retry)
  - 端到端测试覆盖"REPORT 失败 → 本地缓存 → 重启后重投" 场景

## 替代方案 (被拒绝)

### A. REPORT 改 Kafka 异步

orch 端从 HTTP `/internal/tasks/{taskId}/report` 改为 Kafka topic `batch.task.result.report`,worker producer 发,orch consumer 处理。

**优点**:Kafka 持久化 + 异步,自带重投。

**否决理由**:

- 协议 breaking change (老 worker 仍走 HTTP)
- worker 仍需要"同事务 producer + ack" 机制确保业务-发布原子性
- 复杂度类似本地 outbox,但增加 Kafka 流量

### B. orch 端 polling 替代 worker push

orch 周期 poll worker 的 `/internal/results` endpoint。

**否决理由**:

- 反 push/pull 方向,worker 暴露 endpoint 增加攻击面
- 延迟敏感场景不友好

## 验收标准

- ✅ 平台 PG：`batch.worker_report_outbox`（Flyway **V96**）与嵌入式 **SQLite**（`storage=SQLITE`）二选一落地。
- ✅ HTTP REPORT 失败后 UPSERT outbox；poller `SKIP LOCKED` 抢占、`PUBLISHING` 陈旧回收、退避、`GIVE_UP`；续租熔断 OPEN 时可暂停 poll。
- ○ 建议运维演练：模拟 orch 长时间不可达 → 恢复后自动 REPORT（可作为后续 E2E 补齐）。
- ○ invocation_id：载荷字段已由 worker/report orch 路径贯通；专用集成测可按需补强。

## 不变量（落地版）

- **Kafka offset**：listener 仅在 `execute` + `report`（含 deferred enqueue）路径完整返回后才 ack；**enqueue 成功先于 offset 提交**，避免「结果未写入数据库却已提交位移」。
- `**PLATFORM_PG`**：依赖平台 PostgreSQL 耐久（worker **flyway 默认关闭**，迁移由 orchestrator 先行）。
- `**SQLITE`**：`sqlite-path` 必须 PVC / 持久卷。
- **未承诺**：业务 **business** 库 JDBC 与 outbox **同一数据库事务**（`TaskExecutionPool` 异步执行模型限制）；后续若收紧需在 adapter 层引入统一单元事务边界。

## 替代讨论

参见 worker-vs-industry-2026-05-03.md P1-10。

## 2026-10-26 空租约下的恢复边界

续租熔断只在存在待续租任务时约束租约探测。最后租约已移除后, 半开检查解除该进程的续租熔断,
允许回报发件箱按自身有界重试与退避探测 Orchestrator; 不依赖新任务或重启恢复。
此时解除熔断仅表示不再阻止独立补报, 不证明网络已经恢复, 也不授权重做业务。
真实 SQLite 与本地 HTTP 回归覆盖报告落库、空租约解除和成功补报后的记录清理。

## 2026-10-27 执行身份、领取所有权与部署边界

当前平台PG结构由V96加后续V360形成，仍由Orchestrator在Worker启动前统一迁移。V360及配套SQLite结构只用于[ADR-048](ADR-048-workflow-fresh-database-cutover.md)的全新存储、配套组件停旧启新，不支持旧运行队列原地升级或新旧组件混跑。非空旧PG队列拒绝迁移；不兼容SQLite文件保留原样并拒绝启动，禁止自动清表或搬运消息。同版本持久文件重启仍继续投递。

待发报告以租户、任务、执行身份为唯一键；相同执行再次入队更新其结果，不同执行分别保留。无执行身份的存储键用空串，载荷原字段不变。指标中的队列行数因此是报告记录数，不能当作去重后的任务数。旧执行的结果仍受服务端执行围栏裁决，拒绝按既有有界重试/放弃人工排查处理，不授权重执行业务。

领取生成独立claim_token，并和载荷一同返回。确认删除、重试、损坏载荷和重试耗尽放弃必须匹配行ID、PUBLISHING状态及凭据；再次入队、陈旧恢复和离开领取状态时旧凭据失效。迟到的HTTP成功不能删除新载荷，旧失败不能消耗新领取者预算或置为GIVE_UP。give_up.total仅在实际领取转为GIVE_UP后增加，同时包含损坏与耗尽，CAS未生效只记调试信息。

真实PG/SQLite及同版本重开、旧存储拒绝等证据见[当日验证](../../review/frontend-backend-bug-review-2026-10-27.md#backend-validation-回报队列的领取cas与执行身份验证)。本地393项Worker Core通过不代表业务库与发件箱分布式原子提交，也不替代真实集群故障验收。

## 2027-01-01 独立架构决策评估：PLATFORM_PG vs 独立本地存储（SQLite）

本节基于 `batch-common/src/main/resources/batch-defaults.yml`、`helm/batch-platform/values.yaml`、`helm/batch-platform/templates/worker-*.yaml`、`WorkerReportOutboxConfiguration.java` 与 `WorkerReportOutboxBackendGuard.java` 源码基线完成独立架构决策评估（与 2.1–2.4 解耦，**不修改生产默认开关**，维持 `enabled=false`、`storage=PLATFORM_PG`）。

### 六维对比

| 评估维度 | 维持关闭（`enabled=false`） | `PLATFORM_PG`（`batch.worker_report_outbox`） | 独立本地存储（`SQLITE` + 本地卷） |
|---|---|---|---|
| **平台库故障隔离** | 失败走 HTTP 重试→DLQ/人工或重派 | **不隔离平台库故障**（平台库不可达时写 outbox 同样失败），仅隔离 Orchestrator 短暂不可达/滚动重启 | 理论上隔离平台库写故障；但现实现 `WorkerReportOutboxBackendGuard` 启动仍强依赖平台 PG 校验 `stateful_backend_binding`，移除数据源前须另建校验承载 |
| **PVC 卷持久性** | 无状态，无卷依赖 | 复用平台 PG HA/WAL/PITR，无额外卷管理 | **高风险**：当前 Helm 模板 `worker-*.yaml` 均为无状态 `Deployment`、无 `StatefulSet` 与 PVC；挂载 `emptyDir` Pod 重建即丢积压；多副本共享 RWX/NFS 卷存在 SQLite 锁损坏风险 |
| **单写者并发** | 无 | PG `FOR UPDATE SKIP LOCKED` 原生支持多副本并发抢占与陈旧 `PUBLISHING` 回收 | SQLite 单文件写锁 + `DriverManagerDataSource`（无连接池）+ 双语句近似独占，并发下易触发 `SQLITE_BUSY` 且禁止多 Pod 共享文件 |
| **Pod 重建与缩容恢复** | 无本地状态 | **任意存活副本可无状态接管**，完整兼容 HPA / KEDA 弹性扩缩容；按默认参数（轮询 `5s`、`PUBLISHING` 陈旧阈值 `120s`、陈旧回收扫描 `60s`、每批 `8` 条），刚领取即崩溃的记录约需 **120–180s+** 进入回收并重投 | 仅 `StatefulSet` 同序数原地挂原 RWO PVC 可恢复；**缩容时高序数 PVC 滞留成为孤儿积压**，与 HPA/KEDA 冲突 |
| **离线补报去重** | 依赖 Orchestrator `invocation_id` 围栏 | 依赖 Orchestrator `invocation_id` 围栏（过期 REPORT 被拒，不复活终态） | 同左；且 `cutover-id` 仅校验配置身份切换，**不能证明旧后端积压已排空** |
| **运维复杂度** | 最低 | 低（复用平台 PG 监控、备份、告警与归档治理） | **高**（需 StatefulSet 改造、RWO PVC 生命周期管理、缩容排空 SOP 与跨副本积压观测） |

### 故障演练方案（三态对照）

按「禁用 / `PLATFORM_PG` / `SQLITE`」三态分别验证：
1. **REPORT 瞬断恢复**：模拟 Orchestrator 不可达 30s 后恢复，验证已成功任务不重做业务、最终终态一致，且过期 `invocation_id` 补报被服务端拒绝。
2. **续租熔断与积压排空**：触发 `WorkerTaskLeaseRenewer` 熔断 OPEN → 验证 `pause-poll-when-renew-circuit-open=true` 暂停无效轮询 → 恢复后按退避排空、`PUBLISHING` 陈旧回收生效。
3. **存储切换与回退**：在存在未投递行时模拟后端切换，验证 `WorkerReportOutboxBackendGuard` 阻断未声明切换，且切换前必须执行「停新写 → 确认旧库积压=0 → 变更配置与 `cutover-id`」SOP。

### 推荐结论

- **生产默认：保留关闭（`enabled=false`）**，不改变当前生产默认开关。
- **条件试点：优先 `PLATFORM_PG`**——仅当生产观测证实 Orchestrator 短暂不可达/滚动发布导致已成功任务频繁丢 REPORT 并引发重派时，按租户或单类 Worker 条件试点 `PLATFORM_PG`（兼容无状态 `Deployment` 与弹性扩缩容）。
- **独立本地存储（`SQLITE`）：不推荐生产 K8s 使用，定位为受限模式 / 逐步废弃候选**——在未完成 `StatefulSet` + RWO PVC + 缩容排空治理及 `WorkerReportOutboxBackendGuard` 去平台库解耦前，严禁在生产环境启用。
