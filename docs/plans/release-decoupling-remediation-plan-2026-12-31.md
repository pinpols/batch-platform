# 生产发布解耦、前置门禁与独立发版整改方案

2026-12-31 · BE-REL-1231 · 仓内核心实现、门禁与单测已完成（待 Staging/生产演练与剩余外部晋级编排收口）。基线为后端 `fd0472806`（`main`）。适用范围涵盖 `batch-platform`（控制面、五类 Worker、Helm Chart、Compose 发布脚本、平台库与业务库变更、Kafka、RustFS 对象存储、可观测规则）、配对前端 `batch-console` 与五语言 SDK。关联权威入口：[`docs/runbook/releasing.md`](../runbook/releasing.md)、[`docs/runbook/compose-cd-roadmap.md`](../runbook/compose-cd-roadmap.md)、[`scripts/deploy/README.md`](../../scripts/deploy/README.md)、[`helm/batch-platform/README.md`](../../helm/batch-platform/README.md)、[`docs/plans/flyway-baseline-consolidation-plan-2026-12-31.md`](flyway-baseline-consolidation-plan-2026-12-31.md)。

---

## 一、背景与源码现状核查

对照当前源码、Helm 模板、部署脚本与 GitHub Actions 工作流的核查事实如下：

1. **生产部署前尚缺自动化晋级准入与统一 Pre-Flight 硬门禁**：
   - 现有 [`.github/workflows/compose-cd.yml`](../../.github/workflows/compose-cd.yml) 仅覆盖构建不可变 Release Bundle 与 **Staging** 部署；生产环境尚无自动校验「同 Digest Staging 验收通过证据、最近有效备份/PITR 连续性、数据库失败迁移/长事务/锁等待水位、回滚基线可拉取性」的统一 Pre-Flight 阻断入口。
2. **Flyway 仍随业务应用启动自动执行，且现有 `flyway-validate` 存在三处解耦盲区**：
   - `batch-orchestrator` 与 `batch-trigger` 的 `application.yml` 均默认 `spring.flyway.enabled: true`（且开启 `baseline-on-migrate: true`）。
   - **盲区 ①（Bean 互斥）**：Spring Boot 在 `SPRING_FLYWAY_ENABLED=false` 时不会创建 `Flyway` Bean，直接关闭会导致 [`FlywayStartupChecker.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/health/FlywayStartupChecker.java) 因找不到 `Flyway` Bean 无法校验。
   - **盲区 ②（非 fail-fast 且覆盖不全）**：[`BatchStartupSelfCheck.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/health/BatchStartupSelfCheck.java) 在 `ApplicationReadyEvent` 阶段（Quartz 与 Kafka 消费者已启动后）仅打印 `log.error` 而不终止进程，且 `batch-trigger` 当前默认 `flyway-validate: false`。
   - **盲区 ③（凭据泄露与权限缺口）**：[`helm/batch-platform/templates/secret.yaml`](../../helm/batch-platform/templates/secret.yaml) 与 [`_helpers.tpl`](../../helm/batch-platform/templates/_helpers.tpl) 的 `batch-platform.envFrom` 将含 DDL owner 密码的共享 Secret 挂载至全部 Pod；同时 [`scripts/db/platform-control-plane-roles.sql`](../../scripts/db/platform-control-plane-roles.sql) 尚未向控制面最小权限角色授予 `SELECT ON batch.flyway_schema_history`，剥离 owner 凭据后运行时无法读取迁移历史表。
3. **Compose 发布脚本局部细节需收口**：
   - [`scripts/deploy/compose-release.sh`](../../scripts/deploy/compose-release.sh) 已支持 `migrate` 子命令、`BATCH_RELEASE_PRE_MIGRATE=1`（`lock_timeout=5s` / `statement_timeout=60s`）及 `BATCH_RELEASE_ROLLOUT_ORDER=control-first|worker-first`，但在 `production` 环境下 `BATCH_RELEASE_PRE_MIGRATE` 默认仍为 `0`，且 `CONSOLE_SERVICES=(console-api frontend)` 在同一波次并发启动，未严格保证 `console-api` 全健康后再切换 `frontend`。
