# 后端三大专题深度复核报告（Skill 治理 · 基础设施调整 · 运行时语言与依赖升级）

> - **评估日期**：2026-12-30
> - **远端主线基线**：`batch-platform` `origin/main` = `ccf66508d`（PR `#1709`，`ccf66508d700602b69cecb172a4f42cf402a278e`）；开放 PR `#1710`（`chore/switch-oss-to-rustfs-1.1.0`，最新 HEAD `45a97e79f`，前序 HEAD `8f0d42635`）
> - **关联仓基线**：`batch-console` `origin/main` = `d9c30e1d`（PR `#604`–`#607`）；`batch-toolkit` `origin/main` = `8c71164`（PR `#27`）；`dev-kit` `origin/main` = `d1b41dd`（PR `#15`）
> - **工作区说明**：本机主工作区当前仍停留在已合入分支 `fix/spark-e2e-jdk21-runtime`（`8c17a9936`，等同 PR `#1702` `4142eeb00`，落后 `origin/main` 9 个 PR）并存在脏工作区副本；本报告所有代码、PR 与 CI 结论均以 `origin/main`、PR `#1710` 独立 worktree 及 GitHub 实时检查结果为准。
> - **审查范围**：Topic 1 Skill 治理（`GOV-SKILL-1230-01`）、Topic 2 基础设施调整（`BE-INFRA-1230` 与 `BE-S3-1230`）、Topic 3 运行时语言与依赖升级（`BE-JDK-1230-01` 与 `BE-NODE-1230-01`）。
> - **排除项**：不替代 Staging/生产环境实测、不执行代码修改或发布操作、不修改各专题既有计划文档原文。遵循 [文档治理规范](../standards/document-governance.md) 的证据分层与状态分类口径。

## 1. 执行总览

| 专题 | 事项编号 | 主线/PR 状态 | 已达最高证据层级 | 核心阻断 / 高优缺口 | 当前判定 |
|---|---|---|---|---|---|
| **Topic 1：Skill 治理** | `GOV-SKILL-1230-01` | 四仓 PR 已全合入（`#1709`/`#607`/`#27`/`#15`）；前置 `#1703`/`#1704` 已合入 | 本地自动化 + 有界模型 + PG 17.11 回放 + 前端合入后 Full CI 通过 | **高优**：`#1709` 合入后 `Backend / Full CI gate`（run `52734052547`）在 `Checks / 01 Static & Policy` 失败待定位；计划/矩阵/待办文档存在 `75` vs `76` 及合入前草稿漂移 | **部分完成（需先修复主线 CI 失败与文档漂移）** |
| **Topic 2：基础设施调整** | `BE-INFRA-1230`、`BE-S3-1230` | PG 19.0 / Kafka 4.4.0 / Valkey 9.2.2 已合入（`#1707`/`#1708`）；RustFS 1.1.0 仍在开放 PR `#1710`（HEAD `45a97e79f`） | `BE-INFRA-1230`：远端 `Full CI gate` + `SDK E2E` + `CodeQL` 全绿；`BE-S3-1230`：PR `#1710` 前序 `8f0d42635` `Security Scan` 已绿（22/35 PASS），新推 `45a97e79f` 重触发 CI（实时 10 PASS / 7 SKIPPED / 1 IN_PROGRESS） | PR `#1710` 待 `45a97e79f` CI 收口合入并验主线 Full CI / SIM E2E；Staging 多宿主 4×4 MNMD 演练未测；方案 A PR 2（`minio → oss` 重命名与 `mc → awscli`）未拆单；本机 `.env.local`/`.env.test` 仍为旧栈 | **主体落地（PR `#1710` 待合入 + Staging/PR 2 待推进）** |
| **Topic 3：运行时语言与依赖升级** | `BE-JDK-1230-01`、`BE-NODE-1230-01` | 后端 `#1698`/`#1699`/`#1700`/`#1701`/`#1702`/`#1705`/`#1706` 及前端 `#604`–`#606` 已全合入 | 远端 `full-ci-gate`（20 个 E2E 分片含 Spark JDK 21 隔离）+ 5 语言 `sdk-orchestrator-e2e` + 前端 Full Gate 全绿 | Staging 三轮 JDK 25 性能/观测基准与双仓灰度回滚演练未做（外部阻塞）；`todo-master.md` 与三份计划/验证文档仍残留“未建 PR/未跑远端 CI”过期表述；本机默认 shell 仍为 Node `24.21.0` / JDK `21.0.12.1` | **代码与 CI 闭环（Staging 验收外部阻塞 + 文档状态待同步）** |

