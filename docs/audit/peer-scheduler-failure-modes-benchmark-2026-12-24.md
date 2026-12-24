# 同行成熟批量调度项目故障模式深度对标与后端防御关注点（2026-12-24）

- **文档日期**：2026-12-24
- **状态**：只读调研与防御清单（评估与建议已入库，不自动授权实施；后续关注点已索引至 [当前待办总表](../plans/todo-master.md)）
- **适用范围**：`batch-platform`（OtterFlow Platform）后端控制面（`batch-trigger`、`batch-orchestrator`、`batch-console-api`）、持久化层（PostgreSQL + Kafka + Redis/Valkey）及五语言自托管 Worker SDK
- **证据边界**：
  - 同行项目数据与修复规律基于 Apache Airflow、Temporal、Apache DolphinScheduler、Dagster、Prefect、XXL-JOB、PowerJob 的公开 GitHub 仓库里程碑、Issue 轨迹与版本 Release Notes；
  - 本平台现状基于当前主干源码、Flyway 迁移与现行架构文档（[heavy-workload-guarantees.md](../architecture/heavy-workload-guarantees.md)、[outbox-architecture.md](../architecture/outbox-architecture.md)、[batch-day-timezone-dst-optimized-design.md](../design/batch-day-timezone-dst-optimized-design.md)、[runtime-compatibility-contract.md](../architecture/runtime-compatibility-contract.md)）静态核对，不代表已完成目标生产拓扑下的长稳实测。

---

## 1. 调研结论摘要

成熟分布式调度系统的稳定性并非来自某一次架构设计，而是通过**数千至上万个 PR**在真实生产负载下反复打磨边界条件换来的。对标 7 个主流开源项目后，核心判断如下：

1. **架构起点已避开一批最昂贵的历史债**：同行大量 PR 是在给早期强耦合架构打补丁（如 Airflow 2.x 强依赖 DB 轮询与行锁、DolphinScheduler 早年无代际围栏与弱状态机、XXL-JOB 单表锁触发）。`batch-platform` 已落地的**控制面/执行面解耦 + Outbox 事务派发 + Invocation Fence + 五层准入闸门 + PostgreSQL RLS + DAG 节点上限（`MAX_NODES = 200`）**，已前置绕开约一半同类经典故障。
2. **仍有 7 类中后期高发后端深水坑需要持续布防**：尤其是**整点/日终全局准入锁争抢**、**PostgreSQL 高频 MVCC 表与索引膨胀（上线 3–6 个月高发）**、**大规模 `CATCH_UP` 补跑挤爆当日正常批**、**五语言 SDK 长期运行后的版本漂移**、以及**超时重派后旧 Worker 外部副作用双写**。
3. **推进策略**：不盲目提前引入重架构（如控制面分片），而是为 7 类风险建立明确的**观测指标、压测反例与触发阈值**（见第 4 节 `PEER-OBS-01`–`07`），按真实负载与发布阶段逐项压实。

---

## 2. 主流开源同类项目演进体量与修复主战场

