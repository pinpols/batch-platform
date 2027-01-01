# 后端 1.0→2.0 架构收敛与基础设施减法路线图

2027-01-01 · BE-ARCH-0101 · **已定稿封存（路线图冻结归档，按阶段独立立项实施）**。核查基线为后端 `7d7503083`（`main`）及配对前端 `batch-console`。关联权威入口：[`docs/architecture/runtime-module-communication.md`](../architecture/runtime-module-communication.md)、[`docs/design/database-schema-guide.md`](../design/database-schema-guide.md)、[`scripts/db/platform-control-plane-grants.json`](../../scripts/db/platform-control-plane-grants.json)、[`scripts/db/platform-worker-grants.json`](../../scripts/db/platform-worker-grants.json)、[`docs/plans/release-decoupling-remediation-plan-2026-12-31.md`](release-decoupling-remediation-plan-2026-12-31.md)。

> **核心工程原则**：**业务能力可以继续做加法，基础设施复杂度必须开始做减法。** 严格区分「必要领域复杂度」（租约代际围栏、幂等、分片重试与断点续跑、业务日、结果版本、补偿重放、多租户 RLS、事务 Outbox）与「可消除的偶然复杂度」（生产与测试权限混装、JSONB 承载核心调度状态机、散落重复的轮询器/等待表、核心服务对 Excel 二进制格式的直接耦合）。

---

## 一、全仓源码实证核查结论（修正三处绝对化假设）

在三轮架构复评基础上，对当前 `main` 分支源码、机器授权清单与跨仓 E2E 调用链完成精确复算，固化以下事实基线：

### 1.1 `AdminTestDataCleanupMapper` 对生产数据库角色的授权污染（实测精确口径）

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":28,"rankSpacing":40},"sequence":{"mirrorActors":false}}}%%
flowchart LR
  E2E(["Playwright / 后端 E2E<br/>global-teardown.cjs"]):::entry --> C["ConsoleAdminTestDataController<br/>ConsoleAdminTestDataApplicationService<br/>(prod profile 抛 403)"]:::control
  C -->|"HTTP /internal/admin/test-data"| O["AdminTestDataCleanupController<br/>AdminTestDataCleanupService<br/>(prod profile 抛 403)"]:::control
  O --> M["AdminTestDataCleanupRepository<br/>AdminTestDataCleanupMapper.xml<br/>(位于生产 src/main)"]:::control
  M -->|"触发授权生成器赋予生产角色 DELETE"| DB[("平台 PostgreSQL<br/>45 张涉及表 / 27 张唯一 DELETE 来源表")]:::store

  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
```

- **代码防护现状**：[`ConsoleAdminTestDataApplicationService.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/ops/application/ConsoleAdminTestDataApplicationService.java) 与 [`AdminTestDataCleanupService.java`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/AdminTestDataCleanupService.java) 均已在方法入口通过 `BatchProfileSupport.isProductionProfile(environment)` 拦截生产调用（返回 `403 FORBIDDEN`），但 Controller/Service/Mapper Bean 在生产 Profile 下仍被注册且打包在 `src/main` 中。
- **数据库授权精确计算结果**（基于 [`scripts/db/platform-control-plane-grants.json`](../../scripts/db/platform-control-plane-grants.json) 实算）：
  1. `orchestrator` 角色共有 **45 张表** 的授权来源引用了 [`AdminTestDataCleanupMapper.xml`](../../batch-orchestrator/src/main/resources/mapper/AdminTestDataCleanupMapper.xml)；
  2. 其中 **5 张表** 在 `orchestrator` 角色上的**全部权限（`DELETE, SELECT`）** 仅由该清理 Mapper 引入：`batch.alert_routing_config`、`batch.archive_policy`、`batch.console_user_account`、`batch.file_error_record`、`batch.scheduled_occurrence_catch_up_audit`；
  3. 更关键的是：`orchestrator` 角色共有 **27 张表的 `DELETE` 物理删除权限 100% 仅来源于 `AdminTestDataCleanupMapper.xml`**（`batch-orchestrator` 其他生产 Mapper 对这 27 张表均无 `DELETE` 语句），涵盖 `batch.tenant`、`batch.console_user_account`、`batch.api_key`、`batch.job_definition`、`batch.workflow_definition`、`batch.workflow_node`、`batch.workflow_edge`、`batch.file_template_config`、`batch.file_channel_config`、`batch.tenant_quota_policy`、`batch.alert_routing_config`、`batch.archive_policy`、`batch.approval_command`、`batch.file_record`、`batch.file_error_record`、`batch.trigger_request`、`batch.trigger_outbox_event`、`batch.trigger_misfire_pending`、`batch.scheduled_occurrence*`、`batch.expected_work_occurrence`、`batch.outbox_event_dedup_key` 及 3 张 `*_waiting_launch` / `*_launch_wait` 表。