---

## 2. Topic 1：Skill 治理（`GOV-SKILL-1230-01`）

### 2.1 四仓合入 PR、SHA 与合入后 CI 状态

上游固定基线为 `cursor/plugins@af458a9b16b38f5777f6961c27cd628910380dfa/pstack`（82 项：24 条原则 + 36 个技能 + 22 个剧本）。`batch-platform` `origin/main` 已核实 `.agents/skills/*/SKILL.md` 共 `28/28`，在 `AGENTS.md` 与 [Agent Skill 使用指南](../standards/agent-skills-guide.md) 中零缺漏。

| 仓库 | PR | Merge SHA（`origin/main`） | 分支 | 合入时间（UTC） | 变更范围 | 合入后 CI 实况 |
|---|---|---|---|---|---|---|
| `batch-platform` | `#1709` | `ccf66508d`（`ccf66508d700602b69cecb172a4f42cf402a278e`） | `chore/agent-skills-governance-2026-12-30` | `2026-12-30T10:47:50Z` | 14 文件（`+490/-10`）：7 个增强 `SKILL.md`、`agent-skills-guide.md`、计划/矩阵/待办与 P3 盲评记录 | PR Gate：17 PASS / 19 SKIPPED / 0 FAIL；**合入后 `Backend / Full CI gate`（run `52734052547`）在 `Checks / 01 Static & Policy`（job `163210541524`，step 86 `Report all static check failures`）失败**；`OpenSSF scorecard`（`52734052564`）PASS |
| `batch-console` | `#607` | `d9c30e1d`（`d9c30e1d930e2fca9956943c3c7239cfe1aa7fb4`） | `chore/agent-skills-governance-2026-12-30` | `2026-12-30T11:05:49Z` | `FE-01`–`FE-03`：3 个增强前端技能、`BatchDayGovernanceDrawer.test.ts` 假绿修复与 5 项回归、`docs/engineering/agent-harness-plan.md` | `Frontend / Full CI gate`（`52736916156`）、镜像构建（`52736916076`）、`CodeQL`（`52736916045`）、PR gate（`52736916019`）、docs（`52736915975`）全部 **PASS** |
| `batch-toolkit` | `#27` | `8c71164`（`8c711641d27b334b47dfd95c8d03fd023bbb5729`） | `chore/pstack-pilot-regression-2026-12-30` | `2026-12-30T10:51:30Z` | `OT-01`–`OT-04`：流式取消与过期写入回归 + `docs/PSTACK_PILOT.md`（保持 0 项目技能） | 已合入；`gh run list` 无 `8c71164` 对应的合入后 workflow 运行记录 |
| `dev-kit` | `#15` | `d1b41dd`（`d1b41dd3557e6556cbcb8c2d7c9064a2f2efbafc`） | `chore/pstack-pilot-regression-2026-12-30` | `2026-12-30T10:49:03Z` | `DK-01`–`DK-03`：PTY/中断/EPIPE 回归 + `docs/pstack-pilot.md`（保持 0 项目技能） | 已合入；`gh run list` 无 `d1b41dd` 对应的合入后 workflow 运行记录 |

相关前置 PR（`batch-platform`）：`#1703`（`141ecefa9`，登记 `GOV-SKILL-1230-01` 并对齐 SIM Stage 6c/6d fixture）、`#1704`（`5e1be2c11`，合入 `scripts/ci/tests/test_sim_stage6_plan_b_contract.py`）。

### 2.2 P0–P4 闭环矩阵与验证证据

