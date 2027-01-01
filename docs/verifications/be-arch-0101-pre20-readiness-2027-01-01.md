# BE-ARCH-0101 2.0 准入条件 #4 与 #5 本地基线、关键链路回归及回退对账演练记录（2027-01-01）

- **关联方案**：[`docs/plans/backend-architecture-convergence-plan-2027-01-01.md`](../plans/backend-architecture-convergence-plan-2027-01-01.md) §4.1–§4.3（准入条件 #4 性能与容量基线、准入条件 #5 回归测试与回退机制）
- **验证基线**：`origin/main` `aa0eb970d0eedba14e06c267c1d42091fc77777c`（`#1747`）；独立干净工作树 `/tmp/bp-pre20-evidence`，分支 `docs/be-arch-0101-pre20-readiness-evidence`；**未修改任何生产 Java 代码**
- **验证日期（UTC）**：`2027-01-01`（`08:07:34Z`–`08:15:50Z`）
- **总体结论**：**本地单机 PG 19.0 / JDK 25 基线、157 项关键链路回归与两项真实回退/对账演练已形成可复现证据**；同时捕获 `ArchiveDiagnosticCadenceProbeIT` 在 PG 19.0 默认 `jit=off` 下的 1 项环境假设失败。**本记录仅代表本地可复现基线，不替代 Staging / 生产同拓扑容量压测与目标库换权签收；§4.3 2.0 准入仍维持「暂不启动 / 待外部环境补验」。**

---

## 一、运行环境与拓扑固定

| 维度 | 实测值 |
|---|---|
| 代码提交 | `aa0eb970d0eedba14e06c267c1d42091fc77777c`（`origin/main`） |
| 宿主机 | macOS `15.7.3`（Build `24G419`），Apple M1，8 逻辑核，16 GiB 物理内存 |
| JVM | OpenJDK Temurin `25.0.5.1+2-LTS`（`aarch64`，探针最大堆 4 GiB） |
| 容器引擎 | OrbStack / Docker Engine `29.10.2`（8 CPUs，8,034 MiB VM 内存） |
| PostgreSQL（集成测试） | Testcontainers `2.0.5` + `postgres:19.0`（按测试 JVM 独立冷启，Flyway v1–v12 全量建库） |
| PostgreSQL（本地演练库） | `batch-postgres-primary`（`postgres:19.0` Debian `19.0-2.pgdg13+1` aarch64，Flyway 最新版本 `406`） |
| 同机其他基础设施 | `apache/kafka:4.4.0`、`valkey/valkey:9.2.2`、`rustfs/rustfs:1.1.0` |

---

## 二、准入条件 #4：本地可复现性能与成本基线

> **口径声明**：以下数据均为单机 OrbStack + PG 19.0 诊断口径基线，用于后续同机同版本迭代对比，**不可直接外推为 Staging 或生产集群的日切容量阈值**。

### 2.1 `ArchiveDiagnosticCadenceProbeIT`（独立运行于新 PG 19.0 容器）

- **执行命令**：
  ```bash
  ./mvnw -o -ntp -pl batch-orchestrator -Dtest=ArchiveDiagnosticCadenceProbeIT -Dsurefire.failIfNoSpecifiedTests=false test
  ```
- **执行窗口**：`2027-01-01T08:07:34Z` → `08:08:50Z`（总耗时 `1m14s`，测试类耗时 `29.70 s`）
- **用例结果**：`Tests run: 2, Failures: 1, Errors: 0, Skipped: 0`
  1. **归档诊断频率对照探针（3 组配对 × 29 条可归档实例，`batch-size=10`，每轮 3 批 `[10, 10, 9]`）**：**PASS**

