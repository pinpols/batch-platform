# 前后端当前待办唯一总表

> **唯一入口口径（2026-12-19 收口）**：`batch-platform`（后端）与 `batch-console`（前端）**全部仍未闭环的事项统一集中在本页**，不再散落在前端 `docs/backlog/`、各期审计报告或旧台账中。
> - **2026-12-23 复核**　前端 `#535`–`#549`（1–10 治理、42 项补验、FE-UX09）与后端主链均已合入 `main` 并完成本机真实后端复核；早期 `2026-12-21` 基线（前端 `c7719fb2d` / 后端 `f6795bb1e`）及双仓 PR 复现见[隐蔽缺陷复核报告](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-20-hidden-bug-review.md)。历史分支验证与合入后验收分开。
> - **此前已合入**　近期 40-PR 独立复核（#1625）、发布治理 P1（#1626）、大文件分片上传（#1627 / #514）、业务可运营性 O1–O6（#1628 / #1629 / #515 / #516 / #517）、最近 15 次 PR 复核及 AI 诊断 H01–H11 仓内代码与自动化验证均已合入 `main`。
> - **历史归档**：2026-10 至 2026-12-17 已关闭批次见 [`todo-master-history-2026-12-19.md`](../archive/plans/todo-master-history-2026-12-19.md)；前端 42 项本机清账明细见 [`todo-master-fe-42-closure-2026-12-23.md`](../archive/plans/todo-master-fe-42-closure-2026-12-23.md)。
> - **状态口径**：`⏳ 待联验/演练`（代码已合入，缺目标环境或真机/人工验收） · `🔒 外部阻塞`（需 Staging / Ops / DBA / 业务方 / 外部凭据） · `🔧 P3 微调`（低优顺手收口） · `🟡 暂缓` / `❌ 不做`（留档防重复立项）。

---

<a id="后端执行顺序"></a>
<a id="2026-11-03全部开放事项统一索引"></a>

## 一、近期专项（待修复、联合验收、校准与演练）

- [ ] P1/P2 · MAP-0102 · [MyBatis 集合参数与动态 SQL 边界整改方案](mapper-parameter-boundaries-2027-01-02.md)（`batch-common` / `batch-console-api` / `batch-orchestrator` / `batch-trigger` / `batch-worker`，最后核查：2027-01-02）· **仓内 40/40 Mapper（`K01–K40`，125 条集合语句 / 127 处 `MapperCollectionGuard` 守卫）、M01–M05 与 MAP-03/06 实现及本机快速验证已全部通过**：新增 `MapperCollectionGuard` 统一拒绝/零命中底座，修复 M01 批量实例状态查询 400 契约与 OpenAPI、M02 三处后台扫描 `@Min(1)` 与有界 `LIMIT`、M03 `BizTableSchemaRegistrar` 零表防误清及配置治理登记、M04 `JobMonitoringMapper` 非法分支兜底、MAP-03 五处实证缺口（D0326–327/F020/F044/F084–085/F148）；全受影响模块 `test-compile` + `spotless:check` + 快速单测/全量 `*MapperXmlTest`/全部 ArchTest 497/497 通过、14/14 静态治理脚本全绿。⏳ 待远端 CI 实跑 PG 19 `*IntegrationTest` 套件（`OrchestratorScanLimitIntegrationTest` 等，本地已编译过审）及配对前端 `batch-console` 同步 `npm run gen:api` 与 `instanceApi.batchStatus` 空数组短路。
- [ ] P1 · BE-FILE-0101 · [文件到达组人工确认链路](backend-architecture-convergence-plan-2027-01-01.md) §1.4（Console API / Orchestrator / 配对前端，最后核查：2027-01-01） · **仓内后端契约与幂等启动已随 `#1752`（`b53c9b775`）合入 `main`**（统一 `ArrivalGroupAction` 枚举、业务日/可操作成员范围与到达组确认/启动幂等契约及回执）；⏳ 仅余配对前端联动与目标/Staging 环境端到端复核。
- [ ] P2 · DESIGN-0102 · [工程设计边界抽查与分工](../review/design-boundaries-2027-01-02.md)（最后核查：2027-01-02）· **三项清理均已合入 `main`**，不扩大 2.0 范围。
  - [x] **A · P2 · batch-console**（前端 PR `#629` 已合入 `3772a770`）：精简桌面审批与移动补跑审批请求，保留认证、租户与账号切换保护；Vitest 4 文件 58/58 与 `preflight:changed:all` 16/16 通过（⏳ 余配对环境回读验收）。
  - [x] **B · P2 · batch-worker-import**（后端 PR `#1769` 已合入 `2e1f7615b`）：登记与等待统计复用统一 `evaluateReadiness`，覆盖协议文件、未稳定、消失、换版、缺标记、缺清单、就绪与租约失效（35/35 全绿）。
  - [x] **C · P3 · batch-orchestrator**（后端 PR `#1768` 已合入）：删除未引用的 `NullableLongResolver`，修正补偿分派 7 操作注释，回归服务与策略测试（40/40 全绿）。纯策略已随 `#1765` 合入，不再拆分。