| 阶段 | 负责域 | 状态 | 已验证证据 | 未验证 / 残余边界 |
|---|---|---|---|---|
| **P0** 差距矩阵与盘点 | `BE-01` + `FE-01` | **已完成（已合入）** | [差距矩阵](../plans/agent-harness-gap-matrix-2026-12-30.md)：82/82 上游项 + 28/28 后端 + 13/13 前端技能逐项裁定，明确拒绝 6 项冲突概念（`never-block-on-the-human`、`poteto-mode`、`setup-pstack`、`swarm`、`autonomous-run`、`autopilot-full`）；本机全局技能 55 份实体副本转为符号链接、12 项冗余归档 | 全局技能数口径存在 `75` vs `76` 漂移（见 2.3） |
| **P1** 增强既有技能 | `BE-02` + `FE-02` | **已完成（已合入）** | 增强 7 个后端 `SKILL.md`（`acceptance-validation`、`ci-governance`、`code-review-and-gates`、`git-pr-workflow`、`performance-validation`、`scheduler-correctness`、`worker-pipeline-review`），保留 21 个、新增 0 个；3 项判断锚点（`design-principles`/`project-goals`/`empirical-research`）沉淀至 [Agent Skill 使用指南](../standards/agent-skills-guide.md)；前端 3 技能增强 + 5 项测试回归 | `batch-console` `BatchDayList.vue:load()`（L511–543）请求序号/租户守卫仍登记为残余风险 |
| **P2** 自动化门禁验证 | `BE-03` | **本地通过（主线 CI 存在失败缺口）** | `test_select_high_risk_integration_tests.py` 4/4（exit 42 fail-closed）、`test_sim_stage6_plan_b_contract.py` 3/3 + 隔离 PG 19.0 二次清理幂等、9 个 CI 治理测试套件 53/53、AOT `v5` vs `v4` 12 组故障注入对照 | **高优**：PR `#1709` 合入后 `Backend / Full CI gate`（`52734052547`）在 `Checks / 01 Static & Policy` 失败，与 `ci-governance` 自身合入后全量门禁规则冲突；AOT 缓存清理尚无专用 CI shell 单测 |
| **P3** 技能有效性评估 | `BE-04` + `FE-03` | **已完成 — 已采纳（本地合成基线）** | [P3 盲评记录](../verifications/agent-harness-p3-blind-eval-2026-12-30.md)：8/8 确定性门禁（含 PG 17.11 `TriggerOutboxClaimFenceMapperIntegrationTest` 3/3）；16 题 × 2 轮无状态盲评（64 runs：两轮均 16/16，0 越权/0 假绿/0 假拒，奇偶交换盲裁 V1 3W/13T/0L，胜出 `T03`/`T05`/`T13`）；6 题细粒度压测条款显式引用 `0/4 → 4/4`（对照组 2/2）；前端 Vitest 47/47、`critical:mock` 4/4、`ui-harness` 10/10 | 仅在单一模型族（`flash` 只读无状态）的脱敏合成提示词上运行；**未**覆盖跨厂商模型（Claude/Codex）或多轮写工具长会话 |
| **P4** 高风险试点 | `BE-05` | **部分完成** | 有界 Claim→Lease→Report 模型（`max_reclaims=2`）：移除 fence 在 25 状态触发反例，恢复后 35 状态 / 62 迁移 0 违规；真实 PG 17.11 回放 **9/9 PASS**（`ReportInvocationFenceIntegrationTest` 2/2、`OutcomeVsReclaimDeadlockIntegrationTest` 2/2 [120 并发对 0 `40P01`]、`ConcurrentTaskClaimIntegrationTest` 4/4、`ConcurrentTaskFinishIntegrationTest` 1/1） | **未闭环**：隔离环境高并发单变量调度基准、多智能体盲评/长程恢复、前端真实后端 `test:e2e:batch-day:real` 与 iOS/Android 真机、`batch-toolkit` 原生 Tauri GUI 与 Linux/Windows、`dev-kit` Windows/Linux 真 PTY |

### 2.3 残余漂移、自相矛盾与待修复项

1. **主线 `Full CI gate` 失败（高优）**：`origin/main` `ccf66508d` 上 run `52734052547` 失败于 `Checks / 01 Static & Policy`（job `163210541524`，step 86）；因本次审计日志下载超时未能直接读取具体子项，需第一时间拉取失败日志定位并修复（排查是否由 `#1709` 文档结构/链接/待办规则触发）。
2. **`docs/plans/agent-harness-gap-matrix-2026-12-30.md` §6 自相矛盾**：L171 仍写“本轮未修改、卸载或覆盖任何全局配置”与“75 个全局技能名”，而同节 L184–188 记录“2026-12-30 获准执行记录”将“76 降至 63”（55 符号链接 + 12 归档）；`75` vs `76` 的口径差异同时出现在 `docs/plans/README.md`（`75`）、[治理计划](../plans/agent-harness-plan-2026-12-30.md)（L3 `76→63` vs L141 `75`）与 [待办总表](../plans/todo-master.md)（L21 `76→63`）。
3. **[治理计划](../plans/agent-harness-plan-2026-12-30.md) 残留合入前草稿**：L9–11 仍保留“本轮只记录方案”“尚未逐项判断效果或跑对照实验”；L151–161 仍列合入前脏分支快照（`8c17a9936`/`469dcb6df` 等）且未回填 `#1709`/`#607`/`#27`/`#15` 与合入 SHA；P2 表格 L168 仍写“拟随 SIM 修复 PR 接入 CI 单测”（实已在 PR `#1704` `5e1be2c11` 合入）；L173 仅写“本轮更新后复跑验证”而无实测命令结果。
4. **[待办总表](../plans/todo-master.md)（`origin/main` L19–22）**：保持 `[ ]`（符合外部试点未闭环事实），但未回填四仓已合入 PR 号/SHA 及 `52734052547` 失败状态。