| 配对轮次 | 模式 | 诊断 SQL 次数 | 诊断 SQL 耗时 (ms) | 候选查询 SQL 耗时 (ms) | 整轮墙钟 (ms) | 归档速率 (inst/s) | 墙钟变化 |
|---|---|---:|---|---:|---:|---:|---:|
| `pair-0` | `legacy`（逐批诊断） | 3 | `[44.44, 19.95, 21.93]`（合计 `86.33`） | `82.85` | `418.18` | `69.35` | 基线 |
| `pair-0` | `scheduler`（每轮一次） | 1 | `[24.49]` | `85.89` | `373.16` | `77.71` | `-10.8%` |
| `pair-1` | `legacy`（逐批诊断） | 3 | `[23.16, 23.73, 18.31]`（合计 `65.21`） | `39.44` | `394.92` | `73.43` | 基线 |
| `pair-1` | `scheduler`（每轮一次） | 1 | `[29.72]` | `70.18` | `316.09` | `91.74` | `-20.0%` |
| `pair-2` | `legacy`（逐批诊断） | 3 | `[19.28, 17.01, 1.80]`（合计 `38.10`） | `30.95` | `266.55` | `108.80` | 基线 |
| `pair-2` | `scheduler`（每轮一次） | 1 | `[21.34]` | `25.45` | `181.20` | `160.04` | `-32.0%` |

  - 结论：每轮诊断 SQL 调用数稳定下降 `66.7%`（`3 → 1`），3 组配对墙钟下降 `10.8%–32.0%`（中位数 `-20.0%`），未见锁等待放大。
  2. **真实发现（`FAIL`）**：`ArchiveDiagnosticCadenceProbeIT.shouldRestoreJitAfterCommitAndRollbackOnSameConnection` 失败（`0.027 s`，第 135 行 `expected: "on" but was: "off"`）。原因：PG 19.0 测试容器当前会话默认 `jit=off`，测试前置假设 `SHOW jit` 初始值为 `"on"`，导致在进入 `SET LOCAL jit = off` 提交/回滚恢复断言前即失败。本轮按约束不改动生产/测试 Java 代码，登记为 PG 19.0 探针夹具适配项。

### 2.2 `LaunchInitialDispatchCostIntegrationTest` 与 `ResourceAdmissionConcurrencyIntegrationTest`

- **执行命令**：
  ```bash
  ./mvnw -o -ntp -pl batch-orchestrator -Dtest='LaunchInitialDispatchCostIntegrationTest,ResourceAdmissionConcurrencyIntegrationTest' -Dsurefire.failIfNoSpecifiedTests=false test
  ```
- **执行窗口**：`2027-01-01T08:09:22Z` → `08:10:21Z`（总耗时 `58.436 s`）
- **用例结果**：**`21/21 PASS`**（0 Failures, 0 Errors, 0 Skipped）
  - `LaunchInitialDispatchCostIntegrationTest`（`3/3 PASS`，`11.59 s`）：
    - 首层扇出宽度 `1` 节点 → **`150 ms`**
    - 首层扇出宽度 `8` 节点 → **`670 ms`**
    - 首层扇出宽度 `32` 节点 → **`2,838 ms`**
    - 32 个长编码首节点（拼接超过旧 128 字符列宽）完整派发 + 同请求重投幂等（仍为 1 个根运行、32 个首节点）+ `127/128/129` 字符边界全部通过。
  - `ResourceAdmissionConcurrencyIntegrationTest`（`18/18 PASS`，`42.61 s`）：真实 PostgreSQL 19.0 事务下新启动与等待释放争抢最后槽位、配额并发准入与唤醒调度 18 项全部通过。

---

## 三、准入条件 #5：关键链路回归与真实 PG 19.0 回退对账演练

### 3.1 覆盖 §4.1 核心域的真实 PG 19.0 关键链路回归（`157/157 PASS`）

- **执行命令 1（调度 / DST / Misfire / DAG / Join / 分片 / 租约围栏 / 重放）**：
  ```bash
  ./mvnw -o -ntp -pl batch-trigger,batch-orchestrator,batch-console-api \
    -Dtest='CronExpressionAdapterTest,QuartzScheduledFireEnumeratorTest,CalendarBizDateResolverTest,QuartzMisfireRecoveryIntegrationTest,ScheduledOccurrenceMapperIntegrationTest,TriggerMisfirePendingMapperIntegrationTest,TriggerRequestSettlementFenceMapperIntegrationTest,PartitionJoinPromotionIntegrationTest,WorkflowRunTerminationConcurrencyIntegrationTest,CrossDayDependencyReconcilerIntegrationTest,ReportInvocationFenceIntegrationTest,ReplayExecutionIdentityIntegrationTest,ConcurrentTaskClaimIntegrationTest,ExactlyOnceCrashRecoveryIntegrationTest,AdminTestDataCleanupDedicatedDataSourceIntegrationTest,AdminTestDataCleanupRestrictedRoleIntegrationTest,PlatformControlPlaneRolesSqlIntegrationTest' \
    -Dsurefire.failIfNoSpecifiedTests=false test
  ```