| 项目 | 与 `batch-platform` 重合点 | 公开演进体量（截至 2026） | 架构特征 | 更新日志高频修复主战场 |
| --- | --- | --- | --- | --- |
| **Temporal** (`temporalio/temporal`) | **极高**：可靠状态机、队列派发、多语言 Worker SDK、租约心跳 | 核心仓累计关闭 **11,000+ PR**；常年维护 450+ open issues / 570+ open PRs | 历史事件流 + 分片状态机 + 独立 Matching 队列 + 多语言 SDK | SQL 历史表批量清理（`queueRangeCompleteBatchSize`）、`executions_visibility` 索引膨胀、Worker Versioning（Build ID → Worker Deployments）排空与历史膨胀、Backlog 近似指标漂移 |
| **Apache Airflow** (`apache/airflow`) | **高**：DAG 编排、定时触发、Backfill、Web 控制台 | 3.x 单版本动辄关闭 **170–526 个 issue**（如 3.2.1 关闭 526、3.4.0 关闭 521），周均 250–380 commits | 数据库中心化多 Scheduler HA（`SELECT ... FOR UPDATE SKIP LOCKED`）；3.0 重构解耦 DB 轮询 | 整点/高密 DAG 下 `task_instance` 行锁竞争与连接池风暴、多 Scheduler 下 Backfill 乱序/卡在无状态、Zombie 任务清理竞态、Pendulum 夏令时（DST）漏跑/双跑 |
| **Apache DolphinScheduler** (`apache/dolphinscheduler`) | **极高**：Java 栈、Master/Worker 分离、多租户、补数、告警、容错 | 3.2–3.4 持续大版本收口（如 3.4.0 里程碑单批收口 71+ 核心 issue） | 去中心化 Master/Worker + 注册中心（ZooKeeper 等）+ 关系库 | `TaskOutputParameterParser` / TaskGroup 触发 Master OOM、`serial_wait` 串行等待永久死锁、Master Failover 未释放 TaskGroup 槽位、注册中心重连脑裂、任务强停卡死 `Ready to Stop`、僵尸子进程杀不掉 |
| **Dagster** (`dagster-io/dagster`) | **中高**：分区资产、资产新鲜度、Backfill、并发控制 | 数千 PR 持续演进 | Asset-first 声明式编排 + 分区物化 + Tag Concurrency Limits | 多分区 Backfill 上下游乱序、Run 成功但未物化导致 Backfill 卡在 In-Progress、Asset Freshness 传感器高负载、GraphQL 大分区查询超时 |
| **Prefect** (`PrefectHQ/prefect`) | **中**：并发槽位、工作队列、状态生命周期 | 数千 PR 持续演进 | 动态 Flow/Task + Work Queues + 全局并发槽位 | 任务取消/暂停/重置时并发槽位永久泄漏、高并发抢锁竞态 |
| **XXL-JOB** (`xuxueli/xxl-job`) | **中**：Java 定时调度、分片、Misfire、故障转移 | Java 轻量调度标杆，多年生产沉淀 | 调度中心 `JobScheduleHelper` 抢 DB 表锁/行锁 + HTTP 推执行器 | 整点高频任务触发 `MySQLTransactionRollbackException` 锁等待超时并引发雪崩 Misfire、时钟漂移或 HTTP 超时重试引发重复执行、动态扩缩容分片错位 |
| **PowerJob** (`PowerJob/PowerJob`) | **中**：Java 分布式调度、MapReduce 分片、工作流 | 持续迭代 | Akka 集群心跳 + 时间轮 + 分布式锁 | 大规模分片/广播下 Worker 过载与实例状态跟踪异常、GC 停顿/网络分区引发误 Failover 与重复创建实例 |

---

## 3. 七大后端深水区故障模式 × `batch-platform` 现状深挖

### 3.1 整点/日终放量时的数据库锁争抢与连接池风暴（`PEER-OBS-01`）

- **同行真实故障**：
  - Airflow 多 Scheduler 在 00:00 整点同时扫描 `task_instance`，即使使用 `SKIP LOCKED`，在高频状态回写与并发池检查下仍频繁出现 PostgreSQL `RowExclusiveLock` 争抢与连接数打爆（生产必须前置 PgBouncer 事务池）。
  - XXL-JOB 在高频或整点集中触发时，`JobScheduleHelper` 锁等待超时导致整批任务触发雪崩式 `schedule misfire`。