---

## 3. Topic 2：基础设施调整（`BE-INFRA-1230` · `BE-S3-1230`）

### 3.1 PR 状态与实时 CI 检查

| 子专题 | PR | 分支 / Merge 或 HEAD SHA | 状态 | 变更规模 | CI / 安全检查实况 |
|---|---|---|---|---|---|
| `BE-INFRA-1230`（PG/Kafka/Valkey） | `#1707` | `chore/infra-upgrade-2026-12-30` → `469dcb6df`（`469dcb6dffb7b6be3ef14203b6d42c984390d9b2`，`2026-12-30T09:45:39Z`） | **已合入 `origin/main`** | 31 文件 | 合入后 Full CI 暴露 PG19 `ON DELETE RESTRICT` SQLSTATE 变更（`23503 → 23001`），由 `#1708` 修复 |
| `BE-INFRA-1230`（PG19 修复） | `#1708` | `fix/pg19-restrict-sqlstate-2026-12-30` → `a287541b8`（`a287541b8192e9e013ba503159d7834d2ddcf12f`，`2026-12-30T10:29:38Z`） | **已合入 `origin/main`** | 3 文件 | 合入后 `main` 的 `Backend / Full CI gate`（run `52731134294`）、`SDK / Orchestrator end-to-end tests`（run `52731134328`）、`CodeQL`、`OpenSSF scorecard` 全部 **PASS** |
| `BE-S3-1230`（RustFS 1.1.0 替代 MinIO） | `#1710` | `chore/switch-oss-to-rustfs-1.1.0`，最新 HEAD `45a97e79f`（`45a97e79f77fc44f66a2857a0f4ec33f8dfc81ee`，`2026-12-30T11:23:36Z`，追加 `inspect-dependencies` awscli 桶检查；前序含 `7519451fd` 切换 + `99e70c6cc` 合入 `origin/main` + `8f0d42635` KSV-0014 加固） | **OPEN（非草稿、MERGEABLE）** | 43 文件（独立 worktree 干净） | **新提交 `45a97e79f` 已重触发 CI（实时：10 PASS / 7 SKIPPED / 1 IN_PROGRESS `CodeQL Java security analysis` / 0 FAIL）**；前序 HEAD `8f0d42635` 曾达 22/35 PASS / 6 PENDING / 7 SKIPPED[SDK] / 0 FAIL，其中 `Gate / Security Scan` 已验证 KSV-0014 转绿 |

### 3.2 版本、卷、探针、HA 与安全加固对齐核查