- **执行命令 2（含 `-am` 刷新 `batch-common` / `batch-test-support` 反应器依赖后的权限与清理隔离实测）**：
  ```bash
  ./mvnw -o -ntp -pl batch-console-api,batch-orchestrator -am \
    -Dtest='PlatformControlPlaneRolesSqlIntegrationTest,AdminTestDataCleanupDedicatedDataSourceIntegrationTest,AdminTestDataCleanupRestrictedRoleIntegrationTest' \
    -Dsurefire.failIfNoSpecifiedTests=false test
  ```
  > **工程卫生记录**：命令 1 首次在全新工作树中未带 `-am`，Maven 从 `~/.m2/repository` 解析到旧提交的 `batch-test-support`（缺少 `#1747` 新增的 `batch.admin.test-data-cleanup.enabled=true` 测试默认配置），导致两项清理隔离测试报 404/`prod_forbidden`；命令 2 补齐 `-am` 后反应器内编译最新 `batch-common` 与 `batch-test-support`，3 类共 6 项在 PG 19.0 真库下全部通过。

| §4.1 业务域 | 模块 | 测试类 | 用例数 | 耗时 | 结果 |
|---|---|---|---:|---:|---|
| 计划、DST、日历与补跑 | `batch-trigger` | `CronExpressionAdapterTest` | 19 | `0.057 s` | PASS |
| 计划、DST、日历与补跑 | `batch-trigger` | `CalendarBizDateResolverTest` | 9 | `0.011 s` | PASS |
| 计划、DST、日历与补跑 | `batch-trigger` | `QuartzScheduledFireEnumeratorTest` | 5 | `0.189 s` | PASS |
| 计划、DST、日历与补跑 | `batch-trigger` | `QuartzMisfireRecoveryIntegrationTest`（PG 19） | 9 | `29.23 s` | PASS |
| 计划、DST、日历与补跑 | `batch-trigger` | `ScheduledOccurrenceMapperIntegrationTest`（PG 19） | 34 | `15.45 s` | PASS |
| 计划、DST、日历与补跑 | `batch-trigger` | `TriggerMisfirePendingMapperIntegrationTest`（PG 19） | 13 | `6.897 s` | PASS |
| 计划、DST、日历与补跑 | `batch-trigger` | `TriggerRequestSettlementFenceMapperIntegrationTest`（PG 19） | 2 | `0.988 s` | PASS |
| 依赖、DAG、Join 与终止并发 | `batch-orchestrator` | `PartitionJoinPromotionIntegrationTest`（PG 19） | 14 | `16.33 s` | PASS |
| 依赖、DAG、Join 与终止并发 | `batch-orchestrator` | `CrossDayDependencyReconcilerIntegrationTest`（PG 19） | 13 | `3.009 s` | PASS |
| 依赖、DAG、Join 与终止并发 | `batch-orchestrator` | `WorkflowRunTerminationConcurrencyIntegrationTest`（PG 19） | 5 | `1.073 s` | PASS |
| 分片、续跑、租约围栏与重放 | `batch-orchestrator` | `ReplayExecutionIdentityIntegrationTest`（PG 19） | 19 | `32.88 s` | PASS |
| 分片、续跑、租约围栏与重放 | `batch-orchestrator` | `ConcurrentTaskClaimIntegrationTest`（PG 19） | 4 | `10.68 s` | PASS |
| 分片、续跑、租约围栏与重放 | `batch-orchestrator` | `ExactlyOnceCrashRecoveryIntegrationTest`（PG 19） | 3 | `0.296 s` | PASS |
| 分片、续跑、租约围栏与重放 | `batch-orchestrator` | `ReportInvocationFenceIntegrationTest`（PG 19） | 2 | `0.406 s` | PASS |
| 权限收缩与清理隔离 | `batch-orchestrator` | `AdminTestDataCleanupDedicatedDataSourceIntegrationTest`（PG 19） | 1 | `13.56 s` | PASS |
| 权限收缩与清理隔离 | `batch-orchestrator` | `AdminTestDataCleanupRestrictedRoleIntegrationTest`（PG 19） | 2 | `3.631 s` | PASS |
| 权限收缩与清理隔离 | `batch-console-api` | `PlatformControlPlaneRolesSqlIntegrationTest`（PG 19） | 3 | `9.853 s` | PASS |
| **合计** | **3 模块** | **17 个测试类** | **157** | — | **157/157 PASS** |