- **`batch-platform` 现状核对**：
  - ✅ **已有防线**：五层并发闸门（全局/租户/队列/分片/Worker）、Redis Bucket4j 共享速率令牌桶（故障 fail-closed）、Outbox 事务异步派发（见 [heavy-workload-guarantees.md](../architecture/heavy-workload-guarantees.md)）；实例级状态推进已采用 per-instance `pg_advisory_xact_lock`（`DefaultTaskOutcomeService`、`JobInstanceMapper`），避免跨实例误锁。
  - ⚠️ **潜在风险**：`ResourceScheduler` 在生产强制开启 `batch.resource-scheduler.global-max-running-jobs > 0`（`ResourceAdmissionStartupGuard`），全局准入在 DB 事务内获取**全局事务级 advisory lock** 后计数并推进状态。在多 Orchestrator 副本、00:00 整点瞬时涌入数千个 launch 请求时，**所有租户的准入事务会串行排队**；若锁内混入耗时 SQL 或外部网络 IO（如 Redis 抖动），会快速拉长锁持有时间并耗尽 HikariCP 连接池。
- **后续验证与防御**：
  - 在目标拓扑压测 00:00 千并发混租户 launch，专门采集全局 advisory lock 等待时长 P95/P99 与连接池活跃占比；
  - 严格守护“全局 advisory lock 持有期间零外部 RPC / 零慢扫描”不变量；若单库准入锁等待 P99 > 200ms，再评估乐观准入或租户分桶计数。

### 3.2 PostgreSQL 高频更新表膨胀（Table / Index Bloat）与历史清理雪崩（`PEER-OBS-02`）

- **同行真实故障**：
  - Temporal 的 `executions_visibility` 与 Airflow 的 `task_instance`/`xcom` 在稳定运行 3–6 个月后普遍遭遇严重 MVCC 表膨胀与 B-tree 索引膨胀（特别是含大量 `NULL` 的可选筛选列索引）。
  - 集中式 `DELETE` 清理历史数据时，不仅无法通过普通 `VACUUM` 立即归还磁盘空间，还会造成 WAL 写入尖峰、锁竞争，甚至因长查询阻塞 `autovacuum` 导致全库查询延迟陡增。
- **`batch-platform` 现状核对**：
  - ✅ **已有防线**：已有 10 张父分区表 / 107 个子分区（见 [database-partition-catalog-2026-10-18.csv](database-partition-catalog-2026-10-18.csv)）以及 `archive.*` 冷镜像表（`SuccessInstanceArchiveService.archiveOnce()` + 启动期 schema drift 守护）。
  - ⚠️ **潜在风险**：
    1. `SuccessInstanceArchiveService` 通过 `INSERT ... SELECT` + `DELETE` 搬迁运行态数据，高频 `DELETE` 与 `UPDATE`（如 `job_task` 心跳/续租、`outbox_event` 状态流转、`job_partition` 推进）会在 MVCC 层面持续堆积 dead tuples；
    2. 现有 `db/migration/` 中未见对高频热点表单独下调 `autovacuum_vacuum_scale_factor` / `autovacuum_analyze_scale_factor`（PG 默认 `0.2` 对千万级表过松），也缺少定期 `REINDEX TABLE CONCURRENTLY` 与长事务阻塞 `autovacuum` 的运维巡检基线。
- **后续验证与防御**：
  - 上线前/首月在真实 PostgreSQL 压测环境核对 `outbox_event`、`job_task`、`job_partition`、`job_instance` 的 dead tuple 增长率与索引膨胀比（`pgstattuple`）；
  - 对非分区高频表显式调优表级 `autovacuum_vacuum_scale_factor = 0.05`（或固定阈值），对已分区表优先走按时间窗口 `DETACH/DROP PARTITION` 替代批量 `DELETE`，并在监控面板纳入长事务耗时（`pg_stat_activity`）告警。

### 3.3 僵尸任务、网络分区双跑与 Failover 槽位泄漏（`PEER-OBS-03`）

- **同行真实故障**：
  - DolphinScheduler 3.2/3.3 多次修复 Master Failover 后 `TaskGroup` 槽位未释放、注册中心 `SUSPENDED → RECONNECTED` 引发脑裂、以及 Worker 掉线后远端进程杀不掉成僵尸（`kill-application-when-task-failover`）。
  - Prefect 多次修复任务取消/暂停路径上的并发槽位永久泄漏；XXL-JOB 在 HTTP 触发超时重试时容易造成业务双跑。