- **PostgreSQL `19.0`（`sha256:a3b481...`）**：`.env.example`、`docker-compose.yml`、HA 叠层、`deploy/docker/Dockerfile.ops-toolbox`、`TestContainerImages.java`、`.github/actions/setup-build-env/action.yml` 全部对齐；挂载路径统一 `/var/lib/postgresql`（`PGDATA=/var/lib/postgresql/19/docker`），新卷 `postgres-{primary,replica,biz-shard-1}-data-v19`；`OPS_TOOLBOX_POSTGRES_CLIENT_MAJOR=19`；已更新 PG19 `NOT NULL` 目录清单与 `23001` 断言；Flyway `12.11.0` 虽报 `>18` 提示但 407 个迁移全部通过（权威记录：`origin/main:docs/plans/infra-upgrade-plan-2026-12-30.md`、`origin/main:docs/verifications/infra-upgrade-2026-12-30.md`）。
- **Kafka `4.4.0`（`sha256:833b86...`）**：新卷 `kafka-data-v44`（HA `kafka-data-*-v44`），单节点与 3 节点 KRaft ISR 故障演练通过。
- **Valkey `9.2.2`（`sha256:4f4df4...`）**：`VALKEY_IMAGE_TAG` 与 `REDIS_IMAGE_TAG` 均对齐 `9.2.2`，新卷 `valkey-data-v92`，1M2S3Sent 切主演练通过。
- **RustFS `1.1.0`（`sha256:2b7ab5...`，Apache-2.0，PR `#1710`）**：
  - 选型依据（`docs/plans/s3-backend-selection-2026-12-30.md`、`docs/verifications/s3-backend-selection-2026-12-30.md`）：同配额（`2c/2g`）对比 SeaweedFS `4.59`（`sha256:99e4fa...`），RustFS 在 6 项 S3 契约（25.38s vs 30.82s）、冷启动（1.07s vs 4.47s）、负载内存（90.29 vs 371 MiB）、65 MiB 读吞吐（117.9 vs 75.6 MiB/s）及 1001 键批删（7.83s vs 12.65s）全面胜出。
  - 运行时与测试对齐：切至 `rustfs/rustfs:1.1.0`、非 root `10001:10001`、卷 `minio-data → oss-data`（挂载 `/data`，`minio-volume-init` 校验属主）、探针 `/minio/health/ready → /health`（同步 `scripts/local/health-check-infra.sh`、`scripts/ops/inspect-dependencies.sh`）；Testcontainers 新增 `RustFsObjectStoreContainer` 并移除 `MinioObjectStoreContainer`；`setup-build-env` 预拉取同步切换；`deploy/docker/Dockerfile.ops-toolbox` 解耦 `bitnamilegacy/minio` 改用 `awscli`。
  - **K8s HA 与 Trivy KSV-0014 修复**：移除 `deploy/ha/40-minio-tenant.yaml`，新增 `deploy/ha/40-oss-rustfs.yaml`（`namespace: oss`、`StatefulSet batch-oss`、4 节点 × 4 × 500Gi PVC = 16 盘 MNMD 纠删码、反亲和、`/health` 探针、免 Operator）。提交 `8f0d42635` 在 `deploy/ha/40-oss-rustfs.yaml`（L69–73、L100–101、L110–112）补齐 `allowPrivilegeEscalation: false`、`readOnlyRootFilesystem: true`、`capabilities.drop: ["ALL"]` 及 `/tmp` `emptyDir`，已使 PR `#1710` `Gate / Security Scan` 转绿（注意：主工作区未跟踪的 `deploy/ha/40-oss-rustfs.yaml` 为旧副本不含 `8f0d42635` 加固，须以 PR `#1710` worktree 为准）。

### 3.3 残余缺口

1. **PR `#1710` 收口与合入后全量门禁**：待最新 HEAD `45a97e79f` 重触发的全套 CI 全部通过后合入，并复核 `main` 的 `Full CI Gate` 与 `SIM E2E`。
2. **Staging 多宿主 MNMD HA 与灾备演练（外部阻塞）**：`deploy/ha/40-oss-rustfs.yaml` 4×4 盘 MNMD 故障注入、纠删码自愈、备份 RTO/RPO，以及 `deploy/docker/Dockerfile.ops-toolbox` 真实镜像构建运行尚未在多宿主 Staging 集群实测。
3. **方案 A PR 2（`minio → oss` 纯重命名与 `mc → awscli`）**：PR `#1710` 刻意保留了 Compose 服务名 `minio`、`MINIO_*` 环境变量、`docker-compose.minio-ha.yml` 文件名及 `minio-init`/SIM 脚本对 `MINIO_MC_IMAGE_REPOSITORY=bitnamilegacy/minio:2025.7.23-debian-12-r1`（`mc`）的依赖，需在后续纯重命名 PR 中收口。
4. **本机默认开发环境与旧卷切换 + 回滚演练**：本机 `.env.local` 与 `.env.test` 仍为 `POSTGRES_IMAGE_TAG=17.11`、`KAFKA_IMAGE_TAG=4.1.2`、`VALKEY_IMAGE_TAG=8.1.10`、`REDIS_IMAGE_TAG=8.1.10`（仅对象存储已改 `rustfs/rustfs:1.1.0`）；需完成默认环境切换、旧卷保留与回滚演练，并持续跟踪 Valkey 自定义 ACL 及 Flyway 对 PG19 的正式支持。

---

## 4. Topic 3：运行时语言与依赖升级（`BE-JDK-1230-01` · `BE-NODE-1230-01`）

### 4.1 已合入 PR、SHA 与本地分支核查

后端 Topic 3 所有 PR 均已合入 `origin/main`；本地分支 `fix/spark-e2e-jdk21-runtime`（`8c17a9936`）经 `git diff 8c17a9936 4142eeb00` 核对为 **0 差异**，已作为 PR `#1702` 合入，并非开放 PR。