4. **双库边界、Kafka/对象存储初始化与双密钥轮换能力不均衡**：
   - 业务库 `batch_business`（`biz.*`，权威源 [`scripts/db/business/create_biz_tables.sql`](../../scripts/db/business/create_biz_tables.sql) 与 `rls-phase-a-strict.sql`）不走 Flyway，缺少与平台库并列的生产 Pre-Deploy 变更与分区预建门禁定义；
   - 对象加密 KMS（[`BatchKmsProperties.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/BatchKmsProperties.java)）已支持多 `keyRef` 并存，但 [`BatchSecurityProperties.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/BatchSecurityProperties.java) 的 `internalSecret` 与 [`ConsoleSecurityProperties.java`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/config/ConsoleSecurityProperties.java) 的 `jwtSecret` 当前仍为单密钥字符串，尚未实现双密钥重叠校验。

---

## 二、生产部署前双层硬门禁体系（Pre-Production Gates）

任何生产变更在触碰基础设施、数据库或容器前，必须依次通过以下**两层零副作用硬门禁**（任一检查失败立即 `fail-closed` 中止，禁止带病进入 Pre-Deploy 写操作）：

### 2.1 Stage 0：制品溯源与晋级准入门禁（CI / Release Promotion Gate）

| 门禁项 | 校验工具 / 证据源 | 放行红线（Fail-Closed） |
|---|---|---|
| **双仓版本与质量全门禁** | `check-version-alignment.sh`、前端 `npm run check:version`、双仓 `full-ci-gate` | 前后端版本号严格一致；源码 SHA 均可达 `main`；`squawk`、`validate-flyway-schema.sh`、`oasdiff`、安全扫描（Trivy / Gitleaks / CodeQL / SpotBugs）与五语言 SDK 实时契约全绿 |
| **不可变 Manifest 完整性** | [`scripts/deploy/release_manifest.py`](../../scripts/deploy/release_manifest.py) `validate` | 9 个运行时服务（`orchestrator` / `trigger` / `console-api` / 5 类 `worker-*` / `frontend`）全部锁定 `@sha256:` 镜像摘要（严禁可变 tag），镜像摘要在仓库可验证且无高危阻断漏洞 |
| **同 Digest Staging 晋级证据** | Staging 部署审计记录与联合验收清单 | **同一 `releaseId` 及完全相同的镜像 digest 集合**已在 Staging 通过升级、Ingress/OIDC/SSE 跨边界验收、新旧混跑（旧 Worker + 新 Orchestrator）及回滚验证；严禁 Staging 验收后重打镜像直发生产 |
| **变更窗口与人工审批** | 受保护 `production` Environment 审批 + 业务日历窗口核查 | 完成职责分离审批，且当前时刻避开核心租户日切（Cutoff）与批末结算（`BatchDaySettle`）保护窗口 |

### 2.2 Stage 1：目标环境现场只读预检门禁（Target Pre-Flight Gate）

| 门禁项 | 校验动作（纯只读） | 阻断条件 |
|---|---|---|
| **生产配置渲染与安全红线** | `compose-release.sh` 最终渲染 JSON 校验 / `helm template` + `check-production-overlay-safety.py` | 出现非生产 profile、弱密钥/默认占位符、`BATCH_SECURITY_BYPASS_MODE=true`、缺少登录加密 PEM、`baseline-on-migrate=true`、业务 Pod 残留 owner 凭据或目标宿主拉取镜像失败 |
| **备份与 PITR 就绪预检** | 核验 [`scripts/db/backup/pg-backup.sh`](../../scripts/db/backup/pg-backup.sh) 最近成功快照与 WAL 归档状态 | 平台库或业务库缺少有效最新备份点、或 WAL 连续归档异常时，**硬性禁止执行任何生产 DDL 迁移** |
| **数据库健康与迁移水位预检** | [`scripts/ops/inspect-db.sh`](../../scripts/ops/inspect-db.sh) + 迁移前只读 SQL 探针 | `flyway_schema_history` 存在 `success=false` 记录、已应用历史 checksum 漂移、存在阻塞长事务/锁等待、主从复制延迟或连接水位超阈值、或新唯一约束前置脏数据行数 `> 0` |
| **在途流量、排空与回滚基线预检** | 检查 Outbox 积压、Kafka Lag、`orchestrator` 排空探测及 `previous/stable` 清单 | `COORDINATED`/`MAINTENANCE` 模式下排空端点不可达，或上一稳定版 Manifest / 旧镜像 digest 缺失导致无法兜底回滚 |