### 3.2 演练 A：本地 PG 19.0 逻辑备份、旁路恢复、RLS 重建与 RTO 校验（`dr-drill.sh`）

- **执行命令**：
  ```bash
  bash scripts/db/backup/dr-drill.sh --strict-rto
  ```
- **执行窗口**：`2027-01-01T08:07:52Z` → `08:08:06Z`（总墙钟 `14 s`，退出码 `0`）
- **对账与 RTO 结果**：
  - `batch_platform` 与 `batch_business` 自定义格式 `pg_dump` → 旁路库 `*_dr` `pg_restore -j4` → 重跑 `scripts/db/business/rls-phase-a.sql` → 自动清理旁路库。
  - `batch.job_instance` 行数：`5 == 5`（PASS）
  - `batch.outbox_event` 行数：`3 == 3`（PASS）
  - Flyway 最高版本：`406 == 406`（PASS）
  - `biz.customer_account` 行数：`0 == 0`（PASS）
  - 业务库 RLS Policy 数量：`24 == 24`（PASS）
  - **实测 RTO = `9 s`**（严格低于 `1800 s` 阈值，PASS）

### 3.3 演练 B：隔离库 Expand → Cutover → 幂等复施 → Rollback（停写撤销）→ 复原与逐表对账

在 `batch-postgres-primary`（PG 19.0）克隆独立演练库 `batch_pre20_drill`（演练后自动销毁库与临时角色 `pre20_*`），按以下步骤实测 `scripts/db/platform-control-plane-roles.sql` 与 `scripts/db/test-data-cleanup-role.sql`：

- **执行窗口**：`2027-01-01T08:10:29Z` → `08:10:38Z`（总耗时 `9 s`，退出码 `0`）
- **步骤与实证**：
  1. **Step 1 基线快照（`08:10:29Z`）**：`flyway_latest=406`、`flyway_count=406`；9 张核心表行级摘要 `row_checksum=b6d58a4443e5f77d14253c9363405ee4`（`tenant=7`、`workflow_definition=36`、`workflow_run=3`、`job_instance=5`、`job_partition=0`、`job_task=0`、`trigger_request=0`、`file_record=5`、`outbox_event=3`）。
  2. **Step 2 Expand（`08:10:36Z`）**：新建隔离无特权运行时角色 `pre20_console`/`pre20_trigger`/`pre20_orch`（`NOSUPERUSER NOBYPASSRLS`）与专用清理角色 `pre20_cleanup`（`NOSUPERUSER BYPASSRLS`，无角色继承）。
  3. **Step 3 Cutover（`08:10:36Z`，Pass #1）**：执行 `action=grant`，采集 `information_schema.role_table_grants` 精确指纹：
     - `pre20_cleanup`：`90` 项，MD5 `436cd8cb30ccef50c3806287d9292e09`
     - `pre20_console`：`264` 项，MD5 `dc1e6bb081c6c5129feb662c2c43cd95`
     - `pre20_orch`：`270` 项，MD5 `48d2357776bf8d1aff4de0370cdde1d2`
     - `pre20_trigger`：`93` 项，MD5 `f146f36c39e77eb09699674656f2a5c0`
  4. **Step 4 实时最小权限校验（`08:10:36Z`）**：
     - `has_table_privilege('pre20_orch', 'batch.tenant', 'DELETE') = false`、`batch.file_record DELETE = false`、`batch.console_user_account SELECT = false`、`batch.archive_policy SELECT = false`。
     - 以 `pre20_orch` 真实连接执行 `DELETE FROM batch.tenant WHERE 1=0` → 退出码 `1`（`ERROR: permission denied for table tenant`）；执行 `SELECT count(*) FROM batch.console_user_account` → 退出码 `1`（`ERROR: permission denied for table console_user_account`）。
     - `pre20_cleanup` 仅获得 `batch.job_instance(parent_instance_id)` 列级 `UPDATE`（`true`），非白名单列 `instance_no` 拒绝（`false`）。
  5. **Step 5 幂等复施（`08:10:37Z`，Pass #2）**：重复执行两份 `action=grant` 脚本，4 个角色的授权条目数与 MD5 指纹与 Pass #1 **100% 一致**。
  6. **Step 6 模拟回退 / 停写撤销（`08:10:37Z`）**：执行 `action=revoke`，`batch`/`archive`/`quartz` 三个 schema 下 4 个角色的残留表权限计数为 **`0`**。
  7. **Step 7 回退后复原与逐表对账（`08:10:37Z`–`08:10:38Z`，Pass #3）**：重新执行 `action=grant` 后授权指纹与 Pass #1 **100% 一致**；复采 `flyway_latest=406`、`flyway_count=406` 与 9 表行级摘要 `row_checksum=b6d58a4443e5f77d14253c9363405ee4`，**漂移为 0**。临时库与角色已清理。