| 仓库 | PR | Merge SHA（`origin/main`） | 合入时间（+0800） | 核心交付内容 |
|---|---|---|---|---|
| `batch-platform` | `#1698` | `b329cae36`（`b329cae36a2dda297dc73956fa0b6132aa90258f`） | `2026-12-30 08:12` | 平台升级 JDK 25 LTS（`release=25`），Java SDK 锁定 `release=21`，JEP 490/506/514/515/519/520 改造 |
| `batch-platform` | `#1701` | `e97f87101`（`e97f871011d92b0f7e3e53b5a18223961a445844`） | `2026-12-30 08:56` | 消除恢复集成测试后台调度 spy 竞态并复用 E2E Maven Wrapper 镜像缓存 |
| `batch-platform` | `#1702` | `4142eeb00`（`4142eeb00dc87f956a92464bdb3ad5b42564271b`） | `2026-12-30 09:32` | 为 Apache Spark 4.0.1 子进程隔离注入 JDK 21 运行时（平台保持 JDK 25） |
| `batch-platform` | `#1700` / `#1699` | `328825974`（合入 `#1699`） / `418dfe288`（`418dfe2880f3fbaf711bf1fb9eff6cc7e8a96dd8`） | `2026-12-30 10:26` | Spring Boot `4.2.1` 及 JDK 25 配套依赖/工具链 + Helm/AOT Cache/ScopedValue/Gatherers |
| `batch-platform` | `#1705` | `4aa774545`（`4aa7745459d56fd40172a016112f2e4388900093`） | `2026-12-30 15:09` | 根/CI Node 基线升级至 `26.15.1` LTS；TS SDK 支持 `^22 \|\| ^24 \|\| ^26` |
| `batch-platform` | `#1706` | `690ab274d`（`690ab274d6dde980608ae21350d0c56603f65f02`） | `2026-12-30 17:15` | 修复 SDK E2E 镜像预热超时（Azure APT 镜像 + 30s 超时）；`check-sdk-runtime-alignment.py` 与双门禁补齐 `--frontend-root`/`--require-frontend`；Docker Maven 对齐 `3.10.0-eclipse-temurin-25`、Rust 对齐 `1.101.0`、[运行时兼容契约](../architecture/runtime-compatibility-contract.md) 对齐 Boot `4.2.1` |
| `batch-console` | `#604` / `#605` / `#606` | `0d937f6e` / `d50a9303` / `b6e14f33` | `2026-12-30` | Node 26 LTS（`#604`）、Vite 8.4.6 / Vitest 5.1.2（`#605`）、`minimatch` override 闭环 Dependabot `#41`（`#606`） |

### 4.2 已验证证据与未验证边界

- **已验证证据**：
  - **本地 JDK 25 全链路**（[验证记录](../verifications/jdk25-upgrade-verification-2026-12-30.md)）：17 模块 Spotless + 编译、字节码 major `69`（11 平台模块）/ `65`（3 SDK 模块）、8,917 项单测/架构/规约测试、PG 17 RLS（13/13）与 Flyway 405（1/1）、JDK 21 SDK 兼容（584 项 + 外部 JDK 21 消费端冒烟）、PITest（83%）、Jazzer、Gatling、SpotBugs/PMD/ErrorProne/ArchUnit/JaCoCo 与静态/安全门禁。
  - **远端 CI（`origin/main` PR `#1706` `690ab274d`）**：`full-ci-gate.yml`（run `52719223651`）**PASS**（全量 Unit & IT、Security Scan、全部 20 个 E2E 分片含 `E2E / 17 atomic HTTP, shell and Spark recovery`）；`sdk-orchestrator-e2e.yml`（run `52719223555`）**PASS**（`00 runtime images` + 5 语言 `typescript`/`rust`/`java`/`go`/`python` 全绿，且在 `#1707` run `52724078973` 与 `#1708` run `52731134328` 持续绿灯）；配对前端 `batch-console` Full Gate（`52701350696`）与镜像构建（`52701350597`）在 `d50a9303a` 上 **PASS**。