---

## 三、独立发版资产边界总表

**统一判定原则**：凡具备「**带持久化状态 / 不可瞬时回滚 / 权限高于业务进程 / 生命周期不由业务功能迭代决定**」任一特征的资产，均应独立发版或作为独立 Pre-Deploy 阶段执行；常规应用发版只做**无状态容器镜像分波次滚动替换**。

| 序号 | 资产类别 | 仓库对应位置 | 独立发版方式 | 兼容性与安全约束 |
|---|---|---|---|---|
| 1 | **平台库（`batch_platform`）迁移与角色授权** | [`db/migration/`](../../db/migration/)、[`platform-control-plane-roles.sql`](../../scripts/db/platform-control-plane-roles.sql)、[`platform-worker-roles.sql`](../../scripts/db/platform-worker-roles.sql) 及专项角色脚本 | 同一 Release 内的 **Pre-Deploy 独立 Migration Job**（先迁库 + 角色授权，再滚动业务 Pod） | 强制 `lock_timeout=5s` / `statement_timeout=60s` 与 `baseline-on-migrate=false`；坚持 Expand & Contract 前向兼容；业务 Pod 剥离 owner Secret，启动前以 `validate-only`（含 `pending == 0`）fail-fast 校验 |
| 2 | **业务库（`batch_business` / `biz.*`）结构、RLS 与分区** | [`scripts/db/business/create_biz_tables.sql`](../../scripts/db/business/create_biz_tables.sql)、[`rls-phase-a-strict.sql`](../../scripts/db/business/rls-phase-a-strict.sql)、[`add-future-process-staging-partitions.sql`](../../scripts/db/business/add-future-process-staging-partitions.sql) | **独立业务库变更流程 / 定时预建分区运维 Job**（非 Flyway 托管） | 强制 `FORCE ROW LEVEL SECURITY`（由 `check-biz-table-tenant-rls.py` 与运行时 `RlsStartupFailFastCheck` 双重守护）；未来分区由独立特权定时任务提前预建，业务 Worker 不持建表/建分区 DDL 权限 |
| 3 | **Kafka Topic / 分区 / 副本 / ACL** | [`scripts/data/init-kafka-topics.sh`](../../scripts/data/init-kafka-topics.sh)、[`deploy/ha/`](../../deploy/ha/) | **Pre-Deploy 独立 Job 或 Strimzi `KafkaTopic` CRD / GitOps** | 生产 Broker 关闭 `auto.create.topics.enable`；校验副本因子 `>= 3` 与 `min.insync.replicas >= 2`；消息协议只增可选字段，涉及新消息消费契约时**消费者先于生产者上线** |
| 4 | **对象存储 Bucket 与策略** | RustFS / S3 初始化脚本、[`deploy/ha/`](../../deploy/ha/) `40-oss-rustfs.yaml` | **独立 IaC / Pre-Deploy 初始化** | 桶创建、加密、保留与生命周期策略独立管理；业务 Pod 仅持目标桶对象最小读写权限，无建桶/删桶/改策略权限 |
| 5 | **多语言 Worker SDK** | `sdk/{java,go,python,typescript,rust}`、[`.github/workflows/sdk-release-validation.yml`](../../.github/workflows/sdk-release-validation.yml) | **独立 SemVer 发包**（不与后端镜像强绑同步升级） | 靠 [`orchestrator-internal.openapi.yaml`](../api/orchestrator-internal.openapi.yaml) 向后兼容、`oasdiff` 契约门禁与五语言实时传输 E2E 门禁解耦 |
| 6 | **基础设施大版本与 HA 拓扑** | PG 19 / Valkey 9.2 / Kafka 4.4 / RustFS 1.1.0、[`deploy/ha/`](../../deploy/ha/)、`docker-compose.*.yml` | **独立基建变更窗口**（绝不夹带在业务迭代发版中） | 先在隔离/Staging 完成升级、故障切换与回滚演练（如 `BE-INFRA-1230`、`BE-S3-1230`） |
| 7 | **凭据、证书与密钥轮换** | DB 角色密码、TLS 证书、S3 AK/SK、KMS `keys`、`internal-secret`、JWT 密钥、登录 RSA 密钥对 | **独立密钥管理与双密钥重叠轮换** | KMS 已支持多 `keyRef` 并存；`internal-secret` 与 `jwt-secret` 在批次三补齐双密钥校验重叠期（先发双钥校验 → 切新钥签发 → 吊销旧钥） |
| 8 | **大表回填与历史归档** | 批量补数 SQL、历史分区归档/清理脚本 | **低峰期独立一次性运维 Job / 批任务** | **严禁写入 Flyway 迁移脚本**（避免长事务锁表与启动超时）；须分批限流、幂等可断点续跑 |
| 9 | **可观测规则与 Collector 配置** | [`prometheusrule.yaml`](../../helm/batch-platform/templates/prometheusrule.yaml)、[`otel-collector.yaml`](../../helm/batch-platform/templates/otel-collector.yaml)、[`deploy/docker/observability/`](../../deploy/docker/observability/) | **独立配置发布 / GitOps reload** | 调整告警阈值、看板或 OTel Collector 管道不触发业务应用 Pod / 容器重启 |