- **`batch-platform` 现状核对**：
  - ✅ **已有防线**：架构上已设计 `invocation fence`（代际围栏拦截旧 Worker 续租与结果上报）、`CLAIM` 防重、批量续租、`lease reclaim`、协作式取消与优雅停机；且在 `V332` 已开始显式记录 `non_idempotent_started_at`，避免非幂等任务被盲目接管。
  - ⚠️ **潜在风险**：
    1. **围栏能拦回报，拦不住外部副作用**：旧 Worker 发生长 GC 或网络分区后，Orchestrator 回收租约并派给新 Worker；旧 Worker 进程内部正在执行的外部写库/API 调用仍可能与新 Worker 并行产生双写，强依赖租户 Handler 侧幂等键或 `non_idempotent` 标记；
    2. **五语言 SDK 异常路径一致性**：Java / Python / Go / TypeScript / Rust 五套 SDK 在 `SIGTERM` 排空超时、网络半开、取消信号并发到达时，本地并发槽位计数（`currentLoad`）与后台心跳线程清理容易出现实现漂移。
- **后续验证与防御**：
  - 将“断网 30s 恢复 + `SIGKILL` 强杀 + 并发取消”纳入五语言 SDK 统一混沌契约测试，核对 `currentLoad` 归零、旧 invocation 被 fence 拒绝、非幂等任务进入人工确认而非静默重派；
  - 在 SDK 文档与接入清单中强制强调“外部写操作必须携带 `invocationId` / `idempotencyKey`”。

### 3.4 大规模补跑（`CATCH_UP` / Backfill）乱序与挤爆当日正常批（`PEER-OBS-04`）

- **同行真实故障**：
  - Airflow 3.x 反复修复多 Scheduler 并发推进 Backfill 时破坏既定日期顺序（`sort_ordinal`）或击穿 `max_active_runs=1`；
  - Dagster 出现多分区 Backfill 上游未物化却提前放行下游，或运行成功但未写物化记录导致 Backfill 永久卡在 `In-Progress`；
  - DolphinScheduler 在批量补数场景下出现 DB 连接耗尽与 Worker 分组约束失效。
- **`batch-platform` 现状核对**：
  - ✅ **已有防线**：已区分 `TriggerType.CATCH_UP`、建立补跑审批流、`BatchDaySettleScheduler` 限制单轮失败恢复上限（`FAILED_CATCH_UP_RECOVERY_LIMIT = 100`），且支持通过 `BatchDayGateService` 在冻结窗口走受控补救路径。
  - ⚠️ **潜在风险**：
    1. **资源抢占**：`CATCH_UP` 补跑目前与当日正常 `SCHEDULED` 日终批共享同一套租户/队列并发与 QPS 槽位；当运维一次性发起 30–90 天历史补跑时，极易挤占当日正常日批槽位，引发当日 SLA 违约；
    2. **多日补跑严格串行编排**：当某作业存在跨日状态依赖（必须 T-30 完成后再跑 T-29）时，批量提交多日补跑需要显式串行队列或依赖门闩，否则容易并发乱序。
- **后续验证与防御**：
  - 评估在 `ResourceScheduler` 中为 `CATCH_UP` 增加低优先级/最大占比上限（例如补跑最多占用租户或队列 30%–50% 槽位，保障当日 `SCHEDULED` 批优先准入）；
  - 明确“多日连续补跑”的串行/并行策略及在控制台可见的进度聚合视图。

### 3.5 滚动升级与多语言 SDK 版本漂移（`PEER-OBS-05`）

- **同行真实故障**：
  - Temporal 为解决在途长工作流与新代码不兼容，专门从旧 Build ID 演进到完整 Worker Deployments（Pinned vs Auto-Upgrade）；
  - Airflow 2.x → 3.x 大版本升级中，数据库迁移锁表、老 DAG 语法与新协议不兼容长期是社区投诉高发区。