- **为什么不能当作“零回归风险”只从授权生成器一删了之**：
  - 配对前端 E2E 拆卸脚本（`batch-console/e2e/global-teardown.cjs` 调用 `DELETE /api/console/admin/test-data?prefix=...`）以及后端 `SdkOrdinaryLeaseRecoveryE2eIT` 在 Local / CI / **Staging 联合 E2E 验收**中真实依赖该运行态清理链路；若无区分地剥离数据库权限而不做环境分层角色隔离，受限角色下的 Staging / E2E 拆卸会直接触发 PostgreSQL `42501 insufficient_privilege`（以及跨租户 RLS 可见性阻断）。

### 1.2 复杂度棘轮不能简化为“注解计数只减不增”

- 核查 [`OrchestratorSchedulerLockContractTest.java`](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/config/OrchestratorSchedulerLockContractTest.java) 第 72–74 行确认：当前断言 `assertThat(lockedCount).isGreaterThanOrEqualTo(45)` 是**数量下限**——未来合并轮询器后若总数低于 45 会反向阻碍减法重构；同时 `OutboxPollScheduler` 等组件使用独立线程池 + 编程式 `LockingTaskExecutor`，不带 `@Scheduled` 注解。
- 工程棘轮必须从“粗粒度数量限制”升级为**精确身份与成本契约棘轮**：
  - **数据库写权限棘轮**：基于 `platform-control-plane-grants.json` 与 `platform-worker-grants.json`，精确锁定 `(角色, 表, 操作 INSERT/UPDATE/DELETE, 受控列)`，禁止未经审批新增跨领域写操作；
  - **后台循环清单棘轮**：移除 `>= 45` 硬编码下限，改为显式登记所有后台周期任务（含 `@Scheduled` 与编程式调度线程池）的身份、扫描周期、目标表、锁/分片策略与单批处理上限 `batchSize`。

### 1.3 Valkey / Redis 退出正确性路径的准确故障语义