---

## 四、推荐生产发布标准流水线

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":28,"rankSpacing":40},"sequence":{"mirrorActors":false}}}%%
flowchart TB
  subgraph GATE["准入与现场只读门禁（Fail-Closed）"]
    direction LR
    G0(["0. 晋级准入门禁<br/>同 Digest Staging 证据 / 审批"]):::entry --> G1["1. 现场 Pre-Flight 预检<br/>配置红线 / 备份就绪 / DB 锁与历史 / 回滚基线"]:::control
  end

  subgraph PRE["独立前置变更阶段（有状态 / 高权限）"]
    direction LR
    P1{{"2. 前置基建变更<br/>Kafka Topic / Bucket / 业务库预检"}}:::mq --> P2[("3. 独立 DB Migration Job<br/>Flyway + lock_timeout + 角色最小授权")]:::store
  end

  subgraph ROLL["无状态应用分波次滚动阶段（最小权限 / Validate-Only）"]
    direction LR
    R1["4a. 控制面与 Worker 按契约顺序滚动<br/>control-first 或 worker-first（消费者先行）"]:::control --> R2["4b. worker-atomic 独立波次灰度<br/>独立网络策略与租户 SQL 隔离边界"]:::worker
    R2 --> R3["5. console-api 就绪后切换前端<br/>batch-console 静态资源灰度与真实冒烟"]:::entry
  end

  G1 -->|"全部通过"| P1
  P2 -->|"迁移与授权成功"| R1

  classDef entry fill:#6366f11f,stroke:#6366f1,stroke-width:1.5px
  classDef control fill:#0284c71f,stroke:#0284c7,stroke-width:1.5px
  classDef mq fill:#d977061f,stroke:#d97706,stroke-width:1.5px
  classDef worker fill:#0596691f,stroke:#059669,stroke-width:1.5px
  classDef store fill:#7c3aed1f,stroke:#7c3aed,stroke-width:1.5px