- **`batch-platform` 现状核对**：
  - ✅ **已有防线**：已有 [runtime-compatibility-contract.md](../architecture/runtime-compatibility-contract.md)、[progressive-delivery-strategy.md](../runbook/progressive-delivery-strategy.md)（规定 Flyway Expand-Contract 与 Orchestrator 短混版策略），以及旧 SDK 未上报 `workerPoolCode` 时的兼容回退逻辑。
  - ⚠️ **潜在风险**：当前多语言 SDK 尚未经历多代线上混跑；真实生产中租户侧 Worker 往往落后控制面 3–6 个月不升级。任何 Kafka 事件字段删除/重命名、枚举值语义变更、或未走 Expand-Contract 的 `ALTER TABLE` 锁表 DDL，都可能在滚动发布瞬间造成在途任务反序列化失败或全网反压。
- **后续验证与防御**：
  - 建立自动化**混版回归套件**（新版 `batch-orchestrator` + 上一稳定版 SDK Worker 混跑、旧版与新版 Orchestrator 滚动混部），并将协议变更纳入 CI 向后兼容检查；
  - 严格执行 Flyway DDL 零锁表规则（新建索引强制 `CONCURRENTLY`、列变更分两阶段发布）。

### 3.6 大型 DAG / 超大回调 Payload 引发 OOM 与状态机孤儿态（`PEER-OBS-06`）

- **同行真实故障**：
  - DolphinScheduler 3.2/3.3 修复过 `TaskOutputParameterParser` 解析超大/畸形输出参数导致 Master OOM、`serial_wait` 异常态永久死锁、取消任务卡死在 `Ready to Stop`；
  - Temporal 出现过系统工作流无限 `Continue-As-New` 撑爆单分片历史存储。
- **`batch-platform` 现状核对**：
  - ✅ **已有防线**：`WorkflowDagValidator.MAX_NODES = 200` 已限制单工作流节点数；`ConsoleAtomicTaskTypeSchemaService` 对结果集行数做了 `maxResultRows` 截断；`DefaultPartitionThrottle` 与 `TenantQuotaPolicyEntity` 已约束并发分片数。
  - ⚠️ **潜在风险**：
    1. **单次回调 Payload 字节硬上限**：若租户自托管 Worker 在失败回执/输出参数中塞入数 MB 甚至数十 MB 异常栈或结果 JSON，可能放大 Kafka 消息体积、DB 写入延迟及 Orchestrator 反序列化堆内存压力；
    2. **并发终态交错留下孤儿中间态**：当“人工取消 + 租约到期回收 + Worker 晚到回报”在同一毫秒级窗口交错时，需持续验证 `WorkflowRun / NodeRun / JobInstance / Partition / Task` 五层状态机不会出现“子项已全终态但父项永久停在 `RUNNING/WAITING`”的孤儿挂起。
- **后续验证与防御**：
  - 核查并在入口/SDK 侧固化 Worker 回报 `errorMessage` / `outputPayload` 字节硬上限（超限截断并引导落对象存储/日志系统），以及单次作业展开分片总数的绝对上限；
  - 确认现有集群诊断中的“终态遗留子项 / 悬挂运行巡检”能覆盖上述并发交错场景并接入告警。

### 3.7 跨时区多租户、夏令时（DST）与跨日文件到达归属边界（`PEER-OBS-07`）

- **同行真实故障**：
  - Airflow / Temporal 在本地时区配置下，春季拨快（跳过 02:00）导致日批漏跑、秋季拨慢（重复 01:00–02:00）导致日批双跑。