---

## 四、已验证本地范围 vs 仍需外部环境验收边界

| 类别 | 项目 | 状态 | 说明 |
|---|---|---|---|
| **本地已验证（PG 19.0 / JDK 25 / OrbStack）** | `ArchiveDiagnosticCadenceProbeIT` 频率对照（3 组配对） | PASS（1 项 JIT 夹具失败另记） | 诊断调用 `3→1`，墙钟降 `10.8%–32.0%`；PG 19.0 默认 `jit=off` 致 `shouldRestoreJitAfterCommitAndRollbackOnSameConnection` 失败 |
| **本地已验证（PG 19.0 / JDK 25 / OrbStack）** | `LaunchInitialDispatchCostIntegrationTest` + `ResourceAdmissionConcurrencyIntegrationTest` | PASS（21/21） | 1/8/32 节点首派发 `150/670/2,838 ms`；真实 PG 配额并发争抢 18/18 通过 |
| **本地已验证（PG 19.0 / JDK 25 / OrbStack）** | §4.1 关键链路回归（3 模块 17 类） | PASS（157/157） | 覆盖 Quartz DST/Misfire、DAG Join/跨日/终止并发、租约围栏/重放/精确一次、受限角色与清理独立数据源 |
| **本地已验证（PG 19.0 / JDK 25 / OrbStack）** | `dr-drill.sh --strict-rto` + 隔离库角色 Expand/Cutover/Idempotency/Revoke/Reconcile 演练 | PASS | 逻辑备份恢复 RTO `9 s`、24 条业务 RLS 重建、4 角色幂等/撤销零残留/9 表逐行 0 漂移 |
| **仍需外部环境（不可由本地替代）** | Staging / 生产目标库真实换权与有效权限审计 | 待验证 | 需在目标 Staging/生产库核查 owner、角色继承、`PUBLIC`、列权限、RLS 与共享 Staging 清理禁用开关 |
| **仍需外部环境（不可由本地替代）** | 同拓扑容量与日切峰值基线（`BF-20261120-01`） | 待验证 | 需在多宿主/目标拓扑固定预热与数据集，测定完成速率、P95/P99、积压排空时间、Kafka 稳定性与恢复预算 |
| **仍需外部环境（不可由本地替代）** | 目标环境应用滚动回滚与真实流量排空演练 | 待验证 | 需在 Staging 演练真实多副本停新写、排空在途、回退旧版本与命名回退负责人签字 |
| **其他前置阻断（本记录范围外）** | 准入条件 #2 / #3（`BE-FILE-0101` 文件到达组确认闭环） | 独立追踪 | 需在 `BE-FILE-0101` 修复并完成前后端回归后另行核对 |