- 当 Valkey/Redis 从业务正确性依赖中收敛后，Redis 不可达时的验收标准是**“绝不破坏幂等、互斥、配额安全边界与租约一致性”**，而非“所有路径仅表现为延迟变慢”。
- 按具体组件区分明确的故障处置契约：
  - **分布式定时锁（ShedLock Redis Provider）**：故障时 `fail-safe` 跳过本轮后台触发（见 [`ShedLockProviderFactory.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/ShedLockProviderFactory.java)）；**严禁在运行期无屏障地由单副本自动热切换至 PG 锁域**（防旧锁域尚有持有者时形成 Redis/PG 双锁域脑裂，跨锁域切换须经最长锁 TTL 排空屏障或由数据库代际围栏兜底）；
  - **缓存与广播**：退化为直查 PostgreSQL 或版本号轮询对账（性能下降、功能保持）；
  - **高频配额 / 限流 / 协调**：明确按策略执行受控等待、回退 PG 准入或显式拒绝（`429`/`503`），严禁静默放行突破配额或跨租户隔离。

---

## 二、坚决保留的核心架构资产（红线不动项）

以下设计承载平台核心可靠性与领域不变量，在 1.0–2.0 演进中**坚决保留，不推倒、不合并、不换栈**：

| 资产维度 | 保留决策与边界 |
|---|---|
| **技术底座** | PostgreSQL 19 + Kafka 4.4 + **Quartz JDBC JobStore（正式生产定时调度引擎长期保留）** + JDK 25 LTS + Spring Boot 4.2 + MyBatis 4.1 原子 SQL（不换语言、不换重型 ORM、不搞全量内存态教条 DDD） |
| **执行拓扑与多语言生态** | 控制面（`console-api` / `trigger` / `orchestrator` 逻辑边界）+ 五类平台 Worker + 五语言自托管 SDK |
| **五层核心运行模型** | `WorkflowRun` → `WorkflowNodeRun` → `JobInstance` → `JobPartition`（稳定逻辑分片与 `ADR-038` 断点续跑锚点）→ `JobTask`（单次执行尝试与 `invocation_id` 租约围栏），**绝不合并 `Partition` 与 `Task`** |
| **分布式一致性原语** | `invocation_id` / `claim_token` 代际围栏、状态变更与事务 Outbox 原子同提交、多租户强制 RLS、业务日与结果版本（`result_version`）、补偿/重放/断点续跑语义 |
| **不同故障域的 Outbox 物理隔离** | 控制面事务 `outbox_event`（平台 PG）与 Worker 本地可靠回报 `worker_report_outbox`（支持本地 `SQLITE` 隔离控制面网络/PG 故障）保持物理存储分离，仅复用引擎代码骨架 |

---

## 三、1.0 → 2.0 四阶段架构收敛路线图

### 阶段 1.0：安全投产与生产权限/棘轮收口（当前投产前唯一允许的结构动作）

> **实施状态（2027-01-01）**：阶段 1.0 P0 已在本机完成实现与验证（分支 `feat/be-arch-0101-p0-prod-privilege-and-ratchet`，未提交/未建 PR）；1.1–2.0 仍按原计划冻结。证据见 [`docs/verifications/be-arch-0101-p0-2027-01-01.md`](../verifications/be-arch-0101-p0-2027-01-01.md)。

**目标**：冻结核心运行模型与外部协议，彻底剥离生产环境非必要 `DELETE` 权限并建立精确防膨胀棘轮。

1. **P0 · 测试数据清理能力与生产运行环境彻底隔离**：
   - **环境分层正向白名单装配（Fail-Closed）**：为 `ConsoleAdminTestDataController`、`ConsoleAdminTestDataApplicationService`、`AdminTestDataCleanupController`、`AdminTestDataCleanupService`、`AdminTestDataCleanupRepository`（含对应 Mapper 暴露边界）采用**正向环境白名单**（仅显式允许 `local` / `test` / `e2e` / `staging` Profile，禁止使用易在未知环境名下 fail-open 的负向 `!prod` 排除）结合显式默认关闭开关 `batch.admin.test-data-cleanup.enabled=false`，确保 **Production 及任何未显式授权环境根本不注册清理 Bean、不暴露 HTTP 路由**，并同步验证数据库角色无隐式权限继承及独立清理数据源隔离。
   - **数据库权限双轨拆分**：升级 [`scripts/db/generate-platform-worker-grants.py`](../../scripts/db/generate-platform-worker-grants.py) 与角色授权脚本——**生产 `platform-control-plane-roles.sql` 完全排除 `AdminTestDataCleanupMapper.xml`**（一次性撤销生产 `orchestrator_role` 在 5 张配置/审计表上的全部访问权及 27 张表上的 `DELETE` 权限）；单独生成仅限 Local / E2E / Staging 显式开启时授予独立受限清理角色（或测试环境 overlay）的 `test-data-cleanup-role.sql`。
   - **回归验证**：分别在 Production Profile（验证 Bean 不存在、路由 404、`orchestrator_role` 执行 `DELETE FROM batch.job_definition` 被 PG `42501` 拒绝）与 Staging/E2E 受限角色环境（验证 Playwright `global-teardown.cjs` 与 `SdkOrdinaryLeaseRecoveryE2eIT` 清理全绿）双轨留证。
2. **P0 · 升级精确架构棘轮守卫**：
   - 修改 [`OrchestratorSchedulerLockContractTest.java`](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/config/OrchestratorSchedulerLockContractTest.java)：移除 `.isGreaterThanOrEqualTo(45)` 下限锁死，升级为基于显式注册清单（涵盖 `@Scheduled` 与编程式后台循环）的精确契约守卫；
   - 在 `generate-platform-worker-grants.py` 增加跨模块写权限精确快照守卫，禁止新增未经审查的跨领域表/列写权限。

### 阶段 1.1：领域模型局部减法（投产稳定后首波高收益治理）

1. **文件到达与齐套状态强类型化 + 单一写权威切换（五步安全迁移）**：
   - 将散落在 `batch.file_record.metadata_json` 中的核心调度字段拆分为：`file_record` 单文件强类型列（`upload_mode`、`arrival_confirmed_at`、`scanner_accepted`、`reconciled`）+ 独立的 **`batch.file_group_arrival` 文件组齐套状态表**（由 `Orchestrator` 独占写权限，`Import Worker` 仅上报单文件到达事实，`Console API` 只读强类型表）。
   - 严格按 **五步法** 推进，杜绝混跑期双写撕裂：
     1. **Expand**：新增 `file_group_arrival` 表与 `file_record` 强类型列，保持旧 `metadata_json` 为当前权威；
     2. **Backfill**：分批幂等回填存量热表与 `archive.file_record_archive` 冷表，清洗缺失值与时间格式，并建立对在途新写入行的**增量追平水位机制**；
     3. **Shadow**：影子双算比对新旧模型在齐套判定、到达确认、超时排序与 Sensor 触发上的一致性（零差异达成前不切流）；
     4. **Cutover**：确认旧版 Worker 已全部退出旧 JSON 状态写入路径且增量水位追平后，通过显式权威版本开关切换至 `Orchestrator` + 强类型表/列（保留切换异常一键回退旧权威模型的回滚路径）；
     5. **Contract**：Console、Sensor、归档链路全量稳定运行后，清理旧 JSON 状态键与冗余表达式/GIN 索引。
2. **`ConfigPackage` 内核契约与 Excel 格式解耦**：
   - 确立版本化 JSON/YAML 结构为控制面唯一权威配置包契约（原生支持 GitOps Diff 审查）；将 4,000+ 行 Apache POI 多 Sheet 解析/渲染收敛为边缘导入导出转换器。
3. **超长事务脚本局部提纯**：
   - 对 `DefaultCompensationService`、`BatchDayReplayService`、`DefaultWorkflowNodeDispatchService` 等千行服务，将状态转移判定提纯为无 I/O 的 Java 纯函数（`TransitionResult transition(state, event, context)`），数据库侧继续保留 CAS、租约校验与 Outbox 原子 SQL。

### 阶段 1.2：基础设施原语减法（压降空载轮询底噪与协调复杂度）

1. **后台扫描器收敛为四大标准引擎骨架**（共享领取/退避/可观测协议，保留跨故障域物理表隔离）：
   - **Timer Engine**：统一承载延迟重试、超时检查与到期推进；
   - **Outbox Engine**：统一封装批量 CAS 领取、`claim_token`、并发投递、退避与死信治理骨架（物理上保留平台 PG `outbox_event` 与 Worker 本地 `SQLITE/PG` `worker_report_outbox` 故障域隔离）；
   - **LaunchGate Engine**：统一收口文件齐套、上游作业依赖、日历依赖、时间窗口、配额与业务日开日等待状态机；
   - **Reconciliation Engine**：收口低频租约回收、孤儿修复与跨存储对账兜底。
2. **Valkey / Redis 正确性依赖收敛**：
   - 逐项梳理 ShedLock、配额计数、动态分片成员与缓存广播在 Redis 故障时的确定性行为（`fail-safe` 跳过/等待、PG 回退或显式拒绝），配套 Chaos / Toxiproxy 故障注入回归。

### 阶段 2.0：深水区架构减法（需完整等价性回归与生产基准护航）

1. **Worker 控制面与数据面访问彻底分离**：
   - 高频/大数据量路径先行改造：`file_error_record` 大批量坏行明细卸载至对象存储 sidecar；chunk `pipeline_progress` 节流/批量上报须严格与业务事务提交边界、幂等 `ON CONFLICT` / 代际围栏对齐（确保扩大故障重跑窗口时不降低 `ADR-038` 断点续跑的数据可靠性）；对象扫描协调状态独立隔离；
   - 低频控制面状态（文件登记、阶段终态）收口至控制面批量幂等协议，最终切断业务 Worker 对平台核心控制面表的 JDBC 耦合。
2. **评估独立 `Schedule` 领域边界与内部步骤观测表收敛（Quartz 长期保留，移出 1.0–2.0 替换范围）**：
   - **Quartz 长期保留原则**：Quartz 作为当前正式生产调度引擎长期保留，**不纳入 1.0–2.0 强制替换范围**。[`ADR-033`](../architecture/adr/ADR-033-quartz-to-wheel-scheduler.md) 仅作为历史提案与撤销经验参考（证明内存时间轮方案能力不对等且双引擎维护成本过高），其原有的实施阶段与数值阈值均已失效、不再具有约束力。未来仅当实际生产集中峰值窗口（如日切、日终、月末风暴）出现持续性调度瓶颈，且现有配置、数据库与批量触发调优仍无法满足 SLO 时，才独立立项重新制定新 ADR 评估成熟持久化开源调度组件（不再次采用裸内存时间轮，亦不从零自研调度内核），并完成完整业务语义等价、故障恢复与灰度回滚验证。
   - **审慎评估独立 `Schedule` 模型**：独立 `Schedule` 领域模型与底层调度引擎选型解耦，不以替换 Quartz 为前提；但鉴于方案 B 与 `ADR-048` 已将 `TriggerRequest`、`scheduled_occurrence`、`expected_work_occurrence`、批日补跑/重放及归档统一收敛到 `Workflow` 顶层运行根，拆分独立 `Schedule` 属于跨全链路的顶层模型重划（高复杂度），在 2.0 阶段仅做收益与跨链路改造成本评估，不预设激进工期。同步评估内部步骤观测表（`job_step_instance` vs `pipeline_step_run`）收敛。

---

## 四、量化衡量指标（替代单纯数表/数代码行）

每阶段改造前后必须在同等业务负载与数据集下采集可比基线，以真实运行指标衡量减法成效：

| 维度 | 核心观测指标 | 验收方向与红线 |
|---|---|---|
| **资源底噪** | 空载 PostgreSQL QPS、空载 Valkey/Redis QPS、控制面常驻 CPU / JVM RSS | **显著下降**（随轮询器收敛阶梯压降） |
| **执行写放大** | 单次标准单作业 / DAG 作业全生命周期总 SQL 执行次数与 WAL 产生量 | **下降**（不增加长事务锁持有时间） |
| **连接与扩展性** | 控制面 PG 总连接数随 Worker 副本扩容的增长斜率 | **趋近解耦**（Worker 横向扩容不再线性消耗平台库连接） |
| **安全最小权限** | 生产运行时角色跨模块非必要写权限（尤其配置/定义表 `DELETE`） | **1.0 P0 直接归零** |
| **SLO 与可靠性红线** | 调度触发延迟 P95/P99、租约故障恢复时间（RTO）、幂等与多租户隔离测试集、对外 API / 五语言 SDK 契约 | **零退化、零缩水** |
