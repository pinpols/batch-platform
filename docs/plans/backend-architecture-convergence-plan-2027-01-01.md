# 平台架构缺陷整改与持续演进方案

2027-01-01 · BE-ARCH-0101 · **1.0（`#1747`/`#1748`）、1.1（`#1749`/`#1752`）、1.2 热点试点（`#1741`/`#1743`/`#1750`）及本地 2.0 准入前基线与回退演练（`#1751` + `#1754`）均已完成仓内实现；现场目标库换权、同拓扑容量基线与 Staging 端到端验收待补，2.0 维持暂不启动**。原复核基线为后端 `7d7503083`、前端 `c86b8d75`。复核证据见第五节。

**主干进展（2027-01-01）**　主干已陆续合入以下阶段成果（第一节 1.1–1.3 及第五节原始证据按原基线阅读）：
- **1.0 权限与开关收口**：`#1747`（`aa0eb970d`）拆分清理授权、收紧角色脚本并替换调度数量下限；`#1748`（`e100c20ee`）在共享 Staging 默认禁用测试清理并对齐 §4.3 准入条件。仍待目标库实际换权和 Staging 端到端签收。
- **1.1 文件到达纯化与 `BE-FILE-0101` 收口**：`#1749`（`7496ee473`）抽离 `FileArrivalGroupDecisionPolicy` 与 `BundleArrivalIdentityPolicy` 纯决策策略；`#1752`（`b53c9b775`）关闭 §1.4 到达组人工确认契约与幂等启动链路（统一 `ArrivalGroupAction`、业务日及可操作成员范围）。
- **1.2 热点后台扫描优化**：`#1741`（Trigger Outbox 5s 节流）、`#1743`（批量解析传感器 WorkflowRun 租户消除 N+1）、`#1750`（`80d83878f`：按租户批量查询等待分片/任务与实例）均已合入 `main`。
- **2.0 准入前基线与演练**：`#1751`（`88837ec64`）补充本地 PG 19 / JDK 25 基线、157 项关键链路回归及两项回退对账演练（[`be-arch-0101-pre20-readiness-2027-01-01.md`](../verifications/be-arch-0101-pre20-readiness-2027-01-01.md)）；`#1754` 同步修复了该记录捕获的 `ArchiveDiagnosticCadenceProbeIT` PG 19 默认 `jit=off` 会话基线假设。

**先整改已确认的缺陷，再按实际收益推进演进。** 保留 Quartz、五层运行模型和现有事务边界。各项工作独立验收，原阶段编号用于追溯，不代表发版承诺。

- **投产前整改（1.0）**　先隔离测试清理，再收紧常驻角色权限。独立核对授权和后台任务覆盖。
- **持续治理（1.1、1.2）**　先验证文件齐套身份和迁移回退，再按实测成本优化后台扫描。配置包继续支持 XLSX 模板、导入与导出，内部转换逻辑可单独改造。
- **条件立项（2.0）**　暂不启动整体升级。只有在现有机制无法满足明确需求、试点证明有净收益且需要协同迁移时，才评估大版本切换。正式启动前核对[五项准入条件](#43-20-正式启动前的五项准入条件)。

| 决策问题 | 推荐选择 | 停止条件 |
|---|---|---|
| 测试清理放在哪里 | 独立测试库、短期凭据，生产与共享 Staging 无清理入口 | 无法证明目标数据归属，或新角色影响正常运行 |
| 怎么减少后台扫描 | 先按职责测成本，优先优化一个热点 | 只减少类或注解数量，积压、尾延迟或故障恢复变差 |
| Worker 应撤哪些权限 | 按实际操作逐条替换，保留保证正确性所需的访问 | 新协议无法拒绝过期写入、确认外部结果或保持续跑边界 |
| 是否拆日程、合并步骤表 | 先验证独立业务需求与查询收益，默认保留现状 | 需要改变运行身份、补跑范围或历史查询语义而尚无决策 |

关联 [模块通信](../architecture/runtime-module-communication.md)、[数据库模型](../design/database-schema-guide.md)、[控制面授权](../../scripts/db/platform-control-plane-grants.json)、[Worker 授权](../../scripts/db/platform-worker-grants.json)、[发布解耦方案](release-decoupling-remediation-plan-2026-12-31.md)与[统一待办](todo-master.md)。

## 一、源码与授权基线

### 1.1 `AdminTestDataCleanupMapper` 对生产数据库角色的授权影响（静态复算）

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  E(["Playwright 前缀清理 / 本地演示按 ID 清理"]):::entry --> C["Console API 控制器与应用服务<br/>生产类环境拒绝"]:::control
  C -->|"内部 HTTP"| O["Orchestrator 控制器"]:::control
  O --> S["清理服务<br/>生产类环境拒绝"]:::control
  T(["后端 SDK 恢复集成测试"]):::entry --> S
  S --> M["清理 Repository 与 Mapper"]:::control
  M --> DB[("平台 PostgreSQL")]:::store
  M -.->|"扫描 SQL"| G["运行角色授权生成器"]:::control
  G -.->|"执行生成的授权脚本后生效"| DB

  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
```

- **代码防护现状**：[`ConsoleAdminTestDataApplicationService.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/ops/application/ConsoleAdminTestDataApplicationService.java) 与 [`AdminTestDataCleanupService.java`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/AdminTestDataCleanupService.java) 均已在方法入口通过 `BatchProfileSupport.isProductionProfile(environment)` 拦截生产调用（返回 `403 FORBIDDEN`），但 Controller/Service/Mapper Bean 在生产 Profile 下仍被注册且打包在 `src/main` 中。
- **授权清单复算结果**（基于 [`scripts/db/platform-control-plane-grants.json`](../../scripts/db/platform-control-plane-grants.json) 实算）：
  1. `orchestrator` 角色共有 **45 张表** 的授权来源引用了 [`AdminTestDataCleanupMapper.xml`](../../batch-orchestrator/src/main/resources/mapper/AdminTestDataCleanupMapper.xml)；
  2. 其中 **5 张表** 在 `orchestrator` 角色上的**全部权限（`DELETE, SELECT`）** 仅由该清理 Mapper 引入：`batch.alert_routing_config`、`batch.archive_policy`、`batch.console_user_account`、`batch.file_error_record`、`batch.scheduled_occurrence_catch_up_audit`；
  3. 更关键的是：`orchestrator` 角色共有 **27 张表的 `DELETE` 物理删除权限 100% 仅来源于 `AdminTestDataCleanupMapper.xml`**（`batch-orchestrator` 其他生产 Mapper 对这 27 张表均无 `DELETE` 语句），涵盖 `batch.tenant`、`batch.console_user_account`、`batch.api_key`、`batch.job_definition`、`batch.job_dependency`、`batch.workflow_definition`、`batch.workflow_node`、`batch.workflow_edge`、`batch.file_template_config`、`batch.file_channel_config`、`batch.tenant_quota_policy`、`batch.alert_routing_config`、`batch.archive_policy`、`batch.approval_command`、`batch.file_record`、`batch.file_error_record`、`batch.trigger_request`、`batch.trigger_outbox_event`、`batch.trigger_misfire_pending`、`batch.scheduled_occurrence*`、`batch.expected_work_occurrence`、`batch.outbox_event_dedup_key` 及 3 张 `*_waiting_launch` / `*_launch_wait` 表。