- **`batch-platform` 现状核对**：
  - ✅ **已有防线**：数据库全量 UTC 存储，并已落地专门设计 [batch-day-timezone-dst-optimized-design.md](../design/batch-day-timezone-dst-optimized-design.md)。
  - ⚠️ **潜在风险**：当多租户跨越含夏令时时区（如 `America/New_York`、`Europe/London`），且外部上游文件晚到跨过业务日截止时间（Cutoff）时，文件归属 T 日还是 T+1 日、跨日依赖（T-1 → T）在 23 小时/25 小时业务日下的 SLA 截止计算，仍属于高隐蔽度边界。
- **后续验证与防御**：
  - 在测试集中保留针对 `America/New_York` 春/秋 DST 切换日的固定边界回归用例（覆盖 Cron 触发、业务日切、文件晚到归属与 SLA 截止计算）。

---

## 4. 后续关注点索引（供 `todo-master.md` 挂载与按需立项）

> 以下条目属于**中长期稳定性与规模演进关注点**，当前不阻塞单机/小规模联调；触发对应阈值或进入 Staging/生产放量阶段时，按本表逐项立项验证。

| 关注编号 | 风险主题 | 借鉴来源 | 当前防线状态 | 立项触发条件 / 验证动作 |
| --- | --- | --- | --- | --- |
| **PEER-OBS-01** | 00:00 整点千并发全局 `pg_advisory_xact_lock` 争抢 | Airflow / XXL-JOB | 🟡 已有五层闸门与锁，缺千并发混租户压测 | 目标拓扑 00:00 模拟千并发 launch 压测，采集锁等待 P99 与 HikariCP 活跃率；超阈值时剥离锁内非必要操作或评估分桶准入 |
| **PEER-OBS-02** | PostgreSQL 高频 MVCC 表/索引膨胀与归档 WAL 尖峰 | Temporal / Airflow | 🟡 已有 10 父分区表与冷归档，缺热点表 autovacuum 调优与膨胀巡检 | 上线首月起监控 `job_task`/`outbox_event`/`job_partition` dead tuple 与索引膨胀率；落地表级 `autovacuum` 调优、分区 `DROP` 替代 `DELETE` 与长事务告警 |
| **PEER-OBS-03** | 失租重派后的外部副作用双写与五语言 SDK 异常槽位泄漏 | DolphinScheduler / Prefect / XXL-JOB | 🟢 已有 Invocation Fence + `V332` 非幂等标记 | 将断网 30s / `SIGKILL` / 并发取消纳入五语言 SDK 混沌回归；SDK 接入规范固化外部写幂等键要求 |
| **PEER-OBS-04** | 大规模 `CATCH_UP` 补跑挤爆当日正常批及跨日乱序 | Airflow / Dagster / DolphinScheduler | 🟡 已有补跑审批与 `CATCH_UP` 分类，缺独立配额占比 | 出现 10+ 历史日批量补跑需求前，评估 `CATCH_UP` 队列低优先级/槽位占比上限与严格跨日串行补跑模式 |
| **PEER-OBS-05** | 滚动升级与多语言 SDK 版本漂移（Version Skew） | Temporal / Airflow | 🟡 已有 Expand-Contract 规范，缺自动化混版回归 | 首个外部租户接入 SDK 前，补齐“新 Orchestrator + 旧版 SDK Worker”与双版 Orchestrator 混部自动化回归 |
| **PEER-OBS-06** | 超大回调 Payload 引发 OOM 与并发终态交错孤儿态 | DolphinScheduler / Temporal | 🟢 已有 `MAX_NODES = 200` 与结果行数截断 | 核查并固化 Worker 回调 JSON / 错误栈字节硬上限与单作业分片展开绝对上限；验证取消+失租+晚回报交错不产生孤儿父态 |
| **PEER-OBS-07** | 跨时区 DST 切换日与晚到文件跨截止线归属边界 | Airflow / Temporal | 🟢 已全量 UTC 存储并有 DST 专项设计 | 引入欧美夏令时租户前，补充春/秋 DST 切换日的 Cron + 业务日切 + 晚到文件归属自动化回归 |