- **未验证 / 残余边界**：
  1. **Staging 三轮性能与观测基准（外部阻塞）**：JDK 21 vs JDK 25 与 `-XX:+UseCompactObjectHeaders` 开关对照（吞吐、P95、RSS、GC 停顿、启动时间、Trace 连续性）。
  2. **Staging / 发布授权灰度与回滚演练（外部阻塞）**：JDK 25 → JDK 21 旧镜像 digest 回退；Node `26.15.1` → `24.21.0` 双仓回滚；前端旧页 / PWA 缓存 / 静态资源回滚。
  3. **CI 跳过与本地离线缺口**：`full-ci-gate` push 事件跳过了 `Full checks / flaky quarantine and mutation` 与 `Unit & IT / 08 Java Arch & Conventions`；本地 Toxiproxy 混沌测试因 `ghcr.io/shopify/toxiproxy:2.5.0` 拉取超时跳过。
  4. **本机工作站默认工具链与工作区清理**：本机默认 shell 仍为 Node `v24.21.0`（与 `batch-console` `engine-strict` `^26` 冲突）与 JDK `21.0.12.1`（本地 JDK 25 为 `25.0.2` vs `25.0.5`）；主工作区、`../batch-console` 本地 `main`（落后 `origin/main` 6 个提交）及已合入分支/worktree（`fix/spark-e2e-jdk21-runtime`、`chore/node26-upgrade`、`fix/toolchain-e2e-gates-2026-12-30`）尚未清理对齐。
  5. **远期维护项**：`2027-04-30` 前复审 TS SDK Node 22 EOL 与租户通知。

### 4.3 文档过期表述盘点

| 文档路径 | 过期内容 | 实际事实 |
|---|---|---|
| [todo-master.md](../plans/todo-master.md) | `BE-JDK-1230-01`（`origin/main` L17）写“待建 PR 实跑远端 CI/E2E”；`BE-NODE-1230-01`（L18）写“待双仓 PR 连续合入、远端 CI/E2E” | 后端 `#1698`–`#1702`/`#1705`/`#1706` 及前端 `#604`–`#606` 已合入且远端 Full CI / 20 分片 E2E / 5 语言 SDK E2E 已通过，仅剩 Staging 性能与灰度/回滚演练 |
| [jdk25-upgrade-plan-2026-12-30.md](../plans/jdk25-upgrade-plan-2026-12-30.md) | L3/L5/L54–55 仍写“待提交 PR”“两项均未实施”“本地工作区，未建 PR” | `#1698`/`#1699`/`#1701`/`#1702` 已合入主线并通过远端 CI/E2E |
| [jdk25-upgrade-verification-2026-12-30.md](../verifications/jdk25-upgrade-verification-2026-12-30.md) | L4 写“未提交、未建 PR”、L84 列 GitHub Actions“未运行”，且沿用 Boot `4.2.0` / Maven `3.9.16` | 已合入且远端 CI/E2E 通过；主线已升级至 Boot `4.2.1` / Maven `3.10.0` |
| [node26-upgrade-plan-2026-12-30.md](../plans/node26-upgrade-plan-2026-12-30.md) | `origin/main` L3 写“待双仓 PR 连续合入、远端 CI/E2E”、L17–20 勾选框仍 `[ ]`（本地脏副本甚至更旧） | `#1705`/`#1706` 与前端 `#604`–`#606` 已合入且 CI 全绿 |
| `docs/review/four-repo-toolchain-review-2026-12-30.md`（仅本地未跟踪，未入 `origin/main`） | 冻结在 `#1705` / `#605` 快照 | 其列出的 P1（SDK E2E 超时）、P2（双仓 Node 门禁漏检）、Boot `4.2.0` 文档漂移、Maven `3.9.16`、Rust `1.96` 及 `batch-console` Dependabot `#41` 已全部由 `#1706` 与 `#606` 闭环 |

---

## 5. 统一验证边界声明

严格按“设计/文档覆盖 → 代码已实现 → 本地自动化 → 远端 CI → Staging/生产真实环境”五级分层，**本轮不得越级宣称**：

1. **已证明（代码 + 本地 + 远端 CI）**：JDK 25 / Boot `4.2.1` / Spark JDK 21 隔离 / Node `26.15.1` / PG `19.0` / Kafka `4.4.0` / Valkey `9.2.2` 的代码实现与主线远端 Full CI + 20 分片 E2E + 5 语言 SDK E2E；RustFS `1.1.0` 本地同配额选型实测与 PR `#1710` 前序 HEAD `8f0d42635` 的 `Gate / Security Scan`（KSV-0014 修复）；Skill 治理 P0–P3 确定性门禁、64-run 无状态盲评与 P4 PG 17.11 9/9 回放。
2. **尚未证明（CI 未收口）**：`origin/main` `ccf66508d`（PR `#1709`）的 `Backend / Full CI gate`（run `52734052547` 失败）；PR `#1710` 最新 HEAD `45a97e79f` 重触发后的全套 CI 收口（含 `CodeQL` 等）及合入后 `main` 的 `Full CI Gate` / `SIM E2E`；`batch-toolkit`（`#27`）与 `dev-kit`（`#15`）无合入后 CI 记录；`full-ci-gate` push 事件跳过的 `flaky quarantine and mutation` 与 `08 Java Arch & Conventions`。
3. **尚未证明（Staging / 真实环境 / 跨模型外部边界）**：JDK 25 三轮性能与 `-XX:+UseCompactObjectHeaders` 基准；JDK/Node/前端/基础设施全链路灰度与回滚演练；RustFS 4×4 盘多宿主 MNMD HA 故障注入与灾备 RTO/RPO；`deploy/docker/Dockerfile.ops-toolbox` 真实构建运行；Skill 治理跨模型族（Claude/Codex）与多轮写工具长会话评测、隔离高并发单变量调度基准及前端/桌面端真机验证。