- **授权差异**　重建清单并在内存中排除清理 Mapper。45 张来源表中，27 张减少 DELETE，其中 5 张还减少 SELECT，另 18 张仍有其他来源。表和列权限合计减少 32 项，未发现其他控制面角色增权。目标环境是否执行过授权脚本、是否继承额外权限仍需实测。
- **环境与消费者**　生产类 Profile 包括 staging。前端拆卸按前缀调用，失败只告警。后端 SDK 恢复测试直接注入服务。[本地演示清理](../../scripts/local/console-demo.py#L586)还用精确 ID 接口。三条路径分别验证。环境名、前端目标变量和测试通过状态均不能证明清理真正发生。

### 1.2 用任务身份和写权限检查替代数量下限

- 核查 [`OrchestratorSchedulerLockContractTest.java`](../../batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/config/OrchestratorSchedulerLockContractTest.java) 第 72–74 行确认：当前断言 `assertThat(lockedCount).isGreaterThanOrEqualTo(45)` 是**数量下限**——未来合并轮询器后若总数低于 45 会反向阻碍减法重构；同时 `OutboxPollScheduler` 等组件使用独立线程池 + 编程式 `LockingTaskExecutor`，不带 `@Scheduled` 注解。
- 工程棘轮必须从“粗粒度数量限制”升级为**精确身份与成本契约棘轮**：
  - **数据库写权限棘轮**：基于 `platform-control-plane-grants.json` 与 `platform-worker-grants.json`，精确锁定 `(角色, 表, 操作 INSERT/UPDATE/DELETE, 受控列)`，禁止未经审批新增跨领域写操作；
  - **后台循环清单棘轮**：移除 `>= 45` 硬编码下限，改为显式登记所有后台周期任务（含 `@Scheduled` 与编程式调度线程池）的身份、扫描周期、目标表、锁/分片策略与单批处理上限 `batchSize`。

### 1.3 Valkey / Redis 退出正确性路径的准确故障语义

- 目标是在 Redis 不可达时保持幂等、互斥、配额与租约约束。允许受控等待和明确拒绝。以下为设计目标，故障演练尚未执行。
- 按具体组件区分明确的故障处置契约：
  - **分布式定时锁（ShedLock Redis Provider）**：故障时 `fail-safe` 跳过本轮后台触发（见 [`ShedLockProviderFactory.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/ShedLockProviderFactory.java)）；**严禁在运行期无屏障地由单副本自动热切换至 PG 锁域**（防旧锁域尚有持有者时形成 Redis/PG 双锁域脑裂，跨锁域须先停止旧领取并确认在途退出，或让共享写入端强制拒绝旧代际，单等 TTL 不足以隔离暂停后恢复的旧持有者）；
  - **缓存与广播**：退化为直查 PostgreSQL 或版本号轮询对账（性能下降、功能保持）；
  - **高频配额 / 限流 / 协调**：明确按策略执行受控等待、完成整组切换后由 PG 准入或显式拒绝（`429`/`503`），严禁静默放行突破配额或跨租户隔离。

### 1.4 文件到达组人工确认链路（BE-FILE-0101，P1）

2027-01-01 源码复核，基线同上。限定在文件列表的到达组抽屉，与单文件上传完成确认分开。以下为当前契约及实现差异，建议先修现有操作，再按收益决定是否建组表。未在运行环境提交操作。

| 环节 | 当前证据 | 用户影响与验收要求 |
|---|---|---|
| 动作契约 | 前端 ArrivalGroupList.vue:345–358 调用 src/api/file.ts:135–140 发送 CONFIRM。[外部契约](../api/console-api.openapi.yaml#L17581)允许任意字符串，[Console 转发](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/infrastructure/DefaultConsoleFileApplicationService.java#L192)保留原值。[调度服务](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultFileGovernanceService.java#L597)仅支持 CONTINUE_WAITING、SKIP_BATCH、EMPTY_RUN、TRIGGER_NOW。 | 即使单日有可操作记录，进入动作校验也会拒绝 CONFIRM。先明确确认事实和授权启动的区别，再统一枚举、生成类型和可用动作。禁止把确认直接映射成强制启动。 |
| 对象身份 | [Console 列表](../../batch-console-api/src/main/resources/mapper/FileArrivalGroupMapper.xml#L51)按状态和时限等分组，缺业务日。查询和操作 DTO 均缺 bizDate。调度端[选择成员](../../batch-orchestrator/src/main/resources/mapper/FileGovernanceMapper.xml#L452)会过滤扫描未接纳和上传未确认记录，并在[未传日期且跨日](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultFileGovernanceService.java#L616)时拒绝操作。 | 同组不同日可能合并展示，用户无法指定目标日。统一两端成员范围和身份，按租户、组、业务日核对。验证同名两日仅更新所选日，待上传占位记录不计入已到达。 |
| 状态与执行结果 | [自动流程](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/file/FileGovernanceScheduler.java#L352)核对文件束启动结果。[人工流程](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultFileGovernanceService.java#L523)逐文件改元数据并记审计。[普通更新与条件更新](../../batch-orchestrator/src/main/resources/mapper/FileGovernanceMapper.xml#L578)保护不同，自动扫描还排除 TRIGGERED。 | 对绑定工作流的到达组，若人工动作要求启动，仅写 TRIGGERED 不能证明已受理。复用幂等启动与状态校验，验证人工和自动并发、双击、超时及重试后至多一个有效请求，已启动可查运行，等待或拒绝可查原因。未证实现场已漏跑。 |

---

## 二、长期保留的架构边界

1.0–2.0 保留以下运行语义和技术边界。

| 资产维度 | 保留决策与边界 |
|---|---|
| **技术底座** | PostgreSQL 19 + Kafka 4.4 + **Quartz JDBC JobStore（正式生产定时调度引擎长期保留）** + JDK 25 LTS + Spring Boot 4.2 + MyBatis Spring Boot Starter 4.1 与数据库原子 SQL |
| **执行拓扑与多语言生态** | 控制面（`console-api` / `trigger` / `orchestrator` 逻辑边界）+ 五类平台 Worker + 五语言自托管 SDK |
| **五层核心运行模型** | `WorkflowRun` → `WorkflowNodeRun` → `JobInstance` → `JobPartition`（稳定逻辑分片与 `ADR-038` 断点续跑锚点）→ `JobTask`（单次执行尝试与 `invocation_id` 租约围栏），**绝不合并 `Partition` 与 `Task`** |
| **分布式一致性原语** | `invocation_id` / `claim_token` 代际围栏、状态变更与事务 Outbox 原子同提交、多租户强制 RLS、业务日与结果版本（`result_version`）、补偿/重放/断点续跑语义 |
| **控制面事件与 Worker 回报** | 保持两套事件的提交责任、重试、积压监控和恢复流程独立。物理隔离取决于回报开关、存储和卷配置，见阶段 2.0。 |

## 三、整改优先级与实施条件

### 阶段 1.0：测试清理隔离与权限收口

**依赖顺序**　A 先交付可用的隔离清理路径，B 再缩减常驻权限。C 独立推进，不把调度框架重构绑定到安全修复。A/B 属于投产前 P0，C 的权限与任务覆盖检查同属投产前范围。

| 工作项与主责 | 变更范围 | 放行与回退 |
|---|---|---|
| A · 控制面与测试 | 生产、共享 Staging、未知环境、混入生产类 Profile 或未显式开启时禁用。仅隔离的 local/test/e2e 可显式开启，建议默认关闭。独立清理连接、事务管理器与受限短期凭据，禁止常驻服务继承。 | 分别验证两条 HTTP 路径、服务直调与独立清理任务。失败先停清理，保留证据。不得降低全局生产判定。 |
| B · 数据库与发布 | 调整[授权生成器](../../scripts/db/generate-platform-worker-grants.py)的生产输入，重生成清单与角色 SQL。先在隔离库验证全新安装、旧授权升级和重复执行，再随迁移后授权步骤生效。 | 核对实际连接身份、owner、角色继承、PUBLIC、列权限和 RLS。逐表验证 27 项 DELETE、5 项 SELECT 已移除，并跑正常调度、归档、补跑和启动校验。误撤时只补已证明必需的权限，禁止恢复整份旧宽授权。 |
| C · 平台工程 | 分离生成结果同步检查和独立批准的权限上限。新增或扩大的角色、表、操作、列及锁用授权需显式审查。任务清单覆盖集群互斥、分片、逐副本和编程式循环。 | 用未登记循环、缺锁、过期登记和列级扩权验证守卫。先通过新旧检查并行比对，再移除数量下限。守卫失效时保留旧覆盖检查。 |

**A 的验收细节**

- [Orchestrator 启动类](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/BatchOrchestratorApplication.java#L40)扫描 mapper 包，[公共配置](../../batch-common/src/main/resources/batch-defaults.yml#L152)扫描 XML。关闭 Controller 后仍需独立检查两端路由、Bean、Mapper 接口及 mapped statement，避免 SQL 仍由默认数据源装载。生产和共享 Staging 不挂清理凭据。网关返回 403 或 404 均不能替代装配检查。
- 验证前缀与精确 ID 两类目标。隔离库预置本次目标、同前缀其他批次、非目标租户与受保护租户。当前前缀 SQL 按业务编码匹配，不能将前缀当隔离边界。无法限定范围时拒绝清理或使用一次性独占库。记录清理前后数量、目标残留及第二次执行结果。缺凭据、非成功响应、空回执、RLS 导致误报零行时，专门的清理验收必须失败。
- [OpenAPI](../api/console-api.openapi.yaml#L5211)已声明两条外部路径。保留测试接口时明确可用环境，若移除或改变协议，同步更新调用方、生成类型与契约测试。共享 Staging 只验证禁用，联合清理验收在隔离环境完成。

**B 的发布约束**　[角色脚本](../../scripts/db/platform-control-plane-roles.sql#L4)对每个传入角色先撤后授。禁止用同一数据库角色承担多套清单。上线前比较有效授权和附加策略，回滚应用版本时保留收紧后的角色，验证旧版本正常业务能启动。拒绝测试在隔离库使用已知可见的测试行与回滚事务，区分权限拒绝、RLS 无可见行和目标不存在。

### 阶段 1.1：先验证文件齐套，再决定是否迁移

**先确定对象和写入责任。** 若问题只是 JSON 查询成本，先比较现有索引、局部类型列与独立组表。仅当确需持久化跨文件的齐套、超时或恢复状态时引入 `batch.file_group_arrival`。先定义三种身份，沿用 [ADR-048](../architecture/adr/ADR-048-workflow-fresh-database-cutover.md#align-3机会投递与执行身份) 的运行边界。

| 对象 | 写入责任与约束 | 必测反例 |
|---|---|---|
| 单文件与成员事实 | Import 上报来源、文件身份和代次，控制面幂等接收。逐项映射 upload_mode、arrival_confirmed_at、scanner_accepted、reconciled 的来源、空值、类型和覆盖顺序。保留历史原值用于核对。 | 重扫、乱序、同名替换、缺字段与旧格式时间。旧代次不能覆盖新事实。 |
| 到达组 | Orchestrator 独占推进，固定租户、业务日、组身份及适用规则版本。成员变化和超时竞争须由条件更新裁决。Console 只读。 | 迟到与超时并发、跨日同组、重新开批。可变状态和展示分组不得作为唯一键。 |
| 目标投递 | 一个来源可关联多个目标。保留现有 tenant + workflowDefinitionId + fileGroupCode + bizDate 的请求映射、已持久化结果与原等待状态。扫描、通知和 Sensor 复用同一投递。 | 同组两目标各启动一次，同目标重扫不重复。若需同日同组多批独立启动，先裁定批次身份和旧请求迁移，禁止仅加新主键重发。 |

**五步切换与回退**　以租户和完整业务日为灰度单位，处理跨日依赖时须核对关联范围。每一步只有一个有权触发业务效果的写方。

1. **Expand**　扩展热表、归档表、RLS、授权和归档列映射，旧 JSON 继续生效。验证新旧版本均可正常读写。记录所有修改来源，包含原地更新、归档迁移和清理。
2. **Backfill**　先捕获增量，再按批幂等回填。用可重放变更记录或锁定后重读追平并校验旧行更新，避免旧快照覆盖新值。无法解析的历史数据单独登记，不能据此判齐或启动。冷记录只供查证。
3. **Shadow**　新模型仅比较成员、超时顺序、等待原因、目标请求和启动结果，不发消息、不发告警、不启动。至少覆盖完整日切、最晚到达和恢复窗口。未解释差异、缺失关联或漏捕获更新均阻断切换。
4. **Cutover**　停止旧领取、排空在途、追平增量，持久化切换代次并拒绝旧写。兼容期由新权威在同一事务维护旧投影，或用可核对的增量重建。**回退先停新写、追平旧投影、核对切后新增和更新、复用已生效请求，再切回。** 无法重建则暂停放量并前向修复。
5. **Contract**　业务与数据库负责人完成切后新增再回退演练，核实 Console、Sensor、归档和重放都不再读取旧键，结束兼容期后另批删除。删除后禁止直接回拨旧版。

**可独立排期**　配置包先复用一个版本化模型，将 Excel 留在导入导出层。对照预览、修订号、一次性应用、空值与缺省、引用顺序和权限校验做往返测试，YAML 按实际消费需求引入。补偿、批日重放和节点分发仅提取无 I/O 的状态判定，保留事务内重读、CAS、租约和 Outbox 原子提交，先用同输入验证新旧决定相同。

**四项持续治理项的工程取舍与触发门槛（2027-01-02 源码复核裁定）**

| 治理项 | 状态裁定与优先级 | 源码实证依据 | 实施方案 / 重启触发门槛 |
|---|---|---|---|
| 1. 配置维护与 XLSX 转换层解耦（§3 阶段 1.1） | **暂缓**（P3，条件触发，每半年复审） | 配置包核心链路约 4,262 行（[`DefaultTenantConfigPackageExcelService.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/DefaultTenantConfigPackageExcelService.java)、[`TenantConfigPackageExcelApplyService.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantConfigPackageExcelApplyService.java)、[`ConfigPackageExcelValidator.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/excel/ConfigPackageExcelValidator.java)、[`ConfigPackageExcelWorkbookWriter.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/excel/ConfigPackageExcelWorkbookWriter.java)），属管理端低频路径且已有 `fix-fixture-xlsx.py --check`、修订号乐观锁与一次性预览令牌守护；当前无 YAML/GitOps 真实消费需求。 | **触发门槛**：明确排期引入 YAML / CLI / GitOps 第二配置格式，或对配置包开展跨表结构大版本改造。**触发后边界**：抽离格式无关的 `TenantConfigPackageModel`（保留行列定位元数据以维持 OpenAPI 与前端预览报错契约零变更），将 Apache POI 收口至 `XlsxConfigPackageCodec` 并配 ArchUnit 依赖守卫，先行固化 `test-data/tenant-config-packages/*.xlsx` 导出再导入 `0 diff` 黄金往返测试。 |
| 2. 文件齐套迁出 `metadata_json` 建 `batch.file_group_arrival`（§3 阶段 1.1） | **暂缓**（当前明确不建表，保留单一事实源，每半年复审） | `#1749` 与 `#1752` 已闭合到达组纯策略与 `(tenant_id, biz_date, file_group_code)` 确认幂等契约；[`V6__platform_files_and_pipeline.sql`](../../db/migration/V6__platform_files_and_pipeline.sql) 已建有 `idx_file_record_arrival_group_code_expr`、`idx_file_record_arrival_state_expr` 两条部分表达式索引与 `metadata_json` GIN 索引；跨入站扫描、Console、调度、热冷归档与清理的五步双写切换成本高于当前收益。 | **待验证候选索引预案**：[`FileArrivalGroupMapper.xml`](../../batch-console-api/src/main/resources/mapper/FileArrivalGroupMapper.xml) 与 [`FileGovernanceMapper.xml`](../../batch-orchestrator/src/main/resources/mapper/FileGovernanceMapper.xml) 实际使用 `jsonb_exists(metadata_json, 'fileGroupCode')` 而非 `?` 运算符，不得直接假设部分索引谓词自动匹配；若日切聚合出现慢查，须先在真实 PG 19 上用 `EXPLAIN (ANALYZE, BUFFERS)` 验证谓词对齐与计划收益后再决定是否新增复合部分索引。**重启建表双门槛（满足任一才立项）**：① 新增“同租户、同业务日、同一 `file_group_code` 多批次独立开批/重开批”或“0 行 `file_record` 到达前持久化组级审批/延期/恢复状态”的业务需求；② 索引计划核实优化后，目标环境日切峰值到达组扫描 P95 仍超过 `500ms` 或 Console 列表查询 P95 超过 `300ms`（二者为初始建议参考阈值，待 `BF-20261120-01` 同拓扑容量基线校准）。 |
| 3. 补偿 / 批日重放 / 节点分发提取无 I/O 纯状态判定（§3 阶段 1.1） | **当前待做**（P2，择优局部执行；批日重放**不做**） | [`DefaultWorkflowNodeDispatchService.java`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/DefaultWorkflowNodeDispatchService.java)（1,034 行）与 [`DefaultCompensationService.java`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultCompensationService.java)（1,307 行）状态分支密集、单测重度依赖 Mock；而 `application/service/replay/` 已拆分为 `BatchDayReplayCommandValidator`、`WorkflowReplayCapabilityService`、`BatchDayReplayTerminalReconciler` 等 17 个专职类，继续硬拆边际收益极低。 | **实施方案**：仅分独立小 PR 提取节点分发/DAG Join 纯策略（候选 PR `#1764`）与补偿准入纯策略（候选 PR `#1765`）；批日重放维持现有模块化结构。**红线约束**：纯 `Policy` 类零 Spring 注解、零 Mapper/Clock/I/O（时间由参数传入），先补等价性真值表纯单测再替换内部分支；外层事务、实例锁、锁后事务内重读、CAS 行数校验与 `outbox_event` 同事务落库保持 100% 不变。 |
| 4. `ConsolePipelineProgressDirtyPublisher` 脱离 `batch.pipeline_progress` 轮询（Phase 2.3 读侧遗留） | **当前待做**（P1 极简止血；**不做**新建轮询源） | 配对前端 `batch-console` 主页面（`FilePipelineObservability.vue` / `useLivePipelineProgress.ts`）已全面切至按订阅引用计数采样的完整快照流 `/api/console/pipeline-progress/events`（由 [`ConsoleProgressSnapshotPublisher.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/application/realtime/ConsoleProgressSnapshotPublisher.java) 承载，无订阅自动停止）；旧 `/api/console/stream/pipeline-progress/events`（`pipeline-progress-dirty`）前端业务页面已 0 调用，但 [`ConsolePipelineProgressDirtyPublisher.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/realtime/ConsolePipelineProgressDirtyPublisher.java) 仍默认常驻周期查 PG 主库。 | **实施方案与恢复/路由边界**：严禁为旧兼容流另建新轮询源。① **空闲恢复游标规则**：旧 `dirty` 流仅作在线失效提示、**不承诺离线历史事件重放**（连接初态与断线恢复由完整快照端点兜底）；由“零订阅空闲”恢复为“有活跃订阅”时必须将 `lastSeen` 钳位推进至 `max(lastSeen, now - initialLookbackSeconds)` 并重置 `scanCursor = null`，防止长期空闲后首个兼容订阅触发跨全租户数日历史积压补扫（候选 PR `#1763` 合入前须补长时间空闲恢复订阅测试）。② **只读路由分层验收**：`TransactionTemplate.setReadOnly(true)` 仅为路由提示（[`app.external.deploy.yml`](../../deploy/docker/compose/app.external.deploy.yml) 默认 `BATCH_CONSOLE_READ_REPLICA_ENABLED=false`，且从库异常隔离期合法回主库）；验收须分别证明无订阅时 SQL 数为 `0`、启用且健康时真实 `ReadReplicaRoutingDataSource`（非 Mock 事务管理器）落从库、禁用或降级时允许回主库，以及 `lookbackOverlapMillis` 下复制延迟不永久漏掉最新进度。阶段 B 待确认无外部消费者后双仓退役该兼容流。 |

### 阶段 1.2：按实测成本优化后台任务

**四类职责用于盘点，不预建四套引擎。** 先按模块、调度入口、实例范围、锁或分片键、周期、批量上限、访问表、空转成本和最老积压年龄登记。选一个已证实的热点，优先比较索引、批量查询、降频和有界退避。相同语义经验证后再复用代码，不跨模块共享事务、线程池或故障恢复队列。

| 职责 | 允许复用 | 不能合并的语义与反例 |
|---|---|---|
| Timer 到期推进 | 批量扫描、延迟指标 | 原计划时刻、超时与重试期限独立。验证暂停恢复、错过触发、日切和夏令时。 |
| Outbox 投递 | 退避、观测、批量上限 | 控制面事务事件、Trigger 投递和 Worker 回报分别保留领取与确认规则。旧领取者晚回报不得删除新领取结果。 |
| LaunchGate 准入 | 等待原因展示、唤醒调度 | 文件齐套、跨日依赖、资源窗口、租户配额与开日分别裁决。唤醒后重验条件，保留等待记录和冻结日期。 |
| Reconciliation 对账 | 分页、限速、恢复指标 | 租约回收、孤儿修复和外部结果核实各自保留证据。不得通过重试复活终态或重放未知副作用。 |

**Redis 故障与切换**　沿用 QuotaRuntimeBackendGuard 的存储身份与切换标识。快照可能滞后，不能在失联时让某一副本用旧快照独立放行。停止旧准入、核实占用、统一切换并校验新旧代次后恢复。ShedLock 失联跳过本轮时还要验证恢复后补扫和积压告警。缓存回源需有限流与并发上限。验证断联、重启丢锁、旧持有者恢复、重连风暴及跨租户公平性。异常时停试点并排空领取，再恢复原扫描器。

### 候选方向（2.0）按操作拆分 Worker 访问，保留必要的同步保证

**立项判断（2027-01-01）**　目前建议保留 2.0 作为候选方向，暂不整体立项。权限收缩、分区裁剪、查询降频、可重建的读模型和保留兼容契约的渐进改造均可在 1.x 交付。单项问题先独立处理，只有多项改动需要共同调整执行协议、数据所有权或兼容边界时，才值得组织一次大版本迁移。

- [10 万请求测试](../verifications/load-test-10w-benchmark-2026-12-04.md)中 25 rps 轮次全部受理，测量窗口结束时仅 22,876 个根运行完成。Kafka 稳定性未通过，说明需要验证积压风险，无法据此确定生产上限或认定 Worker 直连是主因。
- [1,500 请求局部优化对照](../verifications/launch-capacity-p0-p1-p2-2026-12-18.md)中，分区裁剪和扫描降频后完成速率由 12.66/s 提至 17.21/s。预热有差异，宿主 JAR 样本不能和上述容器长压直接比较。先按统一待办 BF-20261120-01 在同拓扑、同预热条件下复测，再验证目标环境日切能否按期排空。
- **重新评估时机**　目标峰值持续错过批次截止时间且定位到当前架构边界，或明确要求 Worker 无平台库凭据、独立部署升级且现有隔离方式无法满足。先选一个真实场景验证小范围替代方案，比较收益、双版本运维成本、失败恢复与回迁代价。达到目标且能兼容发布就继续 1.x，只有必须协同切换时再决定 2.0 范围。

**访问基线**　按最新 [Worker 清单](../../scripts/db/platform-worker-grants.json)逐角色去重（`#1760` 合入后仓内生成结果；目标环境数据库实际有效权限仍待现场执行角色脚本后签收），包含 INSERT、UPDATE、DELETE、受控更新列与锁用列授权。静态可访问范围不代表真实调用次数，先用实际运行验证热点与连接占用。

| 角色 | 涉及表 | 含一般写或受控更新的表 | 再计入锁用授权 |
|---|---:|---:|---:|
| Import | 19 | 14 | 15 |
| Export | 14 | 11 | 12 |
| Process | 19 | 13 | 14 |
| Dispatch | 22 | 15 | 16 |
| Atomic（`#1760` 收缩后；原基线 14 / 11 / 12） | 4 | 3 | 3 |

五类合并去重后共 18 张含一般写或受控更新，再计入 `job_instance` 锁用列共 19 张。[授权 SQL](../../scripts/db/platform-worker-roles.sql#L92)对 `lock_only` 也授予列级 UPDATE。不可仅凭 SELECT 标签判为纯只读，也不能将共同 Mapper 授权等同于每类 Worker 均需写入。

**替换顺序与停止条件**

1. 先拆可重建的查询和可丢弃的进度展示。对确需迁移的文件登记、阶段终态和扫描协调，逐项明确幂等身份、提交回执、查询与重试边界。未确认结果先对账，禁止直接重发。每次只迁一类操作，核对冷启动、领取前准入、续租、取消、终态上报、重启与归档后再撤对应权限。保留当前实现作为回退路径，切换时禁止两个提交者并行生效。
2. 坏行先复用现有可选错误文件输出，评估仅迁出大字段。ImportRecordGovernanceService.java:179–208、353–391 同时涉及明细持久化、文件输出和脱敏。[控制台查询](../../batch-console-api/src/main/resources/mapper/FileErrorRecordMapper.xml#L23)仍按租户、关键词、文件、阶段、错误码和跳过状态筛选、计数及倒序分页。保留可查询索引，核对脱敏、校验摘要、持久化回执和租户授权。模拟对象已写但索引未提交、索引存在但对象不可读、重试及孤儿清理。不得返回假空结果，未验收前保留原明细。
3. **位点与进度分开。** [ADR-038](../architecture/adr/ADR-038-platform-worker-checkpoint-resume.md#决策二chunk-写与位点提交顺序实施修正) 规定 Import 跨库先提交业务，位点最多落后一个 chunk，依赖插件幂等能力。同库可同事务时保持原子提交。不得跨多个已提交 chunk 合并恢复位点。Export 保留临时文件落盘、字节位点、cursor 与截断恢复。验证业务提交前后崩溃、重复上报、补偿删除后重派均不漏数。
4. **提交围栏与外部结果核实最后处理。** Process 的旧代际写入必须被目标存储拒绝或由独占发布方控制。Dispatch 的[授权消费与投递启动](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml#L165)在同一 SQL 中关联。拆成先查授权再发送会引入重复消费窗口。验证并发领取、远端已接收但回执丢失、旧执行者恢复和人工核实重放，遵循 [ADR-049](../architecture/adr/ADR-049-replay-operation-scopes.md)。缺少等价保证时保留必要 JDBC。

**回报存储单独决策**　[应用默认值](../../batch-common/src/main/resources/batch-defaults.yml#L479)和 [Helm 默认值](../../helm/batch-platform/values.yaml#L555)均为关闭，默认存储 PLATFORM_PG。启用 PG 仍共享平台库故障，使用 SQLite 也要证明卷持久性、单写归属和换机恢复。WorkerReportOutboxBackendGuard.java:25–49 在存在平台数据源时通过该数据源验证绑定，移除数据源前需承接这一校验。按禁用、PG、SQLite 分别验证回报失败、积压恢复、切换与回退。切换标识不能证明旧积压已排空。**2027-01-01 独立决策评估结论已落盘至 [ADR-015](../architecture/adr/ADR-015-worker-side-outbox.md)**：维持生产默认关闭（`enabled=false`）；确需试点优先 `PLATFORM_PG`；`SQLITE` 标记为非生产 K8s 受限模式 / 逐步废弃候选。

**Phase 2.4 等价性评估结论（2027-01-01）**　① **Process 提交围栏（`PlatformProcessInvocationFence.java` / `ProcessInvocationFenceMapper.xml`）**：当前多租户业务插件目标表不具备统一原子 `fencing_token` 拒旧能力，亦无独占发布方通道；若改为执行前远程 RPC 校验，旧执行者可在校验后停顿并晚于新执行者覆写结果。**缺少等价保证，严禁拆散事务，继续保留 JDBC 围栏**。② **Dispatch 授权消费与投递启动（`FileDispatchMapper.xml:157–243`）**：`beginVerifiedExternalOutcomeAttempt` 通过单条 CTE 原子锁定 `job_task` 与 `file_dispatch_record`、登记 `CREATED` 意图并一次性消费 `external_outcome_resolution_consumed_at`；拆分为“先查后发再消费”必引入 TOCTOU 重复消费窗口（违反 [ADR-049](../architecture/adr/ADR-049-replay-operation-scopes.md)）。**严禁拆散为多步调用，继续保留单 SQL 原子实现**；未来若需去直连，仅允许整体迁至控制面单事务原子接口。

**Phase 2.1–2.3 架构裁定与收口状态（2027-01-01 复核修订）**

- **Phase 2.1（Export `step_registry` 控制面试点 — 已终止，关闭 PR `#1758`）**：经原型实现（约 +1,336 行）与授权盘点复核，仅减少 `export` 角色 1 张启动期低频字典表（14 → 13），无法移除平台库凭据，尚无同拓扑性能对照证明吞吐提升。**现有证据不足以证明迁移净收益，维护成本与新增故障面明确，决定终止试点并维持 JDBC 实现**（避免在主干长期遗留无终点的“Export HTTP + 其余 Worker JDBC”双轨制）。多副本并发注册保护已随 PR `#1761` 补齐事务级 `pg_advisory_xact_lock` 并通过真实 PG 19 6 副本并发启动回归测试。
- **Phase 2.2（坏行大字段外移 — 暂缓实施，条件触发）**：本地原型未合入主干，暂不引入 `V13` Schema 变更与逐条小对象外移复杂度。仅当生产实测证实 PG `file_error_record` TOAST 容量成为真实瓶颈时再重新立项，且优先评估复用现有错误输出 `<fileId>.error.jsonl`（实际对象前缀常量 `BatchFileConstants.ERROR_OUTPUT_PREFIX = "errors/"`，非 `error-output/`），并提前对齐 `scripts/oss/lifecycle-batch-*.json` 保留期、读侧读写分离与下载审批门控。
- **Phase 2.3（位点与进度解耦 — 已合入主干，PR `#1757`）**：零新增 RPC、零 Schema 变更，通过 `StageProgressObserver` 隔离易失进度展示异常与 ADR-038 恢复位点，已合入 `main`。平台默认隔离 `importBusinessDataSource` 与 `importPlatformDataSource`，统一采用 ADR-038 跨库「先业务提交、后推进位点、依赖插件幂等与 `PipelineCompensationHook` 补偿」模型；Console 读侧 `ConsolePipelineProgressDirtyPublisher` 仍轮询 `batch.pipeline_progress`，留待后续独立解耦。
- **优先替代高收益项（`batch-worker-atomic` 最小权限收缩专项 — 仓内已合入，PR `#1760`）**：已将 `WorkerReportOutboxPgMapper` 迁入 `worker.core.mapper.runtime`，收窄 `BatchWorkerAtomicApplication` `@MapperScan` 并排除 7 个文件流水线仓储/钩子，`atomic_role` 平台库授权由 **14 张表压降至 4 张表**（`business_tenant_placement`、`stateful_backend_binding`、`stateful_backend_cutover_history`、`worker_report_outbox`），已通过真 PG 19 10 表拒绝/4 表放行与端到端测试；Staging 换权签收纳入 §4.3 目标环境清单。
- **Phase 2.4 残余并发围栏加固（Dispatch 旧执行者迟到回写防护，PR `#1762` 已合入状态回写围栏，重试接管反例待补验）**：[`FileDispatchMapper.xml`](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml) 已为 `markSent`、`markAttemptFailed`、`markAcked`、`markFailed` 四条状态回写 SQL 在 `pipelineInstanceId` 非空时补齐 `WHERE pipeline_instance_id = #{pipelineInstanceId}` 归属围栏并经真实 PG 19 验证旧执行者迟到回写返回 0 行；但 `beginAttempt`（第 135–159 行）属于从可重试 `FAILED`/`COMPENSATED` 重新发起尝试时在 `SET` 中重绑 `pipeline_instance_id`，`WHERE` 未校验原 `pipeline_instance_id` 单调/归属条件。**收窄结论**：状态回写覆盖已闭环，仍须补齐「旧执行者 A 失联 → 新执行者 B 接管并投递失败落 `FAILED` → A 迟到执行 retry `beginAttempt` 无法逆向夺回归属或造成重复外部投递」的反例核查与测试后，方可将该竞争场景整体关闭。

**独立评估项**

- **Quartz 长期保留。** [ADR-033](../architecture/adr/ADR-033-quartz-to-wheel-scheduler.md) 已撤销，旧阈值失效。只有日切或月末等持续峰值在配置、数据库和批量调优后仍不能达标，才另立 ADR 评估成熟持久化组件。1.0–2.0 不替换引擎、不自研时间轮。
- **日程继续归 Workflow。** 先证明多日程或独立生命周期的业务需求。评估独立 Schedule 时逐项承接 TriggerRequest、scheduled_occurrence、expected_work_occurrence、补跑、重放和归档。不得新增第二个运行根。
- **步骤表优先统一查询。** [归档映射](../../batch-orchestrator/src/main/resources/mapper/SuccessInstanceArchiveMapper.xml#L437)分别保留作业实例、分片和尝试，以及 Pipeline 实例、阶段和 run_seq。先证明重试、并行、跳过和归档后能双向还原，再谈物理合表。

## 四、放行标准与停止条件

### 4.1 业务语义验收

下表均为**要求保留，未做新方案运行验收**。由各阶段主责提供原始输入、源记录和结果关联。任何错租户、漏数、重复效果、错误放行、无法解释的差异都停止扩大范围。只有汇总行数或最终成功状态不足以放行。

| 范围 | 对照场景 | 核对结果 |
|---|---|---|
| 计划、日期与版本 | 同日两次计划、DST、跨日延期、编辑后恢复、暂停期间错过触发 | 不同计划保持独立，同一投递只接纳一次。保留原时间、业务日、区间、日历、图和执行版本，运行时停机策略仍有效。 |
| 依赖与 DAG | 同一作业在并行分支被引用两次、跨日依赖、Join、跳过和等待恢复 | 节点独立，控制节点不误建 JobInstance。依赖消费原结果版本，等待解除后重验，冻结执行参数不漂移。 |
| 分片与恢复 | 动态 fan-out、重派、过期租约、取消、补偿后续跑 | 分片身份稳定，尝试独立，重试预算不重置。恢复点与业务提交一致，终态不复活。 |
| 人工处置与可追溯性 | 已结算日迟到、补跑、失败节点重放、告警恢复和通知重投 | 关联原请求、运行、操作人、授权和新尝试。拒绝无授权的迟到启动，告警去重且可追溯，重投不重做业务。 |
| 契约与运维 | 滚动混跑、控制面失联、权限收缩、五类平台 Worker 和五语言 SDK | 对照原 API 和 SDK，覆盖领取、续租、上报、取消和失败定位。分别记录静态、数据库集成、真实传输和目标环境证据。 |

### 4.2 性能与收益

沿用 [SLO / SLI 目录](../runbook/slo-sli-catalog.md) 的指标定义。平台与值班负责人在试点前登记目标环境阈值、最大允许退化、采样窗口、停止操作和回退人。未定阈值只允许采基线。安全修复按授权与正常业务回归放行，无需证明吞吐提升。

| 场景 | 同条件比较 | 判定 |
|---|---|---|
| 空载与定时扫描 | PG / Redis 每秒操作数、扫描空转比例、CPU、RSS、连接占用 | 目标成本的降幅超过基线波动，并检查有工作时的唤醒延迟 |
| 日切、文件集中到达与多租户峰值 | 准点率、P95/P99、最老等待年龄、每次完成运行的 SQL 数及 WAL、锁等待 | 满足环境目标，完成量和异常率同时核对，不能靠少处理业务降低成本 |
| 故障恢复和扩容 | 恢复至稳态耗时、重复投递、最老积压、PG 连接增量 / Worker 副本增量、RPC 与存储成本 | 不突破恢复预算，核对转移到控制面的连接和压力，端到端成本有净收益 |

记录两个 revision、拓扑、数据集、租户分布、注入速率、热身和重复窗口。先测同版本重复波动，再用相同负载交替运行基线与候选。触发正确性红线立即停止新领取、保留现场并按第三节对应步骤恢复。仅性能未达标时不扩大试点，复核瓶颈后决定保留或撤回。

### 4.3 2.0 正式启动前的五项准入条件

**当前结论（2027-01-01）为暂不启动。** 1.0 / 1.1 / 1.2 及 `BE-FILE-0101` 仓内代码改造均已合入主干并补齐本地基线/回退演练，但目标环境授权签收、同拓扑容量基线与 Staging 端到端联验仍待补齐。可以继续开展 1.x 测量与目标环境验收。

先按第三节判断是否确实需要大版本迁移。若 1.x 能兼容交付，继续在 1.x 推进。确需协同迁移时，按同一候选版本和目标环境逐项核对下表。五项均通过才具备正式启动条件，缺少证据的项目记为待验证。

| 准入条件 | 通过标准及证据 | 当前判断 |
|---|---|---|
| 1. P0 缺陷清零 | 核对统一待办和缺陷记录，未关闭的 P0 缺陷为 0。涉及部署、授权或数据恢复的修复须有目标环境验收记录。 | 待验证。`#1747`/`#1748` 已合入，仍需核对目标库有效权限、共享 Staging 开关及隔离清理结果。 |
| 2. 影响业务正确性的 P1 缺陷清零 | 逐项核对错租户、错误业务日、漏跑、重复执行、状态与实际结果不符等问题。未关闭数为 0，每项有原失败场景的回归证据。 | 仓内已修 / 待联验。`BE-FILE-0101` 已随 `#1752` 合入主干，待配对前端与目标环境端到端复核。 |
| 3. 核心业务操作闭环完整 | 按 §4.1 验证触发、文件到达、调度执行、失败处置、补跑和重放。每次操作可查目标、受理结果、运行或等待原因，失败后可定位并安全恢复。 | 仓内已修 / 待联验。`#1749`/`#1752` 已补齐到达组纯策略与确认幂等链路，待目标环境联验签收。 |
| 4. 性能与容量基线明确 | 按 §4.2 固定版本、拓扑、负载和采样窗口，记录完成速率、尾延迟、积压排空时间与恢复预算，给出日切能否按期完成的结论。 | 待验证。`#1751` + `#1754` 已建立本地 PG 19 / JDK 25 基线，仍需 Staging/生产同拓扑复测 `BF-20261120-01`。 |
| 5. 回归测试与回退机制可用 | 关键链路回归通过。以代表性变更演练停止新写、排空在途、恢复旧路径和结果对账，记录负责人、耗时及恢复后校验结果。 | 本地已验 / 待目标环境复演。`#1751` 已完成 157 项关键链路回归与两项本地回退对账演练，待目标环境复演签收。 |

**技术债无需全部清零。** 服务拆分、Excel 转换层整理、非关键扫描降频等可在 1.x 持续治理。为延后项保留负责人、影响范围、复评时机和验收依据。若其中某项影响业务正确性、阻断回退或导致容量不达标，按相应条件重新评估，不能仅凭“技术债”分类放行。

复核时在统一待办 BE-ARCH-0101 下关联候选版本、环境、核查日期、逐项结果和证据。准入通过后仍须对具体迁移执行第三节的切换和回退验证。

## 五、独立复核附录（2027-01-01）

下列为首轮意见与当时证据。二次复核已将处理建议写入前四节，执行时以修订正文为准。设计缺口已在方案中回应，实际实施与验收仍待完成。

### 5.1 实施前必须解决的设计缺口

**P1 · 1.0 清理角色与 Staging 验收矛盾。** 原稿第 1.1 节的 Staging 成功调用假设没有成立。BatchProfileSupport.java:22,49 将 staging 归入生产类环境，ConsoleAdminTestDataApplicationService.java:41 和 AdminTestDataCleanupService.java:49 都会拒绝请求。前端 E2E_TARGET_ENV 控制测试目标，不决定后端 Spring Profile。batch-console/e2e/global-teardown.cjs:30–78 在缺凭据、HTTP 失败或响应缺数据时仅告警，后端 SdkOrdinaryLeaseRecoveryE2eIT.java:129,146 直接注入清理服务。两者都不能单独证明受限角色 HTTP 清理成功。

- 建议生产和共享 Staging 继续禁用清理路由，联合验收使用独立测试库和短生命周期清理任务。若必须在专用 Staging 通过 HTTP 清理，先单独裁定隔离边界。生产与测试混合 Profile、未知环境、开关缺失一律拒绝，不放宽全局生产判定。
- 先为清理任务绑定独立连接、事务管理器与受限角色，再撤销常驻角色权限。按升级前已有授权和全新安装分别验证。检查实际连接角色、继承和 RLS，验证目标数据删除、重试零残留、其他租户与非测试数据不变。独立断言路由是否注册，避免网关状态码掩盖实际装配。失败时暂停清理，禁止把宽权限补回生产角色。

**P1 · 1.1 切换后未定义如何安全回退。** ImportIngressScanner.java:1027,1274 写入元数据，FileGovernanceMapper.xml:570–600 还会原地更新旧记录，单按新增 ID 回填会漏更新。FileArrivalGroupMapper.xml:51–56 的展示分组包含状态，BundleArrivalLauncher.java:451–462 的启动身份包含租户、工作流定义、文件组和业务日。应分别设计组状态、成员事实和启动去重键，沿用原 requestId 与持久化结果，禁止影子计算发起第二次启动。

- 切换前盘点所有写方及旧版本读方，增量覆盖存量行更新、迟到、重放和归档。切换后由唯一写方在同一事务维护旧格式兼容投影，或暂停写入、反向追平并核对后再切回。旧投影不可用时禁止直接翻转开关。删除旧键后只能前向修复或经过恢复演练再回迁。
- 验收至少覆盖跨业务日同组、超时后晚到、切换后首次新到达再回退、重复上报、冷记录查询。按请求、运行和事件逐笔核对，不以总行数相等代替。

**P1 · 2.0 迁移前要证明失效执行者不能提交。** PlatformProcessInvocationFence.java:34–78 在事务中取得实例锁、校验 invocation 并执行阶段。ProcessInvocationFenceMapper.xml:35–89 读分片当前代际并条件更新任务暂存代际。若改为执行前远程校验一次，旧执行者可能在校验后丢失租约，晚于新执行者发布。ADR-038 的检查点不能替代 ADR-049 的外部效果确认。

- 先区分需要提交时校验的权威写入、可异步传递的事实与可丢弃的观测数据。保留当前围栏，直至目标存储能原子拒绝过期代际，或由受控发布方独占提交。跨库效果未知时先核实，不能用一次 RPC 成功推定后续提交有效。
- 在旧执行者通过校验后挂起，换代并由新执行者提交，再恢复旧执行者。验证旧写入被拒、正式结果仅一份、检查点不前移、重放不重复发布。回退前停止新领取并排空旧代际，禁止两个提交方同时生效。

### 5.2 分期取舍与验收

| 阶段 | 主责与建议 | 放行证据 |
|---|---|---|
| 1.0 | 平台权限与测试团队先做清理隔离。调度团队先列任务身份清单，再替换数量断言 | 生成授权差异与真实角色拒绝测试相符。保留锁覆盖检查，编程式调度独立登记 |
| 1.1 | 文件领域按业务日灰度。配置包与事务函数提取单独排期 | 兼容期回退演练通过。配置包沿用一个版本化模型，Excel 往返不改语义，YAML 按需求引入 |
| 1.2 | 四类任务先作为分类，按热点试点一个。Trigger、Orchestrator、Worker 各自保留事务和故障边界 | 同负载比较空载查询、队列年龄、恢复时间与吞吐。Redis 丢锁后旧持有者仍可能执行，跨锁域先停止旧领取并确认在途退出，不能仅等待 TTL |
| 2.0 | 优先评估只读依赖和坏行明细。保留 Quartz 和五层运行模型。Schedule 与步骤表分别立项 | 权限清单覆盖五类 Worker 的读写、启动校验、清理和恢复。坏行对象验证持久化回执、租户隔离、查询与清理。围栏未通过前保留必要 JDBC |

第 4 节的方向需在试点前补齐负载、样本窗口、波动范围、允许退化上限、停止条件与回退负责人。分别测空载、日切峰值和积压恢复。仅在瓶颈得到证实且试点有净收益时扩大范围。

**证据范围**　后端 7d7503083、前端 c86b8d75。对比本地 origin/main 8af5f750b 的八个提交，#1741 已调整 Trigger 维护扫描频率，#1743 已批量查询 Sensor 租户，性能试点需重新取基线。内存调用 generate-platform-worker-grants.py 的 build_control_plane_manifest，原结果与清单一致，排除清理 Mapper 后复算涉及 45 张、失去全部授权 5 张、失去 DELETE 27 张。此为静态授权差异。原索引所述 94 个循环尚无逐项清单支撑，已撤下该数字。未执行实际授权变更、Staging 清理、切换演练、故障注入或生产压测。

### 5.3 二次复核记录（2027-01-01）

- 在相同源码基线上复核。通过 Python 在内存中调用 `build_control_plane_manifest()`，与仓内 JSON 比对后仅过滤清理 XML 的 SQL 片段，按模块、表、操作与更新列取差集。结果仅 Orchestrator 少 27 项 DELETE、5 项 SELECT。Worker 表格按五类清单的 `privileges`、`update_columns` 和 `lock_only` 分别计数。
- 新增查证范围包括精确 ID 演示清理、Mapper 装配、Dispatch 授权消费、回报存储默认值、坏行查询和位点落后上限。本地 origin/main 另含 #1742 配置导入与重放校验修订，实施前须在选定基线上重新核对。
- 当前只修订方案与索引，未切换运行角色、执行数据库迁移或进行环境演练。下一步先验收 1.0 A 的禁用矩阵与隔离清理结果，再决定 B 的授权变更上线时间。