- [ ] P0/P2 · BE-ARCH-0101 · [平台架构缺陷整改与持续演进方案](backend-architecture-convergence-plan-2027-01-01.md)（后端架构 / 数据库 / 测试与发布，最后核查：2027-01-02） · **1.0 / 1.1 / 1.2 仓内核心改造均已合入 `main`**：① **1.0（✅ 仓内已合入）**：`#1747`（测试清理角色隔离与架构棘轮）与 `#1748`（共享 Staging 禁用测试清理）已合入，⏳ 待核目标库实际换权、共享 Staging 清理开关与隔离环境端到端结果；② **1.1（✅ 仓内已合入）**：`#1749`（`7496ee473`：抽离 `FileArrivalGroupDecisionPolicy` / `BundleArrivalIdentityPolicy` 纯决策策略）与 `#1752`（关闭 `BE-FILE-0101` 确认契约与幂等启动）已合入，⏳ 待目标环境文件到达切换与回退演练；③ **1.2（✅ 热点试点已合入）**：`#1741`（Trigger Outbox 5s 节流）、`#1743`（批量解析传感器 WorkflowRun 租户消除 N+1）与 `#1750`（`80d83878f`：按租户批量查询等待分片/任务与实例）已合入；④ **2.0 候选方向收口（🟡 暂不整体立项，高收益项已以 1.x 兼容合入）**：`#1751` + `#1754` 建立本地 PG 19 / JDK 25 基线；`#1756` + `#1759` 落盘 Phase 2.4 保留 JDBC 围栏与 `ADR-015` 决策；`#1757` 合入 Phase 2.3 位点与进度解耦；`#1760` 合入 `batch-worker-atomic` 最小权限收缩（仓内清单 `14 → 4` 张表，含锁用写表 `12 → 3` 张，⏳ 目标环境有效权限待签收）；`#1761` 合入 `StepRegistry` 并发启动 advisory lock 与 Dashboard SLA 午夜修复；`#1762` 合入 Dispatch `markSent`/`markAttemptFailed`/`markAcked`/`markFailed` 的 `pipeline_instance_id` 状态回写围栏，`#1767` 已补齐 `beginAttempt` 单调归属校验和 B 接管失败后 A 迟到重试的反例测试；Phase 2.1（`#1758` 关闭）终止试点，Phase 2.2 转为容量瓶颈条件触发；仍按[五项准入条件](backend-architecture-convergence-plan-2027-01-01.md#43-20-正式启动前的五项准入条件)待外部/Staging 环境补验后再复核。
  - **2027-01-02 四项持续治理项裁定（负责人边界：Console API / Orchestrator / 数据库治理，详见方案 §3 阶段 1.1 取舍表）**：① **P1 外部阻塞** — `#1763` 已合入零订阅停查、恢复游标钳位及只读路由。待 Staging / DBA 提供真实主从与降级环境，核对空闲 SQL、恢复扫描范围、读库选择和复制延迟下的进度可见性。旧流退役暂缓，每半年复审，确认无外部消费者后再启动。② **P2 已完成** — 节点汇合与分发策略（`#1764`）、补偿准入策略（`#1765`）已合入。批日重放已按职责拆分，不再硬拆。③ **🟡 暂缓（不立项建表，每半年复审）** — 文件齐套维持 `file_record.metadata_json` 单一事实源，候选复合部分索引须先在真实 PG 19 以 `EXPLAIN (ANALYZE, BUFFERS)` 验证 `jsonb_exists(...)` 谓词匹配，仅在新增“同日同组多批开批 / 0 文件持久化组态”需求或索引核实后日切扫描 P95 `> 500ms` / Console 查询 P95 `> 300ms`（初始建议参考阈值，待 `BF-20261120-01` 校准）时才重启 `batch.file_group_arrival` 评估；④ **🟡 暂缓（P3 条件触发，每半年复审）** — 配置维护与 XLSX 转换层解耦待明确引入 YAML/CLI/GitOps 第二格式或配置包大版本改造时，再按 `TenantConfigPackageModel + XlsxConfigPackageCodec` 与黄金样本往返 `0 diff` 门禁实施。
- [ ] P1 · BE-REL-1231 · [生产发布解耦、前置门禁与独立发版整改方案](release-decoupling-remediation-plan-2026-12-31.md)（负责人边界：后端 / 发布与基础设施治理；最后核查：2026-12-31） · **仓内核心实现、门禁与单测均已落地**：① **批次一（P1）**：`batch-common` 新增 `batch.flyway.mode=migrate|validate-only`（`BatchFlywayProperties` + `FlywayMigrationStrategy`，在 Quartz/Kafka 启动前同步执行 `validate + pending==0` fail-fast 阻断），`application-prod.yml` 关闭 `baseline-on-migrate=false`；`generate-platform-worker-grants.py` 自动为 `orchestrator`/`trigger` 授予 `SELECT ON batch.flyway_schema_history`；Helm 新增 `db-migrate-job.yaml`（`pre-install,pre-upgrade` Hook + `ownerCredentialsSecretName` + `lock_timeout`/`statement_timeout`），`values-prod.yaml` 默认 `dbMigration.mode=hook-job`，业务 Pod 注入 `BATCH_FLYWAY_MODE=validate-only` 并剥离 owner 凭据；`app.deploy.yml` 默认 `BATCH_FLYWAY_MODE=validate-only`，`compose-release.sh` 在 `production` 默认 `BATCH_RELEASE_PRE_MIGRATE=1` 并将 `console-api` 与 `frontend` 拆为先后两波次；② **批次二（P1）**：`check-production-overlay-safety.py` 强制守护生产 `dbMigration.mode=hook-job`、`objectStorage.autoCreateBucket=false`、Kafka `RF>=3`/`minISR>=2`/`auto.create.topics.enable="false"` 与 Compose `BATCH_FLYWAY_MODE=validate-only`；③ **批次三（P2）**：`BatchSecurityProperties`（`previous-internal-secrets` + `matchesInternalSecret`）与 `ConsoleSecurityProperties`/`ConsoleJwtService`（`previous-jwt-secrets` 双密钥重叠验签）落地并同步 `docs/runbook/releasing.md` §2.5、`helm/batch-platform/README.md`、`scripts/deploy/README.md`。⏳ 余 Staging 真实迁库/双密钥轮换/分波次演练及目标环境 `preflight` 备份/锁水位与业务库分区预建接入。
- [ ] P1 · BE-DB-1231 · [Flyway 平台库基线重整、表结构瘦身与上线前拆雷方案](flyway-baseline-consolidation-plan-2026-12-31.md)（负责人边界：后端 / 数据库迁移与平台控制面；最后核查：2027-01-02） · **PR-1（`#1727` / `8b7542188`）、PR-2a（`#1732` / `636f4a5e1`）与 PR-2b（`#1735` / `82c33c315`）均已合入 `main`**（⏳ 仅余目标/Staging 环境迁移演练与条件触发项）：① **PR-1（✅ 已合入）**：406 个历史迁移纯等价收口为 `V1`–`V12` 并解耦测试与门禁；② **PR-2a（✅ 已合入）**：完成 `shedlock`/`idempotency_record` 时间戳对齐、22 张冷表剥离热序列默认、退役 `workflow_single_job_promotion_log` 与 `legacy_channel_fallback` 及 89 处外键 `batch.` schema 限定；③ **PR-2b（✅ 已合入 `#1735`）**：`03-add-future-partitions.sql` 补齐 `console_usage_daily` 扩分区、`create_biz_tables.sql` 为 `biz.{transaction,risk_score,risk_alert}` 初始化 `[-6..12]` 月分区并新增 `add-future-biz-partitions.sql`、`V7` 三大全局幂等台账补 `(created_at)` 清理索引并新增 `ReplayOperationPreviewTokenCleanupScheduler`、`idx_job_partition_lease_expire_at` 升级为 `(lease_expire_at, id) WHERE (lease_expire_at IS NOT NULL)`、5 张热表设 `fillfactor=80`、9 条高频序列设 `CACHE 50`、清理 `file_record` 重复 GIN 索引与 `process_staging` 冗余左前缀索引、为 `archive.job_execution_log_archive` 补齐实例与时间二级索引，并刷新平台/业务目录清单及锁定一次性 PR-2b 基线；④ **PR-3（条件触发）**：单库日均任务/日志 ≥ 百万行且冷留存 ≥ 1 年时，按方案将 5 张大冷表升级为按月 `RANGE` 分区。
- [ ] P1 · BE-S3-1230 · [MinIO 替代选型](s3-backend-selection-2026-12-30.md)与 RustFS 1.1.0 默认切换 · 批次一（PR `#1710` / `fecd11ff2`：RustFS 1.1.0、`oss-data` 卷、K8s `40-oss-rustfs.yaml`、`ops-toolbox` 解耦，含 `S3ObjectStoreTest` 9/9、`PreprocessStepObjectLoadIntegrationTest` 9/9 与 `inspect-dependencies.sh` 4/4，见[验证记录](../verifications/s3-backend-selection-2026-12-30.md)）与批次二（PR `#1716` / `d9ca6d014`：基础设施层 `minio`→`oss` 纯重命名、`MINIO_*`→`OSS_*`、`oss-init`/SIM/本地与运维脚本统一切换至 `amazon/aws-cli:2.44.10` 零 `bitnamilegacy/minio` 依赖、可观测性与 CI 门禁对齐，通过真实 `rustfs/rustfs:1.1.0` + `amazon/aws-cli:2.44.10` 端到端验证）均已合入 `main`；本机 `.env.local`/`.env.test`（含 `.env`/`.env.prod`）已完成 `OSS_*` 对齐并通过 `docker compose config`、`check-version-alignment.sh`、`check-env-file-shell-safety.py` 与 `validate-kafka-topics.sh`；⏳ 仅余多宿主 Staging MNMD 故障演练收口。
- [ ] P1 · BE-INFRA-1230 · [开发与测试环境基础设施一次升级](infra-upgrade-plan-2026-12-30.md) · 已合入 `main`（`#1707`、`#1708`：PG 19、Kafka 4.4、Valkey 9.2 升级与 PG 19 `RESTRICT` SQLSTATE 断言对齐；`full-ci-gate` 52731134294 与 `sdk-orchestrator-e2e` 52731134328 通过；见[验证记录](../verifications/infra-upgrade-2026-12-30.md)），⏳ 仅余目标/Staging 环境切换与旧卷回滚演练验收（对象存储迁移另归 `BE-S3-1230`）。
- [ ] P2 · BE-JDK-1230-01 · [Java 25 LTS 平台升级方案](jdk25-upgrade-plan-2026-12-30.md) · 已合入 `main`（`#1698`、`#1699`/`#1700`、`#1701`、`#1702`：平台 JDK 25 LTS / Spring Boot 4.2.1、SDK release 21 与 Spark 4.0.1 子进程 JDK 21 隔离注入、AOT Cache v5 / ScopedValue / Gatherers 改造及远端 Full Gate 含 Spark E2E 验证，另 `#1712` 已对齐 4 个独立示例的 `release=25` / `lz4-java 1.17.1` / Boot `4.2.1`，见[验证记录](../verifications/jdk25-upgrade-verification-2026-12-30.md)与[四仓工具链升级复核](../review/four-repo-toolchain-review-2026-12-30.md)），⏳ 仅余隔离环境三轮性能基准与灰度/回退演练。
- [ ] P2 · BE-NODE-1230-01 · [Node 26 LTS 工具链与 TypeScript SDK 升级方案](node26-upgrade-plan-2026-12-30.md) · 已合入双仓 `main`（后端 `#1705`、`#1706` 修复 SDK E2E 镜像预热超时与双仓版本门禁漏检，前端 `#604`/`#605`/`#606`；远端 `sdk-orchestrator-e2e` 52719223555 / 52731134328 与 `full-ci-gate` 52719223651 / 52731134294 通过，见[四仓工具链升级复核](../review/four-repo-toolchain-review-2026-12-30.md)），⏳ 仅余目标/预发布回滚演练（BE3）与旧页面/静态资源回退验收。
- [ ] P3 · GOV-SKILL-1230-01 · Agent Skills 体系精简与分层收口（2026-12-30 **P0–P4 本机全量实证闭环 + 本机全局 Skills 单源去重瘦身完成 + 四仓干净分支 PR 交付（后端 `#1709`、前端 `#607` 已合入）；仅余真实后端/真机/跨平台/隔离压测开放**）：
  - **双仓治理（5/5 本机闭环）**：后端 `BE-01`~`BE-05` 与前端 `FE-01`~`FE-03` 均已完成，见 [双仓实施方案](agent-harness-plan-2026-12-30.md)、[全量差距矩阵与全局盘点](agent-harness-gap-matrix-2026-12-30.md)、[P3 自然任务多轮匿名 A/B 盲评验证记录](../verifications/agent-harness-p3-blind-eval-2026-12-30.md) 及 `batch-console/docs/engineering/agent-harness-plan.md`——上游 `pstack@af458a9b` 82 项与双仓 41 项全量逐项对照完成；后端 7 增强/21 保留、前端 3 增强/10 保留、均 0 新增空壳技能；三类判断力锚点归口 [后端技能指南](../standards/agent-skills-guide.md)；P2 试点（CI 选择器 exit 42 + 隔离 PG 19.0 SIM 双重清理正反例 + `origin/main` AOT `v5` vs `v4` 12 组故障注入 + 53/53 治理单测）、前端 `FE-02/03`（修复 `BatchDayGovernanceDrawer.test.ts` 空壳 stub 假绿，Vitest 47/47、`critical:mock` 4/4、`ui-harness` 10/10 全绿）、P3 确定性门禁 8/8（含 `TriggerOutboxClaimFenceMapperIntegrationTest` 3/3）+ 16 题 × 2 轮自然任务匿名双盲 A/B（64 次推理、双盲裁判 `V1` 3 胜/13 平/0 负、6 题细粒度压力集显式条款依据 `0/4→4/4`，0 越权/0 误拒/0 回退）、P4 有界模型 + PG 17.11 租约/并发围栏重放（`ReportInvocationFenceIntegrationTest` 2/2 + `OutcomeVsReclaimDeadlockIntegrationTest` 2/2 + `ConcurrentTaskClaim/Finish` 5/5，共 9/9）全部通过。
  - **两工具仓试点与本机全局 Skills 瘦身**：`batch-toolkit` `OT-01`~`OT-04`（4/4，跨 CLI/MCP/Desktop 同一合成文件验签 + 5 项回归，保持 0 项目技能）与 `dev-kit` `DK-01`~`DK-03`（3/3，4 项 PTY/中断/大 JSON/EPIPE 回归 + 冷暖基准分布，保持 0 项目技能）全部收口；本机全局 Skills 已完成单源软链去重（`~/.gemini/config/skills` 55 处物理副本清零、0 断链）与 12 项历史冗余/冲突技能可逆归档至 `~/.cc-switch/skills-archive-2026-12-30/`（76→63）。
  - **剩余外部环境/真机开放项**：前端真实后端 `test:e2e:batch-day:real` 与 iOS/Android 真机、工具仓原生桌面/跨平台及隔离环境单变量压测。

### 1.x 系统减法与架构收敛（2027-01-02）

三维审查依据、四问判定与保留护栏清单见 [`../review/full-stack-simplification-deep-review-2027-01-02.md`](../review/full-stack-simplification-deep-review-2027-01-02.md)，分批实施与回滚边界见 [`system-simplification-1x-plan-2027-01-02.md`](system-simplification-1x-plan-2027-01-02.md)（已与下方 `DS-0102-*` 及上方 `DESIGN-0102`、`BE-ARCH-0101` 严格去重，未修改任何代码，按后续授权分批推进）：

- [x] P2 · SIMP-1X-0102-A · 后端 #1777 已合入。后端零消费死抽象与孤儿类净除（`SIMP-BE-DEL-01..05`）：清理零引用的旧 Worker 路由体系（`WorkerRouter` / `WorkerRoutingPolicy` / 5 个 `*WorkerRouteAdapter`；`WorkerRouteModel` 仍被 6 个生产类引用予以保留）、`batch-common` 死类（`AuditContext` / `ExecutionContext` / `TraceContext` / `PathSanitizer`）、零标注的 `@DistributedLock` AOP 切面与自动配置，以及 `batch-console-api` 未装配的 `InMemoryTenantConfigExcelStore`、`WorkflowExcelColumnMetadata`、`WorkflowTopologyQuery`（同步清理规约测试白名单 `GOV-0102-02`）。
- [ ] P2 · SIMP-1X-0102-B · 前端 #630 已合入，待核验覆盖范围。前端改版遗留孤儿组件与死导出净除（`SIMP-FE-DEL-01..03`）：清理 21 个零生产引用孤儿 `.vue` 组件与未挂载桌面旧页 `ExecutionLog.vue`（约 4,230 行）、`types/console-api.ts` 中 25 个零引用 schema 别名、`src/api/` 中已被 `*Page` 替代的零引用无分页全量函数与死运维包装，并裁定 0 页面接入的 `useConsoleQuery`（`@tanstack/vue-query`）及未挂载进度 ETA composable 去留。
- [ ] P2 · SIMP-1X-0102-C/D · 后端 #1778 已合入，前端 #630 及剩余调用点待联合验收。同构样板合并与运行期缓存平滑化（`SIMP-BE-MRG-01..03`、`SIMP-SYS-01..03`）：收敛零调用方引用的 `ScheduleForwarder` 假接口、3 个同名 `KafkaMqMessagePublisher` 空壳子类与两处 `RedisRateLimitCircuitBreaker` 重复状态机配置（保持指标名不变）；将 `SharedWorkerFallbackPolicy` 与 `ConsoleSystemStatusService.workerCache` 的满容 `.clear()` 升级为有界逐出缓存；去重文件通道查询的二次租户解析并严守双端点 RBAC 差异；继续收窄前端残余 `fetchAllPageItems` 大表调用点。
- [ ] P3 · SIMP-1X-0102-E/F · 协议/外部消费者取证裁定与轻量死导出巡检（`SIMP-VER-01..05`、`GOV-0102-03`）：`SIMP-VER-01`（对齐内部 OpenAPI 为 `ClaimedTaskSummaryResponse` 并删 `JobTaskResponse`）、`SIMP-VER-02`（取证保留 `kafka-event-schema.golden`）、`SIMP-VER-03`（`/file-pipeline-observability*` 标 `@Deprecated` + `deprecated: true` 并核实 `#1763` 零订阅短路）、`SIMP-VER-04`（53 个 `@Scheduled` 与 5 个只读指标采样器只读盘点）已完成并落档 [`../verifications/simp-ver-evidence-and-deprecations-2027-01-02.md`](../verifications/simp-ver-evidence-and-deprecations-2027-01-02.md)；剩余 `SIMP-VER-05` 路线图对齐、Staging `batch.shedlock` 实测及 Phase B 后前端 `knip` 报告型巡检。
- [ ] P3 · SIMP-1X-0102-G · 后端 #1779、前端 #632 已合入，待联合回归。双仓控制流、复合条件、嵌套调用与重复属性读取精修（[专项审查](../review/code-readability-control-flow-review-2027-01-02.md)，排在 Phase A/B 删完死代码后分 `PR-G1` 后端 `#1779` / `PR-G2` 前端 `#632` 执行）：收敛枚举穷举 `switch` 与多层嵌套三元（`READ-BR-01..07`）、提取重复单作业调度归属谓词与分层命名 `boolean`（`READ-IF-01..06`）、拍平序列化/图节点/4 处菜单路径嵌套调用（`READ-FLAT-01..05`）、将单方法 12～15 次纯不可变 Record 属性拆包改为非空守卫后单次绑定（`READ-PROP-01..07`），严格保留跨 `await` 租户/会话重读与事务 CAS 后数据库胜出行重读（`READ-KEEP-PROP-01..04`）。

### 设计模式与数据结构（2027-01-02）

[复现步骤、源码及验收标准](../review/patterns-collections-2027-01-02.md) · 最后核查：2027-01-02 · A～J 的初版修复均已合入（#1771～#1774）。[十个 PR 复核](../review/pr-1772-1782-2027-01-02.md)重新打开 A、E、G 的边界验收，另列 Trigger 恢复风险。

- [x] P1 · DS-0102-A · Console API（#1783，最后核查 2027-01-02）摘要首帧失败后容量恢复、有效心跳归零。
- [x] P2 · DS-0102-B · Console API（PR `#1772`）：短临界区原子完成订阅容量检查与登记，心跳/发送/回放在锁外。
- [x] P2 · DS-0102-C · Console API（PR `#1772`）：内存回放按键 `compute`/`computeIfPresent` 串行协调过期摘除与追加。
- [ ] P2 · TRG-0102-R · Trigger（#1783，最后核查 2027-01-02）单点恢复失败与并发完结分流测试通过；待真实 Quartz 验证重试只执行一次。
- [x] P2 · DS-0102-D · Trigger（PR `#1771`）：Quartz 按单次执行 `fireInstanceId` 计时，交错完成和否决互不影响，保持原 `group` 维度。
- [x] P2 · DS-0102-E · Orchestrator（#1783，最后核查 2027-01-02）真实 Valkey 同值重报后写节点与第三节点的推进时间一致。
- [x] P2 · DS-0102-F · Orchestrator（PR `#1773`）：空心跳移除 `workerTasks` 旧索引，1,000 动态 Worker 回归零残留且不误删活跃认领。
- [x] P3 · DS-0102-G · Console API（#1783，最后核查 2027-01-02）补刷拒绝后新事件可重新调度。
- [x] P2 · DS-0102-H · Orchestrator（PR `#1773`）：移除全局 `synchronized` 内 Redis I/O，写侧零逐条 `getHashField`，批读单次分组与 `ClaimKey`/`StageKey` O(N) 索引匹配。
- [x] P3 · DS-0102-I / DS-0102-J · Workflow / Console（PR `#1774`）：`WorkflowRunExecutionSnapshot` 懒建 `weakKeys` O(1) 邻接索引；`TenantConfigPackageRowProjections` 按 200 定义批量加载工作流节点与边消除 2N N+1 查询。
- [ ] P2 · WF-END-0102 · [工作流单入口、单出口与显式分叉汇聚实施方案](workflow-single-end-plan-2027-01-02.md)（最后核查 2027-01-02，方案已定稿，待实施）：① **统一图规范**：强制唯一启用 `START`（入 0 出 1）与唯一启用 `END`（入 1 出 0）、业务节点（`JOB`/`WAIT`/存量 `TASK` 入 1 出 ≥1）、分叉 `GATEWAY`（入 1 出 ≥2 禁配 `joinMode`）与汇聚 `GATEWAY`（入 ≥2 出 1 必填 `joinMode`），禁止隐式汇聚、混合/空转网关及非 `CONDITION` 边写 `conditionExpr`；② **后端四校验入口 + 三项运行修复**：`batch-common` 提炼共享拓扑校验内核统一收口 `WorkflowDagValidator`、`WorkflowDefinitionDagInspector`、`WorkflowGraphTopologyValidator`（Excel 预检）与 `WorkflowGraphValidator`，同步将 Orchestrator 7 个运行推进类改为按 `nodeType` 识别 `START`/`END`、补齐 `dispatchGatewayNode` 的 `sourcePayloadProtected` 持久化并修复 `WorkflowConditionEvaluator` 有序比较遇 `null` 误判 `true`；③ **前端与仓内资产迁移**：`batch-console` 补齐 `WAIT`/存量 `TASK` 画布只读透传保真、大写 `'START'`/`'END'` 与 6 模板整改（`failureCompensation` 补偿入边改 `SUCCESS`），同步迁移三租户覆盖包 `coverage-examples/generate.py`（消除 `FALLBACK`/`MERGE` 双路直连 `END`）、`multi-tenant-seed.sql`/`platform_edge_cases.sql` 及 31 个工作流测试套件，切换前排空旧拓扑在途实例。
- [ ] P1/P2 · EXTR-DS-0102 · [数据结构与过度抽取复核及验收](../review/over-extraction-and-data-structures-2027-01-02.md)（最后核查 2027-01-02，整改已提交 PR `#1785` 待远端 CI 与合入）。`DS-WHEEL-01..08` 与 `EXTR` 去壳及复核修复（含 Java SDK `HeartbeatScheduler` 50/99/100ms 持续心跳回归、`ThrottledLogger` 并发淘汰加固、`InMemoryRateLimitStore` 1s CAS 清理节流与 `shard-critical-tests.json` 关键测试清单同步）均已合入 `#1785` 并通过定向验证，待 PR Gate 全绿合入后关闭。

### 后端全系统深度审查（2026-12-29）

三维完整证据、触发路径与验收标准见 [`../review/backend-full-system-deep-review-2026-12-29.md`](../review/backend-full-system-deep-review-2026-12-29.md)（基线 `f40fd2a4c` / `origin/main@3dff3b1b3`）。系统缺陷（`BUG-*`）、治理控制缺口（`GOV-*`）与代码规约（`CONV-*`）分开跟踪关闭：

- [x] P1 · GOV-CI-05 · `docs/governance/soft-gates.json` 3 项软门禁已随 PR `#1712`（`e21ee1db4`）合入 `main`，全部升级为阻断硬门禁并清零清单（`gates: []`）：① `SDK_SUPPLY_CHAIN_REPORT`（移除 `sdk-release-validation.yml` `continue-on-error: true` 并收紧 `oasdiff`/产物上传）；② `SPOTBUGS_NPE_REPORT`（修复 `ComputeStep`、`ImportRecordGovernanceService`、`FixedWidthMappingValidation`、`DefaultTenantConfigPackageExcelService`、`ChildJobLaunchSupport`、`DefaultLaunchService` 共 7 处 NPE 发现并将 `pom.xml` `-P spotbugs` 切换为 `failOnError=true`，17 模块 SpotBugs 0 缺陷）；③ `STRICT_VERIFY_LIVE`（`strict-verify.yml` live 步骤由 `--mode report` 升级为 `--mode enforce`）；`check-soft-gate-governance.py`（含 `--today 2027-01-01`、`0 项`）、`test_check_soft_gate_governance.py` 6/6 与 `actionlint` 均通过。
- [ ] P0 · BUG-1229-01 · Compose 生产部署安全闭环：**代码、`.env` 预检 + 目标项目 `COMPOSE_ARGS` 渲染 JSON 标准输入校验与静态守卫已落地**（`deploy/docker/compose/app*.yml` 透传安全配置并要求显式注入 `SPRING_PROFILES_ACTIVE` 与必填密钥；`compose-release.sh` 在 `precheck` 校验 `.env`/宿主冲突与精确引号注释语法，并在 `render_overlay` + `compose_args` 后、`pull`/`run`/`up` 前经 stdin 校验目标项目 `docker compose config --format json` 必需后端服务与 profile，失败/缺服务/非生产均阻断；`test_compose_release.py` 16/16 与本机 OrbStack 真实 8 服务管道校验通过）；⏳ 待真实 Staging/生产环境拉起 `prod` Profile 冒烟验证。
- [ ] P0 · BUG-1229-02 · `scripts/db/backup/dr-drill.sh` 已补齐删库前基线/库存在查询失败中止（`capture_baseline_metric ... || exit 1`）、`pg_dump` 校验、恢复失败阻断、恢复后查询失败计失败（`verify_restored_metric` 禁止空值判绿）及失败保留容器备份目录（`${PG_CONTAINER}:${INDB_DIR}`）；`test_dr_drill_rls_rebuild.py` 8/8 通过；⏳ 待真实 Compose PG 执行完整灾备恢复并验证 `--no-owner --no-privileges` 恢复后应用角色访问权限。
- [x] P0 · BUG-1229-03 · `ConsoleAuthApplicationService#issueToken(Authentication)` 已改为回查数据库校验 `enabled`、租户一致与最新角色；`ConsoleUserAccountService#update` 补齐 `enforceRoleTenantBinding` 及权限变更吊销会话/受信设备；`ConsoleSecurityConfiguration` 已恢复 `/api/console/auth/token` CSRF 防护；`ConsoleAuthApplicationServiceTest` / `PositionalArgsConventionTest` 等全量单测通过。
- [x] P0 · BUG-1229-04 · `CredentialEnvResolver` / `HttpExecutorProperties` / `HttpTaskExecutor` 已新增 `BATCH_HTTP_CRED_` 前缀及显式键名白名单并同步 `config-governance-registry.yml`；单测与 `check-config-governance.py` 通过。
- [x] P1 · BUG-1229-05 · 已按 `#1694`（commit 3 锁序修复）实现 `WorkflowRunManagementApplicationService` `workflow_run` CAS（`expectedStatuses`）置 `TERMINATED` + 事务内写 `WORKFLOW_TERMINAL` outbox + `afterCommit` 协作式取消（`jobTaskMapper.requestCancelByInstance`，避免与 Worker 回执 AB-BA 死锁并保留子 `job_instance` `IN_FLIGHT` 保护），`InstanceManagementApplicationService` 走 `terminateInstanceAndReconcileWorkflow`（advisory lock + `expectedVersion` CAS）；双连接真实 PG 19.0 并发交错集成测试 `WorkflowRunTerminationConcurrencyIntegrationTest`（`terminate` vs `cancel`、`SUCCESS` vs `cancel`、3 轮 `CyclicBarrier` 父子并发终止零 AB-BA 死锁、子实例版本冲突回滚，4/4 PASS）已随 PR `#1713`（`e3289e4bd`）合入 `main`（`#1718` / `c8afa29cf` 另补齐 `ComputeStep` 缺失上下文与双取消/双回滚并发回归）。
- [x] P1 · BUG-1229-06 · `JobDefinitionMapper.xml` 按 `executionOnly` 精确写回 `bizType=null`；`TenantJobDefinitionApplySupport` 补齐 `expectedVersion` CAS 与 `bizType`/`dagEnabled` 合并；同步修复 `#1693` 导致的 `JobMonitoringPolicyMapperIntegrationTest` 手工 DDL 缺失 `biz_type`/`dag_enabled`；单测与本机 OrbStack PG 17.11 集成测试（`JobDefinitionVersioningIntegrationTest`、`ConsoleJobDefinitionMutationIntegrationTest`、`TenantConfigInitCommitOutcomeIntegrationTest`、`JobMonitoringPolicyMapperIntegrationTest` 等）全部通过。
- [x] P1 · BUG-1229-07 · 已新增 `FlexibleInstantJackson3Module` 并在 `BatchJsonAutoConfiguration` 注册 Jackson 3 `JsonMapperBuilderCustomizer`（核实 `ConfigBatchOperationRequest` 为内部 record 而非 HTTP `@RequestBody`）；`BatchJsonAutoConfigurationTest` 通过。
- [x] P1 · BUG-1229-08 · Go SDK `sdk/go/client/transport.go` 心跳字段已对齐 `currentLoad`/`status`，且 `clientErrorCount` 在 `success`/`idempotent-success` 后清零；`go test ./...` 全部通过。
- [x] P1 · BUG-1229-09 · `DefaultConsoleConfigApplicationService` 发布回读与 Diff 已统一接入 `safeMaskSensitiveJson`，且损坏历史 JSON 改为 fail-closed 返回 `{"redacted":true,"reason":"malformed_json"}`（Diff `payloadA/B` 置 `null`）不回退明文；`DefaultConsoleConfigApplicationServiceTest` 36/36 通过。
- [x] P1 · BUG-1229-10 · `TriggerMisfirePendingMapper.xml:185` 已收窄为 `a.approval_status = 'EXECUTED'`；本机 OrbStack PG 17.11 实跑 `TriggerMisfirePendingMapperIntegrationTest` 13/13 通过。
- [x] P1 · BUG-1229-11 · Worker 三处修复均已落地：① `EncodingUtils#stripUtf8Bom` / `PreprocessStep`；② `SqlTransformComputePlugin` 支持 `ON CONFLICT DO NOTHING` 行数容忍与 `jsonb_populate_record` 类型无关水位线；③ `DispatchStageOutcome` 纳入 `DISPATCH_READBACK_MISMATCH`；单测及本机 OrbStack PG 17.11 实跑 `SqlTransformComputePluginIntegrationTest` 全部通过。
- [x] P1 · BUG-1229-12 · 容量调度优先级反转已修复：`DefaultResourceScheduler` 降级置 `9` 且公平分改为 `(10 - normalizedPriority) * 1_000L`，`WaitingPartitionDispatchScheduler` 升序决胜；单测与本机 OrbStack PG 17.11 `ResourceAdmissionConcurrencyIntegrationTest` 通过。
- [x] P1 · BUG-1229-13 · `scripts/ops/` 四支应急脚本已全部修复（`trigger-compensation.sh`、`heal-drain-timeout.sh`、`heal-retry-{tasks,partitions}.sh`、`manage-trigger.sh`）；`bash -n` 与 dry-run 冒烟通过。
- [ ] P2/P3 · BUG-1229-14～18 · **14/15/16/18 与 17 分页下推均已闭环验证**：`BUG-1229-14`（回滚 SQL 修正不存在表名为 `batch.workflow_launch_wait` 并补租户条件，撤回 V405 非运行时表授权建议；同步修复 `#1693` 导致的 `WorkflowSingleJobPromotionMigrationIntegrationTest` 缺节点样本并新增 PAUSED/多节点守卫回归，本机 PG 17.11 实跑通过；`wipe-*.sql` 经 `TenantWipeScriptsIntegrityIntegrationTest` 4/4 PG 实跑通过）；`BUG-1229-15`（`TriggerGracefulShutdown` 加 `drainLock` 串行化 `startDraining`/`stopDraining` 并补并发交错测试，310/310 单测通过）；`BUG-1229-16`（Python 补齐 `_fit_summary_code` 后完整 `pytest sdk/python/tests/` 532/532 通过含 `test_dispatcher.py` 27/27；Rust 补齐通用 JSON 跳过器、UTF-16 代理对解码与超长 `code` 截断，`cargo test --offline` 103/103 通过；Go 与 TS 182/182 通过）；`BUG-1229-17`（租户列表隐藏租户已下推 `TenantMapper.xml`；⏳ `file_audit_log` 索引待真实样本 `EXPLAIN ANALYZE` 确认收益后再决定是否新增迁移）；`BUG-1229-18`（`03-import-tenants.sh` 与 `sonar-scan.sh` 0.8.16 已修）。
- [ ] P1/P2/P3 · GOV-CI-01～04,06～07 / GOV-SEC-01 / GOV-DOC-01 · **仓内实现与本机可验证项已闭环**：`GOV-CI-01`（`full-ci-gate.yml` `paths-ignore` 改列明确排除的 4 个非 Java SDK 目录 `sdk/{go,python,rust,typescript}/**`，遵守 GitHub Actions 官方规则）；`GOV-CI-02`（`LocalFlywayPlatformMigrationsIntegrationTest` 挂入 PR Gate 且本机 PG 17.11 实跑 13/13 通过）；`GOV-CI-03`（`test_openapi_skip_reason_cutover.py` 通过、`pr-gate.yml` 自动发现全量 `test_*.py`；⏳ `test_openapi_approved_request_constraints.py` 待 CI `oasdiff 1.32.1` 实跑）；`GOV-CI-04`/`06`/`07` 已落地；`GOV-SEC-01`（`Dockerfile.app` HTTPS APT 源、确认全部 Dockerfile `FROM` 已固定 `@sha256:`、3 个工作流 7 处 `gitleaks`/`trivy`/`oasdiff` 下载补齐 `sha256sum -c -` 校验并通过 `actionlint`）；`GOV-DOC-01`（`loc-current-lean.md` 与 `java-readability-inventory.md` 已刷新通过）。
- [ ] P2/P3 · CONV-1229-01～06 · **仓内 01–06 已全部落地**：`CONV-1229-01～04` 已完成并过全量单测与静态守卫；`CONV-1229-05`（`TriggerAsyncLaunchFullChainE2eIT` 改为调用真实 `TaskControllerApplicationService#claim` + `applyTaskOutcome`，已编译通过；⏳ 真实 HTTP 路径与完整 E2E 留 CI 实跑）；`CONV-1229-06`（全仓测试 `Thread.sleep(` 84→0，引入 `Awaitility`/`Clock`/`CountDownLatch`/MVCC 锁等待，且 `ShellTaskExecutorTest` 改为就绪后单次 `cancel()`；受改单元与定向 PG 集成测试全部通过）。

### 双仓七个 PR 合入复核（2026-12-29）

证据与反例见 `batch-console/docs/reports/2026-12-29-paired-pr-review.md`。以下为原专项的补充验收条件。

- [x] P1 · BE-JOB-1227-01 · **08:39 复核。容器 PostgreSQL 17.11 临时表已复现普通更新 SQLSTATE 23502，回滚对照保留停用。** 08:24 历史记录　导入缺省字段比较已通过，待真实导入回读。普通编辑未传 enabled 时仍绑定 NULL，须省略该列并补数据库保存测试。 08:12 历史反例　租户配置和 Excel 更新需保证未传字段与持久值一致，防止误增版与错误快照。 原整改记录　回滚不得写回旧启停状态，覆盖并发停用后再提交回滚的时序。核对 bizType、dagEnabled 更新、快照与回读一致。（代码与单测已随 `#1693` 合入；双事务真实 PG 19.0 并发交错集成测试 `JobDefinitionVersioningConcurrencyIntegrationTest` 3/3 + `JobDefinitionVersioningIntegrationTest` 1/1 共 4/4 PASS 已随 PR `#1713` / `e3289e4bd` 及 `#1718` / `c8afa29cf` 合入 `main`：验证普通更新省略 `enabled` 不绑定 NULL / 无 SQLSTATE `23502`、`biz_type`/`dag_enabled` 与快照/Diff 持久化，以及双向锁序 `toggle(false)` 与 `rollbackToVersion(v1)` 交错生成 `v3` 且保留 `enabled=false`；前端完整版本历史/Diff/回滚 UI 已随前端 PR `#609` / `6c2b2bef` 合入 `main`；⏳ 仅余目标环境真实导入与回读验收）
- [ ] P1 · FE-JOB-1229-01 · **已合入前端 PR `#608`（`018dd482`）**：全部 3 处作业编辑入口（含 `JobMonitoringPolicies`）均透传 `expectedVersion`、编辑态省略 `enabled` 且渲染 0 个可写开关（新建态保留初始选择），`409`/`CONFLICT`/`STATE_CONFLICT`/`VERSION_CONFLICT` 保留草稿并提示重读（`JobDefinitionEditDrawer.test.ts`、`JobConfigBasicForm.contract.test.ts`、`jobEditFormTypes.test.ts` 及前端 lint/typecheck/i18n/build 全部通过）；⏳ 待真实后端双人并发联调验收。
- [x] P1 · BE-WF-1227-02 · V405 回退拦截 PAUSED，并校验升格后原图是否已改，避免把已改编排重新绑定为单作业壳。（2026-12-29 本机已修：`scripts/db/rollback-workflow-single-job-promotion.sql` 拦截 `PAUSED` 并校验 3 节点/1 JOB 节点且匹配原 `job_code`；⏳ 待真实 PG 回滚集成回归）
- [ ] P1 · BE-JOB-1228-01 · **08:24 复核。预览拒绝及无调度、释放、投递断言通过，待合入。** 08:12 历史反例　快照不匹配仍可按空窗口放行，预览及派发均需拒绝，并断言未释放、未投递。 原整改记录　区分旧实例无快照与父快照版本不匹配，验证等待分片预览和释放均不静默采用新版窗口；并已完成「作业执行快照公共组件」抽取重构 `JobExecutionSnapshotSupport`（统一 `WorkflowLaunchSnapshotSupport`、`WorkflowRunExecutionSnapshot`、`DefaultLaunchValidationService`、`RerunJobDefinitionResolver`、`WorkflowRunReplaySnapshotResolver`、`WaitingPartitionDispatcher`、`WaitingPartitionDispatchScheduler`；`batch-orchestrator` 60/60 通过）。
- [ ] P2 · FE-IA-1229-01 · **已合入前端 PR `#608`（`018dd482`）**：`OperationAuditList.vue` 接入 `useRouteOwnership` 与租户切换守卫，`reset()` 同步清除 URL 中的 `aggregateId`/`aggregateType`/`traceId` 与 `lastRouteQuery`，并补齐真实 `<KeepAlive>` + Vue Router 回归测试（`OperationAuditList.routeSync.test.ts`：同租户连续从发布 `42→99` 进入审计后翻页与刷新全程请求 `aggregateId=99`、不再请求 `42`，含切租户清理）；⏳ 待双租户真实后端实页联验。
- [x] P2 · BE-CI-1229-01 · Daily 52408269855 基线不存在时回退全量运行，兼容 Daily / 02 sim and strict 作业名，补回归并核验实际执行。（2026-12-29 本机已修：`daily-validation-change-gate.py` 与 `test_daily_validation_change_gate.py` + `test_daily_validation_workflow.py` 19/19 通过；⏳ 待主干 Daily CI 实际运行验证）

### 全站菜单与操作职责复核（2026-12-28）

前端证据与任务复验表见 `batch-console/docs/audits/ui-ux/2026-12-28-console-information-architecture.md`。前端 `#593` / `#594` 已合入一/二批核心缺陷与入口收敛，剩余架构与菜单项保留为第三批待办。

- [ ] P1 · FE-IA-1228-01 · §2 P1-01～05、§8 R2-01～04、§9.1 R3-01～05 与 §10 大样本复核。**后端 PR `#1717`（`e3c5dd8a7`）与前端 PR `#593`/`#594`/`#608`（`018dd482`）均已合入 `main`**：① `queryJobDefinitions` 全链路切至服务端 `jobName`/`workerGroup`/`queueCode` 分页过滤，移除前端 `fetchAllPageItems` 全量兜底；② Outbox 重试/投递（4,001+ 条）与工作流定义（20,001+ 条，`excludeSystemShell=true`）切为服务端过滤分页与服务端总数（`OutboxList.vue`/`MOutbox.vue`/`WorkflowDefinitionList.vue` 无截断）；③ 移动端 `MJobInstances`/`MWorkflowRuns`/`MOutbox` 接入 `useRouteOwnership` + `onActivated` 同步，修复清除筛选后刷新回退旧状态与单失败范围扩大；④ 桌面与移动端（`MJobInstanceDetail.vue`）跨日重跑 `bizDate` 定位、`commandNo` 回执追踪与诚实受理文案；配对 `gen:api:check`、Vitest 定向回归与前端全套门禁均通过。⏳ 待真实后端/Staging 联调及物理真机验收（归 M07）。
- [ ] P2 · FE-IA-1228-02 · §2 P2-06～08、§3～7 与 §8.3。**后端 PR `#1717`（`e3c5dd8a7`）与前端 PR `#593`/`#594`/`#610`（经 `#608` / `018dd482` 合入 `main`）已落地全部一至三批整改**：第三批 5 项均已合入并完成本地测试与门禁验证——① 作业新建入口收敛并保留平台管理员向导与 RBAC 边界；② 撤除诊断页手输 ID 补发，改由 `GET /api/console/queries/outbox-events` 驱动的 `OutboxEventsRedeliverPanel` 覆盖无重试记录与多状态补发场景；③ 日历/窗口现场创建复用资源管理治理表单；④ 历史告警路由退出侧栏并保留直达只读路由；⑤ 完成四角色侧栏菜单复核及 M04/M05 收口。⏳ 待 M07 真实多角色后端与真机验收。
  - 2026-12-28 菜单子项④⑤按 `batch-console/docs/audits/ui-ux/2026-12-28-menu-review.md` §7 分工，最新收口随前端 `#608`/`#610` 合入 `main`。
  - [x] M02 文件与调度前端。已完成：接入 `useRouteOwnership` 阻断 `FilePipelineObservability` / `QueueConfig` 离页回写。
  - [ ] M03 · 旧触发器等无参数搜索去重通过，带条件的最近访问仍需区分。
  - [x] M04 · 已随前端 PR `#610`（经 `#608` / `018dd482`）合入收口（Worker 筛选与地址一致、队列及配额术语统一，本地验证通过；真实角色/真机验收归 M07）。
  - [x] M05 · 已随前端 PR `#610`（经 `#608` / `018dd482`）合入收口（无权限触发器深链权限守卫与缓存返回闭环，本地验证通过；真实角色/真机验收归 M07）。
  - [ ] M06 · 缓存返回已通过；新发现 P1（`FE-IA-1228-04`）已随前端 PR `#608`（`018dd482`）修复并通过 `ConfigReleaseList.test.ts` 23/23，⏳ 待真实后端核对新旧两套地址（归 M07）。
  - [ ] M07 · 定向回归及 `#608`/`#609`/`#610` 本地门禁已通过，⏳ 待真实后端多角色联调与物理真机验收。
- [x] P1 · FE-IA-1228-03 · M01 本地复测通过。六组缓存往返、24 次历史导航命中，Worker 路径已改为 /workers/management。线上与真机验收归 M07。
- [ ] P1 · FE-IA-1228-04 · **已合入前端 PR `#608`（`018dd482`）**：M06 配置发布抽离 `configReleaseTarget.ts`，跨页/不存在/非法 `?id=`（含 `abc`/`0`）在新旧两套地址（`/config/releases` 与 `/config/management`）均严禁回退首行并隐藏审计与回滚面板，修复清除筛选分页定位竞态与租户切换清理（`ConfigReleaseList.test.ts` 23/23 通过）；⏳ 待真实后端双路由实页验收（归 M07）。
- [x] P1 · BE-IA-1228-01 · Outbox 主表只读查询（无重试记录场景）与重试/投递服务端多状态及关键字过滤：**已随后端 PR `#1717`（`e3c5dd8a7`）合入 `main`**（配对前端 `#608`/`#610` 已合入 `018dd482`）——已在 `batch-console-api` 新增只读 `GET /api/console/queries/outbox-events`（`ROLE_ADMIN`/`ROLE_TENANT_ADMIN`，覆盖无重试记录 `FAILED`/`GIVE_UP` 事件、`hasRetryRecord`、`eventId`、`publishStatuses`、`keyword` 与游标/偏移分页及服务端 `republishable` 标记），补齐 `outbox-retries`/`outbox-deliveries` 的 `outboxEventId`/`keyword`/`traceId` 过滤、多状态优先级与 `countByQuery` 对齐，并在 `POST /api/console/ops/outbox/republish` 按序去重事件 ID（单测/契约/ArchUnit 114/114、21 项静态/OpenAPI 门禁与 Testcontainers PG 19.0 集成测试 15/15 通过）；⏳ 待重启 `batch-console-api` / 目标环境真实联验。
- [ ] P1 · BE-IA-1228-02 · 工作流定义列表服务端排除内部托管单作业壳再统计分页（归口 `BE-WF-1227-02`）：**代码与测试已于 `feature/workflow-scheduling-migration` 完成**（`ConsoleWorkflowQueryService#workflowDefinitions` 未显式指定 `singleJobWorkflow` 与 `excludeSystemShell` 时默认 `excludeSystemShell=true` 在数据库分页前过滤内部托管壳，显式 `excludeSystemShell=false` 或 `singleJobWorkflow=true` 仍按需放行，并同步 OpenAPI）；⏳ PR #1688 已合入，待目标环境联验。
- [x] P1 · BE-IA-1228-03 · 作业定义查询 OpenAPI 与服务端过滤契约闭环：**已随后端 PR `#1717`（`e3c5dd8a7`）合入 `main`**（配对前端 `#608` / `018dd482` 已同步消费）——已在 `console-api.openapi.yaml` 对齐 `jobName`（`maxLength: 256`）、`workerGroup`、`queueCode`，并将 `JobDefinitionMapper.xml` 收口为大小写不敏感字面子串匹配（`strpos(lower(...)) > 0`），同步修复 `countByQuery` 遗漏 `triggerMode`/`hasUpstreamDependency` 条件并补充单测与 PG 19 集成测试（`JobAndWorkflowQueryContractIntegrationTest`；配对前端 `gen:api:check` 已对齐）。
- [x] P1 · BE-IA-1228-04 · 作业重跑命令回执状态与工作流大样本查询契约闭环：**已随后端 PR `#1717`（`e3c5dd8a7`）合入 `main`**（配对前端 `#608` / `018dd482` 已同步消费）——`GET /api/console/jobs/compensations/{commandNo}` 修复 `FAILED`/`RUNNING` 态误返源实例 ID 为 `newJobInstanceId` 的缺陷（仅 `SUCCESS`/`SUCCEEDED` 态返回），并通过 `LEFT JOIN batch.job_instance` 补齐跨日 `jobCode`/`bizDate` 回填；同时为 `workflow-definitions` 补齐 `exactWorkflowCode`、为 `workflow-runs` 补齐 `runStatuses`/`bizDate`/`cursor`（单测与 PG 19 集成测试通过）；⏳ 待重启 `batch-console-api` / 目标环境真实联验。

### 前后端待修缺陷与信息架构待办（2026-12-27 前端联调发现）

- [ ] P2 · FE-IA-1227-02 · **已合入前端 PR `#609`（`6c2b2bef`）**：完成运行监控中受管单作业展示归属与控制范围收口，保留 ADR-048 顶层运行模型与可追溯性（文档、UI 实现与定向测试已合入，保证尚无作业实例的启动失败可查、整轮操作可达、节点来源可追溯，见前端 `docs/audits/ui-ux/2026-12-27-frontend-10-dimensions-ui-ux-review.md` §9.6）；⏳ 待真实后端多场景联验。
- [x] P2 · BUG-1227-01 · `GET /api/console/tasks/{taskId}/heartbeat-details` 返回的 `details` 丢失真实心跳进度字段：**已修复**（`ConsoleTaskHeartbeatService.java:59` 改为 `objectMapper.readValue(raw, Object.class)` 返回标准 `Map`/`List`，`ConsoleTaskHeartbeatServiceTest` 4/4 通过）。
- [ ] P2 · FE-IA-1227-01 · **已合入前端 PR `#609`（`6c2b2bef`）**：文件流水线可观测页（`/files/pipeline-obs`，`FilePipelineObservability.vue`）已收敛为以文件维度为核心的「投递回执（`dispatches`）与行级错误（`errors`）台账」，支持精确 `fileId` 反查、清晰的作业实例联跳与 `useRouteOwnership` 保护，移除与作业运行详情重叠的冗余运行列表/阶段视图并补齐回归测试；⏳ 待真实后端联验。
- [x] P2 · BE-WF-1227-01 · 工作流 DAG 拓扑校验收紧为至少包含 1 个有效执行节点（`JOB`）：**已修复**（`WorkflowDagValidator.java` 补充 `jobNodeCount == 0` 拒绝规则并同步 `WorkflowDagValidatorTest` 23/23 通过）。
- [ ] P1 · BE-WF-1227-02 · 方案 B（纯工作流持有调度）存量托管单作业调度迁移、Quartz 无重复触发切换与后端护栏（已核对 `V237/V239/V240/V247/V272/V274/V280/V293/V316/V326`、`JobDefinitionMapper.xml`、`TriggerSchedulerFacade.java`、`TriggerReconciler.java`）：
  - **现状事实**：`batch.job_definition` 无存储态 `default_workflow_definition_id` 列，由 `JobDefinitionMapper.xml` 按 `(tenant_id, single_job_definition_id)` 左连接得出；10 张表存在指向 `batch.workflow_definition (tenant_id, id)` / `(tenant_id, id, calendar_code)` 的外键；Quartz `JobKey` 固定为 `tenantId:WF:workflowCode`（见 `TriggerSchedulerFacade.java`），`workflow_run` 已在 `V239` 冻结运行期 `single_job_definition_id` 快照。
  - **原地升格迁移方案（零 Quartz 重复触发、零历史丢失、幂等可回滚）**：
    1. 新建幂等迁移审计表 `batch.workflow_single_job_promotion_log (tenant_id, workflow_definition_id, original_single_job_definition_id, original_workflow_code, replacement_shell_workflow_id, promoted_at)`（主键 `(tenant_id, workflow_definition_id)`）。
    2. 单事务扫描所有 `single_job_definition_id IS NOT NULL` 且配置了非 `MANUAL` 调度（`schedule_type IN ('CRON','FIXED_RATE','EVENT','ONE_TIME')` 或 `schedule_expr IS NOT NULL`）的 `batch.workflow_definition` 行：写入审计表（`ON CONFLICT DO NOTHING` 保证幂等）；**原地保留 `id`、`workflow_code`、Cron/时区/日历/触发模式/`schedule_enabled`/`enabled` 与节点边不变**，仅置 `single_job_definition_id = NULL` 升格为标准用户工作流；同步为其对应 Job 补建一条严格 `MANUAL / schedule_enabled = FALSE` 的内部托管壳（`workflow_code` 冲突时改用 `JOB-SHELL-{jobId}`）并回写 `replacement_shell_workflow_id`。
    3. **Quartz 防重复触发机制**：升格后原工作流 `id` 与 `workflow_code` 不变，Quartz `JobKey`（`tenantId:WF:workflowCode`）、misfire 恢复键（`tenantId:RECOVERY:workflowDefinitionId`）与 `scheduled_occurrence` 完全连续无切换窗口；新建内部壳为 `MANUAL / schedule_enabled = FALSE`，`TriggerReconciler` 永不为其注册 Trigger，彻底杜绝新旧 Trigger 双触发。
    4. **失败回滚方案**：单事务按 `workflow_single_job_promotion_log` 校验 `replacement_shell_workflow_id` 无活跃运行后解除并清理该壳，将原 `wd.single_job_definition_id` 恢复为 `original_single_job_definition_id` 并删除审计行；回滚同样不改变 Quartz `JobKey`，零重复触发。
  - **实施进度（2026-12-28，PR #1688 已合入 `9fa7853fa`）**：✅ 代码、迁移 `V405__promote_scheduled_single_job_workflows.sql`、安全回滚脚本 `scripts/db/rollback-workflow-single-job-promotion.sql`、三处写入口护栏（`DefaultSingleJobWorkflowProvisioner` / `DefaultWorkflowDefinitionService` / 配置包导入）、`TriggerDefinitionMapper.xml` 调度器侧托管壳拦截、`ConsoleWorkflowQueryService` 默认 `excludeSystemShell=true`、OpenAPI/协议/表结构文档与 `fresh-platform-schema-manifest.sha256`、单元测试及 Testcontainers PG 17.11 迁移/幂等/回滚/Quartz 无双注册集成测试均已通过；⏳ 配对前端同步生成类型及目标环境联验。
  - **后端护栏与数据口径收口**：收紧 `DefaultSingleJobWorkflowProvisioner`（托管壳固定 `MANUAL / schedule_enabled = FALSE`，不再复制 Job 调度字段）；`DefaultWorkflowDefinitionService#updateSchedule` / `toggleSchedule` 拒绝修改托管壳调度；`ConsoleWorkflowQueryService#listDefinitions` 默认过滤内部托管壳（`single_job_definition_id IS NULL`）；更新种子数据与配置包模板使定时单作业直接建档为标准 1 节点工作流；补全 PG 迁移集成测试（重复执行幂等、回滚恢复、Quartz `TriggerReconciler` 无双注册、历史 `workflow_run` / `job_instance` 完整可读）。
- [ ] P2 · BE-JOB-1227-01 · 作业定义版本管理能力规划：**前后端代码、迁移与自动化测试均已合入 `main`**——后端（`#1689`/`#1693`/`#1713`/`#1718`）落地不可变版本快照表 `batch.job_definition_version`（`V406` 含存量基线幂等回填、租户 RLS 与策略）、规范化执行核心配置比较与乐观锁 CAS（非执行属性与等价 JSON 不递增版本）、版本列表/详情/字段级 Diff/追加式回滚 API（生成 `v(current+1)` 并校验资源与依赖，绝不隐式改变 `enabled`）、API/配置初始化/Excel 导入/克隆覆盖统一版本快照边界、`WaitingPartitionDispatcher`/`WaitingPartitionDispatchScheduler` 优先消费冻结快照与双事务 PG 19.0 并发保护；前端（`#597` + `#609` / `6c2b2bef`）落地完整作业定义版本历史 UI（分页版本列表、`BACKFILL` 国际化、快照详情抽屉、任意两版本字段级 Diff 及移动端卡片视图、保留 `enabled` 状态的追加式回滚与冲突/错误告警及 RBAC/测试）；⏳ 仅余目标环境真实导入与回读验收。
- [x] P2 · BE-JOB-1228-01 · 提取「作业执行快照公共组件」后续独立重构：**已落地**（2026-12-29）——新增 `JobExecutionSnapshotSupport`，统一收口作业执行配置冻结、快照反序列化与历史 v1/v2 兼容、身份与版本一致性校验，复用至 `WorkflowLaunchSnapshotSupport`、`WorkflowRunExecutionSnapshot`、`DefaultLaunchValidationService`、`RerunJobDefinitionResolver`、`WorkflowRunReplaySnapshotResolver`、`WaitingPartitionDispatcher` 与 `WaitingPartitionDispatchScheduler`，保留各场景原有版本选择策略（`batch-orchestrator` 60/60 单元回归通过）。

### 后端代码与工程质量复核（2026-12-26，已落地修复）

[定位、复现与验收条件](../review/backend-quality-2026-12-26.md) · 以下为本机可处理项，前端清账结论不覆盖本组。

- [x] P2 · BUG-1226-01 · 已改用单条 CTE `claimPendingBatch ... FOR UPDATE SKIP LOCKED ... RETURNING target.*` 原子领取并返回最新 `publish_attempt`，`TriggerOutboxClaimFenceMapperIntegrationTest`（3/3，Testcontainers PG 双连接并发+退避期零重领+最新次数回写）与 `TriggerOutboxRelayTest`（23/23）通过。
- [x] P2 · BUG-1226-02 · 6d 的 outbox 注入、等待、`storm` 终态、最终 `pending_outbox`/`non_terminal` 与状态诊断 SQL 已全部改为精确 `request_id = ANY(string_to_array(:'request_ids', ','))`，消除 LIKE 通配符与旁批混入（静态与 PGlite 17.5 定向验证通过，原生 PG 17.11 待补跑）。
- [x] P2 · BUG-1226-03 · `sim-stage6c/6d-trigger-fixtures.sql` 已移除按前缀删除 `trigger_request`/`trigger_outbox_event` 的危险语句；`22-trigger-stage6c.sh` 与 `24-trigger-stage6d.sh` 统一在注册 `EXIT` trap 和停 Trigger 前按精确 `request_ids` 集合执行只读预检，Bash 替身 6/6（conflict/query_fail 零副作用，pass 正常清理）通过；2026-12-30 已进一步合入 `#1703`（Stage 6c/6d 方案 B 标准定时工作流夹具对齐）与 `#1704`（Stage 6c 跨租户与多版本清理护栏及 `test_sim_stage6_plan_b_contract.py` 完整删除回归测试），⏳ 仅余目标环境原生 PG 全链路 SIM 实跑复核。
- [x] P3 · BUG-1226-04 · `TriggerOutboxRelay.deserializeOrGiveUp` 显式拦截反序列化 `null` 并带 `claimToken` 置 `GIVE_UP`，`TriggerOutboxRelayTest`（含同批有效消息正常投递）与 `TriggerOutboxClaimFenceMapperIntegrationTest`（JSONB `"null"` 置 `GIVE_UP` 后超时回收不再重领）通过。
- [x] P2 · BUG-1226-05 · `count-trigger-stage6c-storm-terminal.sql`、`count-trigger-stage6c-storm-success.sql`、`select-trigger-stage6c-status.sql` 与 `22-trigger-stage6c.sh` 已全部改为精确 `request_id = ANY(string_to_array(:'request_ids', ','))`，消除旁批提前结束等待风险。见[二次复核](../review/sim-batch-recheck-2026-12-26.md)。

### 前端代码与工程复核（2026-12-26，P1/P2 已落地，余 P3 客户端联验）

[阶段报告与验收条件](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-26-code-engineering-review.md) · 基线 `a6256c5be`。

- ~~P1 Q1/Q2~~：✅ 已完成（2026-12-26）——分片续传引入 v2 完整绑定快照与旧断点拒绝，PR 分片缓存补齐构建/可靠性真实输入并启用缺失路径 fail-closed 校验，补全临时仓库缓存失效单测。
- ~~P2 Q3/Q4~~：✅ 已完成（2026-12-26）——仅在 `transferring` 阶段开放暂停并抽离 `useManualFileUpload.ts`（`FileList.vue` 降至 ~880 行）；修正 `e2e/fixtures/runtime-progress/**/*.test.ts` 的 PR 分类与单测缓存。
- ~~P1 R1a / P2 R1b~~：✅ 已完成（2026-12-26）——`useManualFileUpload.ts` 在 `confirmFileArrival` 与 `fileApi.list` 前补齐 `isCurrentRun()` 与 `canMutateConfig` 守卫，`useChunkedFileUploadState.ts` 引入 `transferSequence` 隔离旧分片中止回调进度回写（`useManualFileUpload.test.ts` 7/7、定向 Vitest 92/92 通过）。
- R1 回读场景及 R2（2026-12-26 已通过）——`useManualFileUpload.ts` 引入 `tenantSessionEpoch`/`runFingerprint` 隔离在途切租户与 A→B→A 迟到响应，补齐确认前目标互斥锁与确认后 `canMutateConfig`/绑定快照复核（`useManualFileUpload.test.ts` 5/5 通过）。
- ~~P2 R3/R4~~：✅ 已完成（2026-12-26）——原分片缓存 3 项隔离/基线测试迁入 `scripts/tests/compute-pr-shard-hash.test.mjs` 并删除旧文件；`scripts/lib/gate-result.sh` 纳入 7 分片指纹与三类门禁分类（`verify-governance.sh` 165/165 脚本自测全绿）。
- P3 Q5（待客户端联验）：在桌面客户端 `batch-toolkit` 联验 OttoK 模板定位，核实目标版本能否接收并选中当前模板。

### 前端 1–10 治理、移动端复核、体验对标与 FE-UX09（✅ 2026-12-23 本机真实后端全量收口，剩余仅真机与目标环境）

> **闭环清账（2026-12-23）**：前端 `#535`–`#549` 已完成全部 1–10 工作树治理（桌面响应式 `R0–R5`、移动 `MR1–MR3`、数据响应式 `D0–D5`/`MD1–MD5`、公共抽取 `A0–A5`/`MA1–MA7`、交互可靠性 `H02/H13/H08–H10/H15/EX01`、视觉回归基线、无障碍动效 `EX02/K02/K04/K05`、组件展示入口、性能可观测性与发布兼容、本机个性化底座）、全部 10 项待决策项及首页图表范围拍板、长期规范与 Agent Skill 沉淀、FE-UX09 体验缺陷与 UI 精修（慢网骨架 `1px/2px`、顶栏面包屑与命中区 `≥24px`、移动复制热区 `32px`、暗色图表对比度与嵌套卡片降噪）。
> **本机真实后端（`127.0.0.1:18080` + PG/Valkey/Kafka）完整复核已通过**：R5 全部 119/119 入口 0 溢出/0 5xx/0 `pageerror`、同日时间线 7 节点 0 遮挡、A4/A5 78/78+3/3、桌面 6 页 + 移动 5 页双租户 `ta`↔`tb` 联验、EX01 80 组/379 项全集枚举、四角色隔离、P-02 窄屏英文 hover 0 溢出、P-06 慢网骨架 `1px/2px`、以及原 42 项剩余 18 项本机实页补验。详见前端 [2026-12-23 真实后端完整复核记录](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-23-real-backend-governance-verification.md) 与 [待决策清零清单](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-23-pending-verification-decisions-backend.md)。
> **仅剩外部环境/设备依赖**（转入第二节/1.2 节统一跟踪，不再在本地重复立项）：iOS Safari / Android Chrome 真机（`MUI-01`–`08`、`MR3`、物理软键盘、真实读屏、系统级缩放）、外部 AI Provider 429/超时与人工盲评、Staging 接入/Compose CD/Nginx 四角色代理与预发布升级回滚演练。

### 当前执行顺序（本机已清账，转目标环境）

**前端原 42 项（隐蔽缺陷 20 项 + 日期与编码 16 项 + 键盘交互 6 项）及 1–10 治理专项已全部完成代码合入与本机真实后端/Chromium 复核**，详见下方各表与 [2026-12-23 真实后端完整复核记录](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-23-real-backend-governance-verification.md)。后续推进按第二节「目标环境（Staging / Ops / DBA / 产品）联合验收」与第三节「隔离环境容量 A/B 与外部系统接入」执行。

| 阶段 | 责任方 | 执行范围 | 完成条件 |
| --- | --- | --- | --- |
| 1 集中整改 | 前后端开发、产品 | ✅ 已完成：首批 13 项已由前端 #527 与后端 #1640 合入，详见下表去向。 | 11 项实现与契约已合入并附定向验证；K06 已采纳实现；D08 已有真实 PostgreSQL 跨日回归结论。 |
| 2 联合验收 | 前后端开发、测试 | 按原编号核对 42 项，含首批回归和其余 29 项。同期执行[新版诊断与本地回归](#诊断与本地回归安排)、四角色权限及 O1–O6。 | 逐项记录环境、版本、样本、预期与实际结果。按决策暂缓、未执行、环境受限和失败分别记录，不计为通过。 |
| 3 二次整改 | 问题所属端 | 对联合验收失败项按根因归并，关联原编号及复现证据，修复后复跑失败场景和受影响链路。 | 逐项保存修复前后对照，剩余失败保留责任方和下一步。 |
| 4 最终回归 | 开发、测试、运维 | 固定修复后的双仓版本，回归核心业务、诊断、权限、跨租户及异常恢复，更新总表和专题证据。 | 核对原 42 项去向及新增问题。本地通过、目标环境待验、产品暂缓分开，已合入且验收完成的事项按第六节清账。 |

- 前端测试补项（单列于原 42 项之外）　#531 的四个详情返回用例在入口不可见时直接返回。补固定样本并区分缺数据跳过和入口失效，确保实际执行进入详情与返回列表的断言。

#### 首批 13 项去向

以下为初次合入记录。最新复核按下方单项状态跟踪，2 项补整改、1 项核对口径、4 项已有本机证据（H04、H07、V02、K06）、6 项待联验（H11、H16、H18、V01、K04、K05）。

| 原批次 | 编号 | 当前状态与验证入口 |
| --- | --- | --- |
| 先修 4 项 P1 | FE-H02、FE-H04、FE-H07、FE-H11 | ✅ 已合入（前端 #527；FE-H07 另含后端 #1640 服务端过滤），均有定向单测；待联合验收。 |
| 再修 5 项业务与契约 | FE-H13、FE-H16、FE-H18、FE-V01、FE-V02 | ✅ 已合入（前端 #527；FE-V02 后端 #1640 补 OpenAPI `instanceNo` 并重新生成类型）；待联合验收。 |
| 键盘交互 2 项 | FE-K04、FE-K05 | ✅ 已合入（前端 #527），定向单测通过；待实页与真实输入法验收。 |
| 产品决策 1 项 | FE-K06 | ✅ 已采纳并实现（前端 #527）：`keyboardActions` 统一动作声明、主题/语言命令面板入口与 Alt+T/L、单字符键及长按 Alt 偏好；待实页验收。 |
| 先验证 1 项 | FE-D08 | ✅ 后端 #1640 已将 Dashboard 日趋势/状态聚合/SLA/周期对比改为平台业务时区显式起止业务日并通过真实 PostgreSQL 跨日回归；前端趋势补日已落地；待实际跨日会话与图表/总数联验。 |

**目标环境另行排期。** 可同步预约 OPS-20261219-01 集群复核和 AI-REL-03 至少 15 分钟故障对照，保留拓扑、SLO、告警与回退证据。首页图表化范围已于 2026-12-23 拍板收口为现有「今日运行时刻轨道 + 7 日执行趋势 + SLA/文件概览卡」，本期不再新增首页图表。Staging、Workflow 剩余 12 项、Worker 恢复、数据库割接与灾备见第二节，容量 A/B、OIDC、托管云与发布证明见第三节。

2026-12-21 本地自动化与补充验收证据：前端 `npm run test:unit` 510 文件 / 2862 项通过，`typecheck`、`lint:check`、`check:i18n`、`gen:api:check`、`verify:governance`、`build`、`size` 通过；E2E smoke/导航 74/74 与 keyboard-flow/console-navigation 8/8 通过（测试漂移由前端 #531 修复）；文档站死链 1722→0、本地 Nginx 四角色/未登录矩阵通过（前端 #530）；后端 `QuotaResetPolicyTest`、`ConsoleDashboardQueryServiceTest`、`ConsoleOpsQueryServiceTest`、`DocsAccessPolicyTest`、`ConsoleAiKnowledgeBaseTest` 定向通过。补充：后端 `#1642` 修复 E2E 清理端点外键 500 并真机验证清理成功；前端 `#532` 修复全页面零告警巡检的 19 项 Vue 属性透传告警，复跑 34/34 通过；24 个复核关联测试文件 222 项通过；FE-D01–D05/D10/D14/D16、FE-H01/H03–H07/H13/H14、FE-K01/K03/K06 与 FE-V02 已在本机真实 PG/API/Chromium 下逐项留证，仍余 D06–D09/D11–D13/D15、H02/H08–H12/H15–H18、K02/K04/K05 待继续实页验收。详见 [本地验收记录](../verifications/local-frontend-docs-and-e2e-acceptance-2026-12-21.md)。以上不替代真实设备、外部 Provider、目标环境与人工签收。

<a id="业务可运营性专项"></a>

### 1.1 业务可运营性专项（双仓）

来源：[2026-12-19 审查报告](../audit/business-operability-review-2026-12-19.md)。后端 `#1628`/`#1629` 与前端 `#515`/`#516`/`#517` 已合入 `main`，剩余真库/页面联验与排空演练：

| 编号 | 端 | 优先级 | 当前状态 | 已合入代码与剩余关闭条件 |
|---|---|---|---|---|
| **OPS-20261219-01** | 双仓 | P0 | ✅ 本机真实 PG + Chromium 已联验（留目标集群复核） | 代码已合入（后端 `#1628`/`#1629` + 本轮修复 `BatchDayMapper.xml` 缺失 `wnr.tenant_id` 生产 SQL 缺陷，前端 `#516`/`#517`）；`ConsoleOpsSummaryOperabilityIntegrationTest`（真实 PG 17）与 `e2e/operability-o2-o6-cards.spec.ts`（`ROLE_TENANT_USER`/`ROLE_AUDITOR` 双角色 Chromium）均已通过，证据见 [2026-12-19 联验报告](../verifications/operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md)。剩余仅目标集群拓扑上线前复核。 |
| **OPS-20261219-02** | 双仓 | P1 | ✅ 本机真实 PG + 结算/A20 已联验（留目标集群复核） | 代码已合入；真实 PG 17 验证 O3 四样本告警隔离、O4 `result_version`（`EFFECTIVE`/`PENDING`/`SUPERSEDED`/无版本）精确聚合，`DispatchReceiptPollIntegrationTest`（3/3）与 `BatchDaySettleSchedulerTest` + `BatchDayFenceLockModeIntegrationTest`（22/22）全部通过，证据见 [2026-12-19 联验报告](../verifications/operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md)。剩余仅目标集群跨日上线前复核。 |
| **OPS-20261219-03** | 双仓 | P1 | ✅ 本机五组校准与双角色联验已通过（留目标拓扑与真人跨班演练） | O5 五组场景排空估算公式零偏差校准通过、前端依据标注已验；O6 确定性恢复指引与只读权限边界已验（见 [2026-12-19 联验报告](../verifications/operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md)）。剩余目标集群排空误差校准与真人跨班交接演练留档。 |

<a id="诊断-harness-交付顺序"></a>

### 1.2 Console AI 诊断、成本与前端降级（双仓）

来源：[AI 诊断 Harness 方案](console-ai-diagnostic-harness-2026-12-12.md) · [2026-12-16 真实模型评测](../verifications/console-ai-live-provider-eval-2026-12-16.md) · [前端 AI/用量/降级台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md)。H01–H11 与安全矩阵 `AI-SEC-01`–`11`、`AI-RAG-01`、`AI-REL-01`–`02` 均已仓内落地并通过本机真实模型 60 例黄金集复测（14/14 校验通过，P95 5.16s）；生产维持 `ranking-enabled=false`，剩余上线前签审与外部验收：

| 编号 | 端 | 优先级 | 当前状态 | 剩余关闭条件 |
|---|---|---|---|---|
| **AI-REL-03** | 后端 | P0 | ✅ 本机故障注入对照与回退演练已过（🔒 目标压测环境 15 分钟长稳复核） | 本机已完成并发超时/503 故障注入与紧急回退对照（`ConsoleAiDiagnosisFaultIsolationTest` 6/6，40 并发事实卡 100% 一致且 P95 < 2s、回退后 `MODEL_RANKED=0`，见 [2026-12-19 联验报告](../verifications/operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md)）；剩余在目标压测环境按 [runbook §6.1](../runbook/console-ai-diagnosis-harness.md) 执行 ≥15 分钟全链路 SLO 对照。 |
| **AI-H04** | 双仓 | P1 | ⏳ 待人工盲评 | 以真实脱敏值班工单完成人工盲评，决定是否放行 `ranking-enabled=true` 受控试点。 |
| **AI-RAG-02** | 后端 | P1 | 🔒 外部阻塞 | 纯文本与带工具调用轮次本地均已校准落入 `0.7..1.3`；剩余上线后与外部模型供应商真实账单最终对账。 |
| **AI-SEC-12** | 后端 | P1 | 🔒 外部阻塞 | 安全/法务/运维按 [runbook §6.2](../runbook/console-ai-diagnosis-harness.md) 签署供应商零留存、区域合规、出口白名单与密钥轮换清单。 |
| **FE-AI-2 / 3 / 4** | 前端 | P1 | 🔒 环境验收 | iOS Safari / Android Chrome 真机物理软键盘复核；真实外部 Provider 并发与线上主动 429 限流/超时抽验。 |
| **FE-USAGE-4 / FE-DEGRADE-2** | 双仓 | P1 | 🔒 环境验收 | 生产业务租户切换与 `console_usage_daily` 真实用量/版本维度对账；真机移动端及其他下游服务恢复验收。 |

### 诊断与本地回归安排

以下均为**第二阶段联合验收**的场景，第一阶段完成后执行。前端 #521、#524 的诊断与前端 #525、后端 #1637 的知识权限共用同一组运行版本。沿用 FE、OPS 和 AI 编号，不重复计数。

| 场景 | 验收范围 | 验收条件 |
| --- | --- | --- |
| 只读诊断 | 固定运行版本、角色与租户，选正常、失败、缺数据三组样本。先查运维诊断、Kafka Lag、Outbox、Worker、Trace，再从告警进入作业实例、工作流与恢复指引。 | 同一实例的租户、业务日、Trace 与证据一致。查询失败不能显示零积压。无在线 Worker 时区分有无在跑任务。核对知识引用、只读提示和恢复建议，不触发补救操作。 |
| 整改复验 | 对第一阶段已实施项做跨页面回归。用延迟响应、切租户、撤权、刚建连即断开及旧票据 403 复测诊断上下文。 | 旧目标不可提交，旧响应不覆盖新证据，重试有上限，跨页命中可达，弹层与表格不串操作。 |
| AI 与降级 | 核对作业、工作流、容量、服务端诊断卡和消化风险 AI 解读，联验 O5、O6 与 FE-D06。模拟关闭模型、超时、429、503，再恢复。 | 比对积压量、预计消化时间、截止余量与估算依据。失败仍显示可用事实和恢复指引，区分模型建议与事实，跨日时间正确，过期结果不回填。 |
| 隔离联验 | 核对 V401 迁移和测试租户，使用前端 `e2e/ai-live-diagnosis-h08-h11.spec.ts` 验配置差异、日报交接、反馈与审计。分别用平台管理员、平台审计员、租户管理员、租户用户核对知识检索及原文。 | 对照页面、API、快照编号、数据库及审计汇总，核对估算费用口径。只写独占样本，清理后回读。Outbox 清理、重发布及真实恢复另行安排，不随页面冒烟执行。 |
| 业务与交互 | 覆盖 O1–O6、真实 PostgreSQL 与 Excel、日期编码、缓存、审批、移动端、键盘和断网恢复。 | 核对页面对象、请求目标、后端处理、持久化与审计。对照业务日、时区及租户，保留样本和结果。 |

目标环境的真实模型账单、盲评、合规签署、Nginx 四角色、真机和 AI-REL-03 长稳按原条目独立签收。

### 文档站权限与分组复核（2026-12-21）

前端 #525、后端 #1637 已合入。前端 `docs/engineering/unified-documentation-site.md` 记录路径和权限。原入口重复拼接 /docs、分卷跳转及内部链接误判已修复。此前双产物构建、隔离检查和静态服务 10 项测试通过，Chromium 验证旧入口、指南到内部站、架构图、AI 指南与运维手册、分卷锚点及翻页。

- P1 本机 Nginx 四角色/未登录已联验（留目标环境复核）。使用真实 Nginx `auth_request` + 本机后端 + 最新双产物核对：未登录 `/docs/` 与 `/docs/internal/` 401；平台管理员/审计员公开指南与内部站页面、`internal-nav.json`、资源均 200，浏览器显示 8 分组平台入口；租户管理员/租户用户公开指南 200，内部站页面、资源与 `internal-nav.json` 均 403，浏览器不显示平台入口。另核对 AI 知识原文：平台两角色 200；租户两角色在 AI 未授权时先返回 403（授权后受分类过滤返回 404 的路径由 `ConsoleAiKnowledgeBaseTest` 与服务层覆盖）。本地 Vite 不校验身份，目标环境仍需复验代理 Cookie、导航清单与检索结果。
- P2 已合入（前端 #530）：内部站构建将指向仓库源码、脚本、e2e 或 `.docsignore` 排除资料的相对链接改写为 GitHub blob/tree 链接，已发布文档与静态资源保留站内链接；内部站 `dead-link` 标记由 1,722 降至 0，公开站保持 0，双产物体积与隔离门禁通过，文档测试 22 项通过。
- P2 已合入[分组与权限方案](docs-role-nav-grouping-plan-2026-12-21.md)。平台入口按授权结果显示，侧栏补齐角色矩阵与运维工具，AI 使用说明与内部技术、运维资料分开发布；本机真实后端浏览器已验证平台/租户入口可见性，目标环境导航与知识访问待复核。

<a id="前端键盘交互复核"></a>

### 前端 42 项复核（✅ 2026-12-23 本机全部清账，明细已归档）

- 原 42 项（隐蔽缺陷 `FE-H01`–`FE-H18`/`FE-V01`–`FE-V02` 20 项、日期与编码 `FE-D01`–`FE-D16` 16 项、键盘交互 `FE-K01`–`FE-K06` 6 项）均已合入 `main` 并完成本机真实 PG/API/Chromium 逐项复核，42 行完整验收明细已按第六节“闭环即清账”规则归档至 [`todo-master-fe-42-closure-2026-12-23.md`](../archive/plans/todo-master-fe-42-closure-2026-12-23.md)。
- 仅剩真机（iOS Safari / Android Chrome、物理输入法与多浏览器）、多账号切换与目标环境对账项，统一归入下方第二节排期签收，不再在本页重复展开。

---

## 二、发布前目标环境（Staging / Ops / DBA / 产品）联合验收

下一阶段联合签收沿用 `G01`–`G09` 与 [32 个场景组清单](full-scenario-acceptance-plan-2026-12-04.md)，总闸门见 [前后端联合上线验收清单](../runbook/go-live-readiness.md) 与 [前端上线准入清单](https://github.com/pinpols/batch-console/blob/main/docs/runbook/go-live-readiness-checklist.md)。

| 顺序 | 责任方 | 主题 | 当前状态 | 剩余关闭条件与权威原文 |
|---|---|---|---|---|
| **1** | 运维 · 双仓 | **Staging 接入与联合发布基线** | 🔒 外部阻塞 | [STG-01–06](staging-compose-cd-plan-2026-12-31.md)（目标环境 0/10），先核对镜像架构和预迁移差异。确认目标主机、配置与 GitHub Environment，固定配对前后端 SHA、不可变镜像 digest 与 release manifest，验收首个稳定回滚基线与故障阻断。见 [后端 Compose CD](../runbook/compose-cd-roadmap.md#8-待办) · [前端 Compose CD](https://github.com/pinpols/batch-console/blob/main/docs/runbook/compose-cd-roadmap.md#目标环境待验收) · [前端部署门禁 FE-REL-1231](https://github.com/pinpols/batch-console/blob/main/docs/engineering/production-deploy-gates-and-optimization-plan.md)。<a id="platform-evolution"></a>GitOps 接入状态归 `PLAT-GITOPS-1`（[GitOps 接入指南](../runbook/gitops-onboarding.md)）。 |
| **2** | 平台与应用 · 双仓 | **目标环境核心业务与 Workflow 验收** | 🔒 外部阻塞 | Workflow R01–R36 已验 24/36，剩余 12 项（EX-01/03/04 目标拓扑、容量、部署后观察）；三租户覆盖包 staging 执行；Workflow 活跃上限 W3 滚动发布；共享 Worker 回退三态验证；配置失效混版与跨账号旧标签/OIDC 验收。见 [staging 手册](../runbook/go-live-staging-execution.md) · [Workflow 矩阵](workflow-daily-integration-acceptance-matrix-2026-10-14.md) · [三租户覆盖包](tenant-coverage-packages-2026-11-03.md#harness-固化) · [活跃上限 W3](workflow-active-run-limit-console-plan-2026-11-28.md#3-交付与验收)。 |
| **3** | Worker 与运维 · 后端 | **Worker 恢复、可观测性与集群运维** | 🔒 外部阻塞 | 第 3 批恢复合同（真实 S3/云存储、多实例扫描、失租与断点恢复、外部接收端幂等与原请求身份）；集群 `WK-up-1/2/3`（真实 Pod drain / 驱逐接管 / force-offline）；<a id="事件与可用性监控目标环境验收2026-10-26"></a>`OBS-ENV-01–06`（Prometheus / OTLP / Alertmanager 真实收件与解除）；`RES-2/3/5/6`（多副本连接池预算与 Redis 故障回源告警）；取证包双 Pod 共享卷下载与混版发布器退出顺序。见 [Worker 恢复矩阵](worker-design-remediation-plan-2026-11-22.md#第-3-批恢复合同) · [架构整改状态](backend-architecture-remediation-2026-11-22.md#实施状态2026-11-22) · [容量治理](../runbook/production-capacity-governance.md)。 |
| **4** | DBA 与运维 · 后端 | **数据库迁移、受限角色割接与灾备演练** | 🔒 外部阻塞 | 目标库 V394 孤儿预检与 V396 大表锁等待演练；受限业务角色（Worker / Console / Trigger / Orchestrator）与 Flyway owner 分账号切换；PG 分区 owner 定时预建调度；ShedLock JDBC 切换演练（`V7-TEST-3`）；多节点 PG/Kafka/Redis HA 与真实 PITR 恢复（留存数据对账、RPO/RTO）。见 [数据库总方案](database-integrity-index-partition-remediation-2026-10-18.md) · [引用专项](database-reference-integrity-remediation-2026-10-18.md) · [高可用就绪](../runbook/ha-readiness.md)。 |
| **5** | 产品与前端 · 双仓 | **前端界面、交互、移动端与批量开户验收** | ⏳ 本机桌面与批量开户已验（留真机与目标环境） | <a id="前端-todo"></a><a id="批量账号开户bulk-user-provisioning"></a>① 桌面端时刻表重设计、列表空态、表单抽屉、诊断面板与 `JetBrains Mono` 字体 **2026-12-20 已本机实页复核通过**（2026-12-23 拍板收口为现有首页图表组合，本期不再新增首页图表）；② 移动端 `MUI-01`–`08` 真机复验；③ 桌面导航与筛选（前端 `#438`）及产品 IA 整改（`#394`/`#411`）目标环境发布验收；④ 批量账号开户（`bulk-user-provisioning`）**2026-12-20 已完成本机真实 PG+Redis 并发（1×200+1×409）、过期预览（404）、一次性初始密码（`argon2id`）与审计检索验收**（`ConsoleUserBatchProvisioningIntegrationTest` 3/3 + `e2e/user-batch-provisioning.spec.ts` 通过），剩余目标环境复核。原文细则见 [界面验收台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md) · [批量开户验收](https://github.com/pinpols/batch-console/blob/main/docs/backlog/bulk-user-provisioning.md) · [IA 整改方案](https://github.com/pinpols/batch-console/blob/main/docs/engineering/product-ia-remediation-plan-2026-11-06.md#进度)。 |

---

<a id="worker-生命周期与压测门禁2026-11-18"></a>
<a id="结构瓶颈需业务或容量决策"></a>

## 三、隔离环境容量 A/B 与外部系统按需接入

| 编号 / 主题 | 端 | 当前状态 | 下一步与触发条件 |
|---|---|---|---|
| **BF-20261120-01 / BF-20261122-01..03** · Workflow Launch 容量 A/B | 后端 | ⏳ 待同拓扑复测 | 2026-12-18 宿主 JAR P0/P1/P2 批次 1 已落地 `bizDate` 分区裁剪与重复键扫描降频（1,500 请求速率 12.66→17.21/s、根 launch 498.2→331.8 ms，见[实测报告](../verifications/launch-capacity-p0-p1-p2-2026-12-18.md)）。**下一步**：在 Docker `benchmark.yml` 固定 12 分区 / 6 consumer / 基数 100 同拓扑及目标多宿主环境复测，核对绑定写次数、p95 与 10 万级排空斜率；同时承接 `PERF-20261118` 容量观察。 |
| **Web 登录增强** | 双仓及 OttoK 兼容 | 密码、Passkey 与 TOTP 本地回归，待环境联验 | [统一设计与验收](console-auth-development-design-2026-12-26.md#delivery) · 优先验证 PostgreSQL 并发、真实认证器、多标签及会话撤销。 |
| **OIDC 企业单点登录** | 双仓 | 🔒 随启用范围 | 本地账号绑定已完成；真实企业 IdP 回跳、账号映射与生产启用见 [OIDC 方案](console-oidc-sso-integration-plan-2026-10-09.md) 与 [前端能力矩阵 G08](https://github.com/pinpols/batch-console/blob/main/docs/engineering/backend-capability-alignment-plan-2026-10-25.md#关闭矩阵)。 |
| **托管云基础设施切换（C6）** | 后端 | 🔒 随启用范围 | 端口收敛 B0–B3 与 C1–C5（S3/Kafka SASL-TLS/Redis 驱逐自检/PG 分区 owner 脚本）已落地；上托管云前按 [端口收敛方案 §12](infra-client-port-consolidation-2026-12-12.md#12-切换前检查清单) 完成目标环境验证（C4 Redis Cluster Bucket4j 仅在启用 Cluster 时实施）。 |
| **IPv6 Staging 与 SDK SLSA 证明** | 后端 | 🔒 随发布接入 | IPv6 见 [IPv6 渐进路线](ipv6-happy-eyeballs-rollout-2026-09-24.md)；npm 已启用 provenance，统一 GitHub SLSA 证明随正式 SDK 发布接入（[SDK 发布手册](../runbook/sdk-release.md#sdk-制品来源证明)）。 |
| **PEER-OBS-01..07 · 同行成熟调度系统故障模式防御关注点** | 后端 | 🟡 后续关注 | 对标 Airflow / Temporal / DolphinScheduler / Dagster / Prefect / XXL-JOB / PowerJob 沉淀的 7 项中长期后端深水坑（整点全局 advisory lock 压测、PG 高频 MVCC 表/索引膨胀与 autovacuum、五语言 SDK 混沌槽位与双写边界、大规模 `CATCH_UP` 补跑配额隔离、滚动混版与 SDK 版本漂移、超大回调 Payload 上限、DST 晚到文件边界），按放量与接入阶段触发立项。详见 [同行故障模式深度对标](../audit/peer-scheduler-failure-modes-benchmark-2026-12-24.md)。 |

---

## 四、低优先级微调（P3）

- [x] P3 · BE-CI-1228-01 · CI `actions/setup-java`（Temurin）开启 GPG 签名校验（`verify-signature: true`）：已合入 `main`（`#1687`），覆盖仓内全部 8 处调用（`.github/actions/setup-build-env/action.yml`、`.github/workflows/sonar-gate.yml`、`sdk-orchestrator-e2e.yml`、`sdk-contract-parity.yml` ×2、`sdk-release-validation.yml` ×3），仅在真实下载 JDK 时执行 GPG 校验且签名异常直接失败阻断，不开启 `force-download: true`（见下方第五节）。

> ✅ **2026-12-19 该批次已清零，新增键盘偏好见 [FE-K06](#前端键盘交互复核)**：前端表单 P3（`AlertRoutingPanel` `:columns="3"` 与 `MaintenanceSettings`/`InitialTenantSetup` 提示收口 `.field-hint`）、前端字体合规 P3（确认 `downloadSvg()` 零商业字库名且不引入多 MB 中文字库）、`V7-TEST-5`（`MinioObjectStoreContainer` 升级为 `Wait.forHttp("/minio/health/ready")` 并通过真实容器回归）均已关闭；`V6-DBA-P1-1/2` 索引观察窗口属生产负载驱动项，已归入下方第五节。

---

## 五、条件暂缓与明确不做（防重复立项速查）

- **P3 · DESIGN-0102 · 暂缓**（[证据与验证边界](../review/design-boundaries-2027-01-02.md)，最后核查：2027-01-02，每半年复审）：batch-worker-dispatch 在新增投递入口、身份类型或发现实例 ID 丢失时复核绑定与无实例路径；发布工程在修改远程发布参数时再统一 Compose 入口。

| 分类 | 事项 | 触发条件 / 决策理由 |
|---|---|---|
| 🟡 暂缓 | `V6-DBA-P1-1/2` 索引治理观察窗口（`IDX-03`–`08`） | `IDX-01`/`IDX-02` 已关闭；其余候选须基于真实生产 `pg_stat_user_indexes` 观察窗口与代表性负载 `EXPLAIN (ANALYZE, BUFFERS)` 驱动，不在空库盲目建删索引（[索引整改方案](database-index-review-remediation-2026-10-18.md)） |
| 🟡 暂缓 | 对外导出成品的开源中文字体（前端字体合规 P3） | P1 已清理商业字库名，`downloadSvg()` 仅含开源/通用无衬线栈；仅未来新增对外商用中文 PDF/宣传图需求时再按 `unicode-range` 评估 |
| 🟡 暂缓 | `ADR-024` 冷热分层、`ADR-027` 资源亲和、`ADR-022 v0.2` 7年影子表 + 对象锁、`LIC-2` SBOM 嵌入 artifact | 数据量/备份/异构集群/7年监管或客户 SBOM 要求明确触发后再立项 |
| 🟡 暂缓 | `BF-20261119-02` 控制面按租户分片（No-Go） | 单 PG CPU 持续 > 80% 或压缩 launch 事务后单租户仍不足 12 run/s 时重评（[分片评估](control-plane-sharding-assessment-2026-11-19.md)） |
| 🟡 暂缓 | `BE-AI-REV-4/6/7` & `FE-AI-REV-4/6`（AI 大文件拆分、历史诊断持久化、双语语料）、Phase 3 AI 直接写操作/HITL | 改动对应功能时顺手拆分；结构化诊断快照仅运行时返回；AI 维持只读排障副驾驶 |
| 🟡 暂缓 | 到达组确定性坏数据自动隔离终态（[ADR-046](../architecture/adr/ADR-046-file-bundle-aggregation.md)）、积压自适应并发（`BF-20261118-04`） | 生产重复出现对应运行证据后再评审 |
| ❌ 不做 | `ADR-033` Quartz → Wheel 时间轮替换 | 旧提案已撤销，继续使用 Quartz |
| ❌ 不做 | AI 数据库配置中台（`BE-AI-REV-3`/`FE-AI-REV-7`）、技能审计 UI（`BE-AI-REV-9`/`FE-AI-REV-8`）、移动端完整 AI 历史分享（`FE-AI-REV-5`）、外部 AI Provider 接入无密钥 CI | 2026-12-12 决策锁定：内部控制台内置只读助手不做 SaaS 配置中台，CI 不伪造外部 Provider 验证 |
| ❌ 不做 | CI `actions/setup-java` 开启 `force-download: true` | 2026-12-28 决策锁定：每轮强制重下 JDK 会拉长 CI 时长并将可用性硬绑定 Adoptium API，仅复检 GitHub 官方 runner 预置缓存不划算；只加 `verify-signature: true`（见 `BE-CI-1228-01`） |

---

## 六、维护与收口规则

1. **单一真源**：新增前后端任何未闭环待办，统一登记到本页一～四节；专题方案、验收矩阵与前端 `docs/backlog/` 只维护详细用例、操作步骤和证据原文，不再另建独立排期总表。
2. **闭环即清账**：事项完成且合入 `main` 后直接从本页移出，必要时将阶段记录归档至 `docs/archive/plans/`，保持本页一屏可读。
3. **验证分层**：严格区分「仓内代码与单测」「本机真实容器/浏览器」「目标环境（Staging / 生产 / 真机 / 外部 Provider）」，不以本地通过替代目标环境签收。