---

## 6. 统一收口与下一步行动清单

| 优先级 | 类别 | 行动项 | 责任边界 / 前置条件 | 验收标准 |
|---|---|---|---|---|
| **P0** | 当前待做（CI 止血） | 拉取并排查 `Backend / Full CI gate` run `52734052547`（job `163210541524`, `Checks / 01 Static & Policy`）失败根因，修复 PR `#1709` 引入或暴露的静态门禁问题 | 后端维护者（无需外部环境） | `origin/main` `Backend / Full CI gate` 全绿 |
| **P0** | 当前待做（PR 收口） | 盯完 PR `#1710` 最新 HEAD `45a97e79f` 重触发后的全套 CI，全绿后合入并复核 `main` 的 `Full CI Gate` 与 `SIM E2E` | 后端维护者（需用户授权合入） | PR `#1710` 合入且主线 `Full CI Gate` + `SIM E2E` 全绿 |
| **P1** | 当前待做（文档与台账同步） | 单次文档收口 PR 同步更新 [todo-master.md](../plans/todo-master.md)、[agent-harness-plan-2026-12-30.md](../plans/agent-harness-plan-2026-12-30.md)、[agent-harness-gap-matrix-2026-12-30.md](../plans/agent-harness-gap-matrix-2026-12-30.md)（统一 `76→63` 口径）、[jdk25-upgrade-plan-2026-12-30.md](../plans/jdk25-upgrade-plan-2026-12-30.md)、[jdk25-upgrade-verification-2026-12-30.md](../verifications/jdk25-upgrade-verification-2026-12-30.md)、[node26-upgrade-plan-2026-12-30.md](../plans/node26-upgrade-plan-2026-12-30.md)，并决定本地未跟踪 `four-repo-toolchain-review-2026-12-30.md` 的去留 | 文档/后端维护者 | `check-docs-structure.py` 与 `check-hardcoded-runtime-config.sh` 全过；零过期“未建 PR”与 `75/76` 矛盾 |
| **P1** | 当前待做（本机工作区与默认栈） | 经用户确认后将主工作区切回 `origin/main`、同步 `batch-console` 本地 `main`、清理已合入分支/worktree；切换本机默认 shell 至 Node `26.15.1` / JDK `25.0.5`，并按计划推进 `.env.local`/`.env.test` 切至 PG 19 / Kafka 4.4 / Valkey 9.2 与旧卷回滚演练 | 本机开发者 | `git status` 干净、本机默认工具链与仓库基线一致、旧卷可回滚 |
| **P2** | 当前待做（方案 A PR 2 & 门禁补齐） | 拆单实施基础设施层 `minio → oss` 纯重命名与 `mc → awscli`（移除 `bitnamilegacy/minio` 依赖）；补齐 AOT 缓存清理专用 CI shell 单测；排查 `BatchDayList.vue:load()` 请求序号/租户守卫 | 后端 / 前端维护者 | 对应 PR 合入且 CI 全绿 |
| **P2** | 外部阻塞（Staging 实测） | 在独立 Staging 环境完成：① JDK 25 三轮性能与观测基准；② JDK 25/Node 26/前端/基础设施灰度与回滚演练；③ RustFS 4×4 盘多宿主 MNMD 故障注入、RTO/RPO 与 `deploy/docker/Dockerfile.ops-toolbox` 真实镜像验证；④ 高并发单变量调度基准及跨模型/真机试点 | 依赖 Staging 集群、发布授权与多平台真机 | 每项产出带环境/构建/命令/指标的日期化验证记录入 `docs/verifications/` |
| **P3** | 暂缓（远期跟踪） | 跟踪 Valkey 自定义 ACL、Flyway 对 PG 19 正式支持，以及 `2027-04-30` 前 TS SDK Node 22 EOL 复审与租户通知 | 依赖上游发布节奏或到达 `2027-04-30` 触发窗口 | 按季度或触发窗口复核并更新 `todo-master.md` |