```

> **滚动顺序决策规则**：
> - **常规控制面内部逻辑或向后兼容 Console API 扩展**：采用 `control-first`（`orchestrator` / `trigger` → 常规文件/投递 Worker `import`/`export`/`process`/`dispatch` → `worker-atomic` → `console-api` → `frontend`）。
> - **涉及 Orchestrator → Worker 新 Kafka 消息字段/指令扩展**：采用 `worker-first`（先滚动 Worker 消费端识别新契约，再滚动 `orchestrator` / `trigger` 生产端，最后 `console-api` → `frontend`），严格兑现「消费者先于生产者上线」。

---

## 五、分阶段整改实施计划

### 批次一（P1）：部署前 Pre-Flight 硬门禁与数据库迁移彻底解耦

1. **解决 `validate-only` 启动期 fail-fast 自检与最小权限闭环**：
   - 在 `batch-common` 引入 `batch.flyway.mode: migrate | validate-only`（默认开发/测试 `migrate`，生产部署显式 `validate-only`）：`validate-only` 下不调用 `flyway.migrate()`，但在 Quartz / Kafka Listener / Outbox 调度器启动**之前**同步执行只读 `flyway.validate()` 与 **`flyway.info().pending().length == 0`（零未应用迁移）** 校验，失败立即抛异常退出进程（`fail-fast`），而非在 `ApplicationReadyEvent` 仅打错误日志。
   - 同步为 `batch-orchestrator` 与 `batch-trigger` 开启生产 `validate-only` 阻断自检，并在生产配置层强制 `spring.flyway.baseline-on-migrate: false`。
   - 更新 [`scripts/db/platform-control-plane-roles.sql`](../../scripts/db/platform-control-plane-roles.sql) 与 [`scripts/db/platform-control-plane-grants.json`](../../scripts/db/platform-control-plane-grants.json)，授予控制面运行时角色 `SELECT ON batch.flyway_schema_history`（仅只读查询，无任何写/DDL 权限）。
2. **Helm 新增独立 Migration Job 并从共享 `envFrom` 彻底剥离 owner 凭据**：
   - 新增 `helm/batch-platform/templates/db-migrate-job.yaml`（`helm.sh/hook: pre-install,pre-upgrade`、`hook-weight: "-10"`、`hook-delete-policy: before-hook-creation`），注入 `lock_timeout=5s`、`statement_timeout=60s`、`baseline-on-migrate=false`，迁移成功后串联执行 `platform-control-plane-roles.sql`、`platform-worker-roles.sql` 及专项角色授权校验。
   - `values.yaml` 新增 `dbMigration.mode: hook-job | in-app`（`values-prod.yaml` 固定 `hook-job`）与独立 `dbMigration.ownerCredentialsSecretName`：将 DDL owner 账号从全 Pod `envFrom` 共享的 `batch-platform-secret` 中移出，**仅挂载至 `db-migrate-job`**；`hook-job` 模式下若任一业务组件未配置独立最小权限 `platformDb.credentialsSecretName`，`helm template` 直接 `fail` 阻断。
3. **Compose 生产预检门禁、强制预迁移与前后端波次拆分**：
   - 扩展 [`scripts/deploy/compose-release.sh`](../../scripts/deploy/compose-release.sh)：新增/收口 `preflight` 检查（串联配置安全红线、`inspect-db.sh` 失败迁移与锁等待只读检查、备份时间戳核验标记与回滚清单校验）；
   - 当目标环境为 `production` 时，默认强制 `BATCH_RELEASE_PRE_MIGRATE=1`（独立一次性迁移容器成功后业务容器以 `validate-only` 启动）；
   - 将原 `CONSOLE_SERVICES=(console-api frontend)` 拆为两步：**先滚动 `console-api` 并通过健康校验，最后切换 `frontend`**。
4. **三层静态门禁与单测保护**：
   - 扩展 `check-production-overlay-safety.py`、`test_compose_release.py` 与 Helm 模板渲染测试，断言生产配置下业务容器零 owner 凭据、启用 `validate-only` + `baseline-on-migrate=false`、Migration Job 具备超时保护，且 `console-api` 先于 `frontend` 滚动。

### 批次二（P1）：Kafka Topic、RustFS Bucket 与业务库（`biz.*`）独立前置治理

1. **Kafka Topic 声明式 / Pre-Deploy 收口**：
   - 为 K8s / Strimzi 补齐声明式 `KafkaTopic` 清单或 `pre-install,pre-upgrade` Topic 初始化校验 Job，复用 [`scripts/data/init-kafka-topics.sh`](../../scripts/data/init-kafka-topics.sh) 权威清单（继续由 `validate-kafka-topics.sh` 守护与 `BatchTopics.java` 一致性）。
   - 生产基线校验 Broker `auto.create.topics.enable=false`、副本因子 `>= 3`、`min.insync.replicas >= 2`。
2. **RustFS 对象存储 Bucket 独立初始化与最小权限校验**：
   - 桶创建、加密、保留与生命周期策略统一归口独立 `oss-init` / IaC；校验业务 Pod S3 凭据仅含目标桶对象读写权限。
3. **业务库 `batch_business` 独立前置变更与分区扩建门禁**：
   - 固化业务库结构/RLS 变更独立 Pre-Deploy 执行入口与只读预检（串联 `check-process-staging-partition-privileges.sql` 与未来分区窗口检查），确保业务 Worker 运行时零 DDL 权限。

### 批次三（P2）：双密钥平滑轮换、大表回填门禁、晋级工作流与可观测独立发布

1. **`internal-secret` 与 `jwt-secret` 双密钥重叠校验改造**：
   - 在 `BatchSecurityProperties` 与 `ConsoleSecurityProperties` / `ConsoleJwtService` 中新增可选 `previous-internal-secrets` 与 `previous-jwt-secrets` 只读验签列表（签发始终用主密钥，验签接受主密钥 + 过渡期旧密钥），使所有内部与会话密钥均具备零停机独立轮换能力，并补齐轮换 Runbook。
2. **大表回填禁入 Flyway 规范与审查门禁**：
   - 固化存量大表批量回填/历史归档必须走独立低峰分批幂等运维任务，并在迁移审查清单与 PR 门禁中拦截无界全表 `UPDATE`/`DELETE`。
3. **生产晋级准入工作流与可观测配置独立发布**：
   - 基于 `compose-cd.yml` 产出物补齐受保护 `production` 晋级工作流（自动核验 Stage 0 同 Digest Staging 验收证据后方可触发部署）；将 `PrometheusRule` / `otel-collector` 拆为独立配置开关或 GitOps 发布单元，做到改告警/采集不重启业务 Pod。

---

## 六、回滚、异常阻断与跨方案协同约束

1. **前置门禁或 Migration Job 失败零影响阻断**：Stage 0、Stage 1 Pre-Flight 或 Stage 3 Migration Job 任一环节失败，立即中止发布，不触碰正在运行的业务 Pod，线上流量零中断。
2. **数据库只进不退（Expand & Contract）**：增量迁移必须向后兼容当前在线旧版应用；应用滚动阶段异常时只将容器镜像切回 `previous/stable` Manifest 的不可变 digest，不执行破坏性降库。若迁移已产生新增可选列/新表，旧版代码安全忽略。
3. **与 `BE-DB-1231`（Flyway 基线重整）的先后顺序**：建议先在未投产阶段完成 [`BE-DB-1231`](flyway-baseline-consolidation-plan-2026-12-31.md)（将 406 个历史脚本收口为 `V1`–`V12` 并完成 4 项表结构瘦身），再实施本方案批次一将 `V1`–`V12` 及后续增量迁移的执行权彻底收归独立 Migration Job。

---

## 七、分层验收标准

| 批次 | 静态与单元测试验证 | 本地容器演练验证 | Staging / 生产准入验收 |
|---|---|---|---|
| **批次一（Pre-Flight + DB 解耦）** | `helm template` 负向/正向渲染单测 + `test_compose_release.py` + `BatchStartupSelfCheck` 单测（断言业务容器无 owner Secret、`validate-only` 在 `pending > 0` 时启动前直接抛错退出、`console-api` 先于 `frontend`） | 本地 Compose 执行 `preflight` → `migrate` → 最小权限角色启动 `orchestrator`/`trigger`（`validate-only`）：① 正常迁库+授权后启动通过；② 模拟存在未应用 `V13` 时进程在 Quartz/Kafka 启动前 fail-fast 退出 | Staging K8s 执行含增量迁移的 `helm upgrade`：Pre-Upgrade Job 自动迁库并刷新控制面/Worker 角色权限，多副本 Pod 滚动无迁移锁争抢，回退应用镜像无需降库 |
| **批次二（Kafka / OSS / 业务库）** | `validate-kafka-topics.sh`、`check-biz-table-tenant-rls.py`、K8s/Compose 清单权限与副本参数静态检查 | 本地关闭 `auto.create.topics.enable` 并使用受限 S3/业务库角色启动全栈，验证独立前置初始化后全链路作业正常收发 | Staging 验证 Topic 扩容、Bucket 策略与业务库未来分区预建独立执行成功，业务 Pod 越权建桶/建 Topic/建表均被拒绝 |
| **批次三（双密钥 / 晋级门禁 / 可观测）** | `BatchSecurityProperties` 与 `ConsoleJwtService` 双密钥重叠验签单测、晋级工作流 `actionlint` 及文档门禁 | 本地演练 `internal-secret` 与 `jwt-secret`「双钥并存 → 切主钥 → 去旧钥」全程零 401/403 中断；验证篡改未验 Staging digest 被晋级脚本拒绝 | Staging/准生产完成一次完整 Stage 0 → Stage 1 → 分波次灰度 → 独立告警规则热更新与独立密钥轮换演练 |
