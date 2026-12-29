# 后端全系统深度审查报告（2026-12-29）

## 一、范围、基线与审查方法

### 1.1 时间与代码基线

- **审查日期**：`2026-12-29`
- **工作区分支与提交**：`fix/job-versioning-snapshot-refactor-and-gates` @ `f40fd2a4c9fea1d80849a82f374d8d104cf55776`（对应 `origin/main` @ `3dff3b1b3f5a049087f755976a19dc80749d15ba`，PR `#1693` 合入点）
- **既有工作区未提交文件（保持原样未触碰）**：
  - `batch-console-api/src/test/java/io/github/pinpols/batch/console/domain/job/application/ConsoleCompensationCommandQueryServiceTest.java`
  - `docs/changelog.d/security-log-injection-compensation-query-2026-12-28.md`
  - `docs/verifications/security-alert-remediation-2026-12-28.md`
- **本轮边界**：后端单仓只读深度审查与留档（不修改业务/测试/脚本代码，不执行 Git 提交与部署操作）；配对前端仓库 `batch-console` 与桌面端 `batch-toolkit` 不在本轮审查范围内。

### 1.2 覆盖域与资产分母

本轮按六个正交审查域全覆盖后端仓库（生产 Java `3,365` 文件、测试 Java `1,783` 文件、Mapper XML `227` 文件、Flyway 迁移 `V1`–`V406` 共 `406` 文件、多语言 SDK `5` 套、自动化脚本 `119` Shell + Python 守卫套件、GitHub Actions `26` 工作流）：

| 审查域 | 模块 / 目录范围 | 重点核查机制 | 状态 |
|---|---|---|---|
| **域 1：触发调度与公共底座** | `batch-common`、`batch-trigger` | Quartz 协调、Outbox 原子领取与退避、日历/时区/DST、Misfire/补跑、Readiness 排水、序列化契约 | 已完成源码核查 |
| **域 2：编排核心与容量调度** | `batch-orchestrator` | Workflow / Node / Instance / Partition / Task 状态机、冻结执行快照、租户/队列并发配额、公平分数、租约回收 | 已完成源码核查 |
| **域 3：五类 Worker 与存储抽象** | `batch-worker/{core,import,export,process,dispatch,atomic}` | 流式导入/导出、编码/加解密、`.chk` 校验、SQL 转换暂存与水位线、分发回读恢复、Shell/HTTP/Spark 原子执行器 | 已完成源码核查 |
| **域 4：Console API 与安全隔离** | `batch-console-api` | JWT/CSRF/Passkey/TOTP/登录加密、RBAC 与租户 RLS、作业版本管理（`V406`）、配置包导入/发布/脱敏、OpenAPI 契约 | 已完成源码核查 |
| **域 5：数据库迁移与多语言 SDK** | `db/migration`、`scripts/db`、`sdk/{java,python,go,ts,rust}` | `V405`/`V406` 迁移与回滚安全性、RLS 授权清单、五语言 SDK 协议字段/心跳指令/4xx 熔断一致性 | 已完成源码核查 |
| **域 6：CI 门禁、运维部署与规约治理** | `.github/**`、`scripts/**`、`deploy/**`、`docs/**`、`batch-test-support`、`batch-e2e-tests` | PR/Full/Daily 门禁路由、软门禁到期状态、Compose/Helm 生产覆盖安全、运维自愈脚本、25 工作包 + 补 1..补 6 规约盘点 | 已完成源码 + 门禁实跑 |

> [!IMPORTANT]
> 本报告严格遵循工程审查三维分离要求，分别独立呈现 **治理面矩阵（`GOV-*`）**、**代码规约整改台账（`CONV-*`）** 与 **系统问题整改台账（`BUG-1229-*`）**。各维度拥有独立证据与关闭条件，不以静态扫描规则代替系统缺陷修复，也不以放宽门禁消除存量问题。

---

## 二、治理面矩阵与控制有效性缺口（`GOV-*`）

### 2.1 治理面总览矩阵

| 治理面 | 权威规范 / 控制入口 | 自动化守卫（Local / PR / Full / Daily） | 运行证据 | 控制有效性结论 |
|---|---|---|---|---|
| **抑制项与软门禁治理** | [`docs/standards/java-suppression-registry.md`](../standards/java-suppression-registry.md)、[`docs/governance/soft-gates.json`](../governance/soft-gates.json) | `check-java-suppression-registry.py`、`check-soft-gate-governance.py` | 现行日期 `2026-12-29` 下实跑 `PASS`；模拟 `--today 2027-01-01` 实跑 **FAIL** | **紧急时间窗**：`soft-gates.json` 3 项软门禁升级期限均为 **`2026-12-31`**（2 天后），`2027-01-01` 起阻断全部提交与 CI（`GOV-CI-05`） |
| **代码风格与分层边界** | [`docs/coding-conventions.md`](../coding-conventions.md)、[`docs/agent-baseline.md`](../agent-baseline.md) | Spotless、`*CodingConventionsArchTest`、`check-java-lombok-injection.py`、`check-java-logging-governance.py`、`check-java-readability.py`、`check-java-text-block-style.py` | 16 项 Python 静态守卫实跑 `PASS` | **局部盲区**：`CodingConventionsArchRules` 与 `check-no-silent-disabled-tests.sh` 未覆盖部分 `batch-worker/*` 子模块与 `sdk/java/*`（`GOV-CI-07`） |
| **PR 增量门禁路由** | [`.github/workflows/pr-gate.yml`](../../.github/workflows/pr-gate.yml)、[`scripts/ci/detect-change-scope.py`](../../scripts/ci/detect-change-scope.py)、[`scripts/ci/select-affected-tests.py`](../../scripts/ci/select-affected-tests.py) | `detect-change-scope.py` + `pr-gate.yml` 条件作业 + `check-openapi-breaking.sh` | `actionlint` 0 错误；路径分类正反例对照核验 | **存在漏检**：`db/migration/**` 不跑 `LocalFlywayPlatformMigrationsIntegrationTest`（`GOV-CI-02`）；Console DTO/OpenAPI/Excel/内部 OpenAPI 存在路由盲区（`GOV-CI-04`）；73/116 守卫单测未进 PR Gate（`GOV-CI-03`） |
| **主干全量与每日门禁** | [`.github/workflows/full-ci-gate.yml`](../../.github/workflows/full-ci-gate.yml)、[`.github/workflows/daily-sim-strict-validation.yml`](../../.github/workflows/daily-sim-strict-validation.yml) | Full Gate、Daily SIM + Strict、SonarQube | `test_daily_validation_*.py` 19/19 `PASS`（`BE-CI-1229-01` 已在 `#1693` 修复） | **存在漏检**：`sdk/java/**` 被 `full-ci-gate.yml` 的 `paths-ignore: sdk/**` 排除（`GOV-CI-01`）；2 个损坏的 OpenAPI 自测被静默跳过（`GOV-CI-03`）；部分增量检查 `--base-ref origin/main` 在主干为空 diff（`GOV-CI-06`） |
| **部署与生产配置安全** | [`deploy/docker/compose/app.yml`](../../deploy/docker/compose/app.yml)、[`scripts/ci/check-production-overlay-safety.py`](../../scripts/ci/check-production-overlay-safety.py) | `check-production-overlay-safety.py`、`compose-cd-production.yml` | 守卫实跑仅覆盖 Helm `values-prod.yaml` | **高危失守**：守卫未覆盖 Compose 生产链路（关联 `BUG-1229-01`） |
| **构建与供应链安全** | [`deploy/docker/Dockerfile.app`](../../deploy/docker/Dockerfile.app)、`.github/workflows/*.yml` | `zizmor`、`actions/setup-java` `verify-signature: true`（`#1687` 已落地） | `zizmor` 扫描输出（0 high/medium，43 low） | **部分缺口**：`Dockerfile.app` 明文 HTTP APT 源及 CI 下载 `oasdiff`/`trivy`/`gitleaks` 未验 SHA256（`GOV-SEC-01`） |
| **脚本与运维 SQL 治理** | [`scripts/README.md`](../../scripts/README.md)、[`scripts/ci/check-script-governance.py`](../../scripts/ci/check-script-governance.py) | `check-script-governance.py`、`check-destructive-ops-governance.py`、`bash -n` | 119 个 `.sh` `bash -n` 全绿 + 脚本治理 `PASS` | **语义缺口**：语法与头注释门禁全绿，但 `dr-drill.sh`、`reset_platform_flyway_history.sh` 与 `scripts/ops/*.sh` 存在退出码/路由/漏修缺陷（关联 `BUG-1229-02/13/14`） |
| **文档与统计快照治理** | [`docs/standards/document-governance.md`](../standards/document-governance.md) | `check-docs-structure.py`、`check-doc-timestamp-policy.py`、`check-code-doc-references.py`、`check-loc-snapshot.py` | 前三项 `PASS`；`check-loc-snapshot.py` 与可读性清单校验 **FAIL** | **快照漂移**：`docs/stats/loc-current-lean.md` 与 `java-readability-inventory.md` 滞后于当前主干（`GOV-DOC-01`） |

### 2.2 治理控制缺口台账（`GOV-*`）

| 编号 | 级别 | 缺口描述与定位证据 | 风险影响 | 整改建议与关闭条件 |
|---|---|---|---|---|
| **GOV-CI-05** | **P1（紧急时间窗）** | **`soft-gates.json` 全部 3 项软门禁将于 `2026-12-31`（2 天后）到期阻断全仓提交与 CI**：[`docs/governance/soft-gates.json:11,21,31`](../governance/soft-gates.json#L11) 中 `SDK_SUPPLY_CHAIN_REPORT`、`SPOTBUGS_NPE_REPORT`、`STRICT_VERIFY_LIVE` 的 `promotionDeadline` 均为 `"2026-12-31"`；[`scripts/ci/check-soft-gate-governance.py:108-109`](../../scripts/ci/check-soft-gate-governance.py#L108-L109) 在 `deadline < today` 时直接报错退出 `1`（已挂载于 `pre-commit-checks.sh`、`pr-gate.yml:399`、`full-ci-gate.yml:249`）。此外 `SPOTBUGS_NPE_REPORT` 虽登记但并未在 `pr-gate.yml`/`full-ci-gate.yml` 中调用。 | `2027-01-01 00:00` 起，已实测 `check-soft-gate-governance.py --today 2027-01-01` 退出码 `1`，本地 `pre-commit`、全部 PR Gate 与 Full CI Gate 将无条件红灯停摆。 | `2026-12-31` 前逐项核实 3 项软门禁是否已具备晋级为阻断门禁的条件（具备则转为正式阻断并移出 `soft-gates.json`；确受外部环境限制需延期则按治理规范复盘更新目标与新期限，并补接或清理未执行的 `SPOTBUGS_NPE_REPORT`），确保 `--today 2027-01-01` 返回 `0`。 |
| **GOV-CI-01** | **P1** | **`full-ci-gate.yml` 误排除全部 3 个 Java SDK Maven 模块（`sdk/java/**`）**：[`.github/workflows/full-ci-gate.yml:33-36`](../../.github/workflows/full-ci-gate.yml#L33-L36) 配置 `paths-ignore: ['sdk/**']`，其注释仍停留在旧目录结构（误以为 Java SDK 在 `sdk/**` 之外），而 [`pom.xml:37-39`](../../pom.xml#L37-L39) 中 3 个 reactor 模块实际位于 `sdk/java/core`、`sdk/java/spring`、`sdk/java/testkit`。 | 仅修改 `sdk/java/**` 的提交合入 `main` 后完全跳过 `full-ci-gate.yml`（不跑静态分析、JaCoCo 覆盖率、`SdkAgainstStubOrchestratorE2eIT`、SBOM 与 TIA 索引刷新）。 | 在 `full-ci-gate.yml` 的 `paths-ignore` 中增加 `'!sdk/java/**'` 并修正注释，补充工作流触发范围单测。 |
| **GOV-CI-02** | **P1** | **`db/migration/**`、`scripts/db/business/**` 与 `scripts/db/test-seed/**` 在 PR Gate 中未运行平台迁移集成测试**：[`scripts/ci/detect-change-scope.py:183-242`](../../scripts/ci/detect-change-scope.py#L183-L242) 与 [`scripts/ci/select-affected-tests.py:48-55,429-433`](../../scripts/ci/select-affected-tests.py#L48-L55) 对非 Java 变更回退排除 `*IntegrationTest`；[`scripts/ci/run-pr-coverage-integration.sh:26-59`](../../scripts/ci/run-pr-coverage-integration.sh#L26-L59) 固定 27 个 IT 清单未包含 `LocalFlywayPlatformMigrationsIntegrationTest` 与 `WorkflowSingleJobPromotionMigrationIntegrationTest`；且 `scripts/db/{business,test-seed}/**` 未命中任何测试分片。 | 未刷新 `fresh-platform-schema-manifest.sha256` 的 `db/migration/V*.sql` 或业务/种子 SQL 改动可在 PR Gate 100% 绿灯合入，随后打红 `main` 的 `full-ci-gate.yml`。 | 当 `database == 'true'`（并将 `scripts/db/{business,test-seed}/**` 纳入 `database` 范围）时，在 PR Gate 必跑 `LocalFlywayPlatformMigrationsIntegrationTest`（及迁移专项 IT）。 |
| **GOV-CI-03** | **P1** | **OpenAPI 破坏性变更守卫自测 19 例损坏且被 Full Gate 静默排除，PR Gate 漏跑 73/116 个 CI 守卫测试文件**：[`.github/workflows/full-ci-gate.yml:255-261`](../../.github/workflows/full-ci-gate.yml#L255-L261) 显式跳过 [`scripts/ci/tests/test_openapi_approved_request_constraints.py`](../../scripts/ci/tests/test_openapi_approved_request_constraints.py) 与 [`scripts/ci/tests/test_openapi_skip_reason_cutover.py`](../../scripts/ci/tests/test_openapi_skip_reason_cutover.py)（实跑因 [`scripts/ci/check-openapi-breaking.sh:101,107`](../../scripts/ci/check-openapi-breaking.sh#L101) 新增 `git hash-object` 与 git 桩失配等出现 19 例失败）；同时 [`pr-gate.yml:406-449`](../../.github/workflows/pr-gate.yml#L406-L449) 硬编码仅运行 `43/116` 个 `scripts/ci/tests/test_*.py`。 | OpenAPI 破坏性守卫自身回归失去测试保护，且修改 `scripts/ci/**` 的 PR 有 73 个守卫测试套件在合入前完全不执行。 | 修复上述 2 个 OpenAPI 守卫自测并从 `full-ci-gate.yml` 排除分支移除；将 `pr-gate.yml` 同步改为自动发现全部 `scripts/ci/tests/test_*.py`。 |
| **GOV-CI-04** | **P2** | **增量范围检测（`detect-change-scope.py`）存在四处契约路由盲区**：<br>1. [`scripts/ci/detect-change-scope.py:166-174`](../../scripts/ci/detect-change-scope.py#L166-L174) 仅对 `*Controller.java` / `docs/api/*` 置 `api=true`，单独修改 Console Request/Response DTO 时不检出配对 `batch-console` 做前端契约漂移校验；<br>2. 仅改 `docs/api/console-api.openapi.yaml` 或 `test-data/tenant-config-packages/*.xlsx` 时 `shards=[]`，跳过 `unit-it-b2-console` 中的 `ConsoleOpenApiFieldContractTest` 与 `TenantConfigPackageExcelContractTest`；<br>3. `pr-gate.yml:869` `PR_INTERNAL_OPENAPI_DRIFT` 只查 `spec_paths - ctrl_paths`，不查新增未登记的内部 Controller 端点 `ctrl_paths - spec_paths`；<br>4. `hadolint` / `checkov` 仅在 Full Gate 运行，未前移至 `docker`/`helm` 变更的 PR Gate。 | DTO 字段漂移、手工改 OpenAPI YAML / Excel 模板失配及新增未文档化的 `/internal/**` 接口可绕过 PR Gate。 | 在 `detect-change-scope.py` 将 Console 契约 DTO 纳入 `api=true`、将 OpenAPI YAML 与配置包 Excel 映射到 `b2-console` 分片，并将 `PR_INTERNAL_OPENAPI_DRIFT` 改为双向集合相等校验。 |
| **GOV-CI-06** | **P2** | **`full-ci-gate.yml` 部分增量检查在 `main` 上以 `--base-ref origin/main` 比对导致空 diff**：[`.github/workflows/full-ci-gate.yml:450,499,509`](../../.github/workflows/full-ci-gate.yml#L450) 对 `check-java-structured-string-concat.py` 等传入 `--base-ref origin/main`，在 `push: main` 与定时 `schedule` 下 `HEAD == origin/main` 恒为 0 行差异。 | 主干合入与周度巡检时上述增量门禁实际退化为空操作。 | 对齐同文件第 `281/396` 行做法，`push` 使用 `${{ github.event.before }}`，`schedule`/`workflow_dispatch` 使用 `HEAD^` 或全仓扫描模式。 |
| **GOV-CI-07** | **P2** | **测试禁用扫描与 ArchUnit 规约测试存在嵌套子模块盲区**：<br>1. [`scripts/ci/check-no-silent-disabled-tests.sh:34`](../../scripts/ci/check-no-silent-disabled-tests.sh#L34) 使用 `batch-*/src/test` 通配，漏掉全部 6 个 `batch-worker/*/src/test` 与 3 个 `sdk/java/*/src/test`；<br>2. `CodingConventionsArchRules` 未在 `batch-worker/{core,export,process,dispatch,atomic}` 与 `sdk/java/*` 挂载（`batch-worker/import` 也仅挂载 2/5 条规则）；<br>3. `RepositoryMapReturnConventionTest` 漏扫 `batch-worker/atomic` 与 `sdk/java/*`；`CorsWildcardArchTest:45` 目录缺失时使用 `assumeTrue(false)` 静默跳过。 | 嵌套 Worker 与 Java SDK 模块新增无理由 `@Disabled`、`*Record` 命名违规或分层违规可逃逸（本次检出的 `CONV-1229-02` 即因此漏检）。 | 扫描脚本改为按 Maven 模块目录递归发现 `src/test`；补齐嵌套模块 ArchTest 规则挂载并将 `CorsWildcardArchTest` 目录缺失改为硬断言失败。 |
| **GOV-SEC-01** | **P2** | **生产镜像 HTTP APT 源与 CI 外部二进制无校验安装**：<br>1. [`deploy/docker/Dockerfile.app:140`](../../deploy/docker/Dockerfile.app#L140) 生产运行阶段将 Ubuntu APT 源改写为明文 `http://mirrors.aliyun.com`；<br>2. `pr-gate.yml:306-307,984-986,2324-2326` 与 `full-ci-gate.yml:1011-1027` 通过 `curl | sudo tar` 下载 `oasdiff`、`trivy`、`gitleaks` 未做 SHA256 摘要校验。 | 镜像构建或 CI Runner 网络链路发生劫持或上游包异常时缺乏传输加密与完整性校验。 | `Dockerfile.app` 默认使用 `https://` 源（允许 `ARG APT_MIRROR` 显式覆盖）；CI 二进制下载统一附固定 SHA256 `sha256sum -c` 校验。 |
| **GOV-DOC-01** | **P3** | **受追踪的代码统计与可读性快照过期**：[`docs/stats/loc-current-lean.md`](../stats/loc-current-lean.md) 与 [`docs/stats/java-readability-inventory.md`](../stats/java-readability-inventory.md) 实跑 `check-loc-snapshot.py` 与 `report-java-readability-inventory.py --check` 均报过期（例如清单仍记录 `@SuppressWarnings=235`、`ExcessiveParameterList=29`，当前实测已降至 **`84`** 与 **`0`**），因 [`.github/workflows/refresh-repo-stats.yml`](../../.github/workflows/refresh-repo-stats.yml) 仅上传临时 Artifact 未写回仓库，且 [`docs/runbook/ci.md`](../runbook/ci.md)（第 359 行） 描述与现行钩子不一致。 | 文档基线未能反映近期大规模重构与抑制项清零后的最新工程状态。 | 运行生成器刷新两份 `docs/stats/*.md`，并对齐 `docs/runbook/ci.md` 说明。 |

---

## 三、代码规约整改台账（`CONV-*`）与 25+6 工作包全量核查

### 3.1 后端 25 工作包 + 6 规范补充覆盖核查表

严格对照 `project-engineering-review` 规范清单（`1`–`24` 含 `3a`/`3b`，加 `补 1`–`补 6`），在基线 `f40fd2a4c` 上的核查证据如下：

| 工作包 | 规范主题 | 核查范围与运行证据 | 自动 / 人工守卫状态 | 当前结论与关联项 |
|---|---|---|---|---|
| **1** | 数据库表与 Flyway | 核查 `db/migration`（至 `V406`）、`create_biz_tables.sql`；实跑 `check-biz-table-tenant-rls.py` **PASS**（9/9 业务基表含 `tenant_id` 与严格 RLS） | `validate-flyway-schema.sh`、`check-biz-table-tenant-rls.py`、表注释/文档守卫 | 迁移语法与业务表 RLS 合规；PR Gate 漏跑平台迁移 IT（`GOV-CI-02`），清租户/回滚 SQL 漏新表（`BUG-1229-14`） |
| **2** | 实体、Lombok、`record`、Builder | 扫描全部 `3,365` 生产 Java 文件的 `*Record` / `*Entity` 命名与构造器规范 | `EntityModelNamingArchTest`、`recordSuffixForbiddenRule`（仅 4 模块）、`QueryRecordConstructionConventionTest` | **发现 2 处非 `record` 普通类使用 `*Record` 后缀**（`CONV-1229-02`），因 Worker 子模块未挂该 ArchRule 漏检（`GOV-CI-07`） |
| **3a** | Mapper 参数与 SQL | 扫描全部 `*Mapper.java`（**0 处** `>=5` 参数）与 `227` 份 Mapper XML（**0 处** `resultType="map"`，**0 处** 注解写 SQL） | `MyBatisSqlAnnotationConventionTest`、`MapperStatusWriteConventionTest`、`BaseMapperXmlTenantGuardArchTest`（9 模块）、`JobInstanceStatusSqlContractTest` | **0 规约违规（PASS）**；共享终态集合均与 `JobInstanceStatus.terminalCodes()` 对照，补跑专属策略保持独立断言 |
| **3b** | Service 与设计模式 | 扫描全部 Service/Port/UseCase 接口参数个数（`>=7` 为 **0 处**，`=6` 检出公开端口 1 处）及 37 个 `>=700` 行类职责内聚度 | `LegacyServicePackageFreezeArchTest`、`ApplicationBoundaryArchTest`、`BoundedContextDependencyArchTest` | **发现 1 处公开应用端口 6 参数方法**（`CONV-1229-01`：`ConsoleAiBudgetGatePort.settle`） |
| **4** | Controller、REST 与 Service 边界 | 核查分层边界、实体禁出 Controller、幂等头与 Bean Validation 契约测试 | `ControllerPersistenceBoundaryArchTest`、`EntityApiBoundaryArchTest`、`*BeanValidationContractTest`、`check-openapi-breaking.sh` | Java 分层与校验合规；DTO 变更未触发双仓前端漂移检查及内部 OpenAPI 单向校验见 `GOV-CI-04` |
| **5** | 职责边界、事务与资源 | 全仓扫描 CGLIB 自注入 `@Lazy @Autowired self`（**0 处**）、`@EventListener`/`@Scheduled` 禁挂 `@Transactional`（**0 处**）、Worker 禁直写 `job_task` | `report-java-readability-inventory.py`、`Worker*JobTaskWriteGuardArchTest`（6 Worker 全挂）、`OutboxWriteChokePointArchTest` | **0 规约违规（PASS）**；部分模块补挂通用 ArchRule 归入 `GOV-CI-07` |
| **6** | 注解、配置类与日志异常形式 | 实跑 `check-java-lombok-injection.py`（8,338 路径 **PASS**）、`check-java-readability.py`（56 个 `@Configuration` **PASS**）、`check-java-logging-governance.py`（**PASS**） | `pre-commit` + PR Gate + Full Gate 三层全挂 + `SpringWiringGuardArchTest` | **0 规约违规（PASS）** |
| **7** | 测试固定值、SQL、Shell/E2E | 核查 `batch-test-support`、`batch-e2e-tests`（70+ `*E2eIT.java`）及 43 处测试直写 SQL | `check-test-conventions.py`（**PASS**）、`check-test-config-sources.py`、`E2eConsoleMapperScanGuardArchTest` | 42 处直写 SQL 均为租约过期/死信故障注入前置构造（合法保留）；**1 处 E2E 直改 `job_task` 绕过 Claim API**（`CONV-1229-05`） |
| **8** | 多行文本、宽构造、多 `null` | 实跑 `check-java-text-block-style.py`（**PASS**）；确认 `PMD.ExcessiveParameterList` 抑制数已清零（**0 处**） | `check-java-text-block-style.py`、`check-java-structured-string-concat.py`、`PositionalArgsConventionTest` | 现行代码合规；主干 `--base-ref origin/main` 空 diff 问题记入 `GOV-CI-06`，`settle` 零值哨兵传参合并入 `CONV-1229-01` |
| **9** | Shell 兼容与配置分离 | 审查 `119` 个 `.sh` 脚本语法（`bash -n` **119/119 PASS**）、硬编码配置（`check-hardcoded-runtime-config.sh` **PASS**）与破坏性脚本护栏 | `shellcheck`、`check-script-governance.py`、`check-destructive-ops-governance.py`、`check-db-scripts-safety.sh` | 发现真实运行期故障与安全问题归入系统台账：`BUG-1229-02`（`dr-drill.sh`）、`BUG-1229-13`（4 支 `scripts/ops/`）、`BUG-1229-14`（`reset_platform_flyway_history.sh`）、`BUG-1229-18` |
| **10** | 公共测试能力 | 核查 `AbstractIntegrationTest`、`batch-test-defaults.yml`、`@FlakyTest`（实跑 `check-flaky-test-governance.py` **PASS**，0 隔离项） | `check-test-conventions.py`、`check-test-config-sources.py`、`check-flaky-test-governance.py`、`check-no-silent-disabled-tests.sh` | 公共测试底座干净；`@Disabled` 扫描通配漏嵌套模块与 `CorsWildcardArchTest` `assumeTrue(false)` 记入 `GOV-CI-07` |
| **11** | 专业中文注释 | 核查脚本头注释（`check-script-governance.py` **PASS**）、迁移表注释守卫与核心领域 Javadoc | `check-script-governance.py`、`check-migration-table-comments.py`、`check-comment-language.py` | 现行代码合规；定时任务下表注释增量守卫 base-ref 退化一并记入 `GOV-CI-06` |
| **12** | 全部受影响文档 | 实跑 `check-docs-structure.py`、`check-doc-timestamp-policy.py`、`check-code-doc-references.py`（均 **PASS**）与 `check-loc-snapshot.py`（**FAIL**） | 文档结构、时间戳、代码引用、Changelog 与架构文档同步守卫 | 发现 `docs/stats/*` 快照过期及 `docs/runbook/ci.md:359` 描述滞后（`GOV-DOC-01`） |
| **13** | 固定对象与 `Map` | 统计全仓公开 `Map<String, Object>` 方法（46 文件 66 处）与 Mapper XML（0 处 `resultType="map"`） | `RepositoryMapReturnConventionTest`、`ConsoleOpenApiFieldContractTest` | 62 处为合法动态边界（`JsonUtils`/`SecretMasking`/JSONB 载荷/冻结基线）；**4 处强类型查询视图仍保留过渡 `.toMap()` 桥接**（`CONV-1229-04`） |
| **14** | 运行时导入配置 | 实跑 `check-config-governance.py`（150 个 `@ConfigurationProperties` **PASS**），核查 4 个运行时配置导入/缓存失效 E2E IT | `check-config-governance.py` + Full Gate E2E 分片 | 运行时配置治理合规；仅改 `.xlsx` 固件不触发 `b2-console` 分片记入 `GOV-CI-04` |
| **15** | 日常警告与抑制 | 实跑 `check-java-suppression-registry.py`（**PASS**：生产抑制 85 处，0 内联 `java:S*`），核查 `sonar-exclusions.tsv`（68 条均具名原因） | `check-java-suppression-registry.py`、`check-java-logging-governance.py`、`check-soft-gate-governance.py` | 生产 Java 抑制项受控；`soft-gates.json` `2026-12-31` 到期悬崖记入 `GOV-CI-05` |
| **16** | 复合判断 | 核查 `coding-conventions.md` §1.5 与增量控制流守卫 `check-java-control-flow.py` | `check-java-control-flow.py`（增量 AST）+ 代码审查语义把关 | 保持增量守护与短路求值安全边界，无新增违规 |
| **17** | 嵌套方法与构造 | 核查 `PositionalArgsConventionTest`（51 个 `GUARDED_TYPES` 禁内联 Builder 链 + 变更行 3 层嵌套调用检查） | `PositionalArgsConventionTest`（46 项 Java 治理测试全绿覆盖） | **守护有效（PASS）** |
| **18** | `stdout`、异常与 UUID | 实跑 `check-java-logging-governance.py` 与 `check-java-contract-governance.py`（均 **PASS**）；全仓扫裸 `new RuntimeException(`（**0 处**） | 日志治理与异常契约门禁三层全挂 | **0 规约违规（PASS）** |
| **19** | `if` 内可独立命名的子判断 | 结合工作包 16 核对 `coding-conventions.md` §1.5 / §1.7 短路与副作用安全边界 | 人工/PR 语义审查（避免机械拆分提早触发右侧 I/O） | 规范边界清晰，工作区既有改动无违规 |
| **20** | 参数与引用对象的显式传递 | 结合工作包 8/17 核对复杂 Query/Param 局部变量显式绑定 | `PositionalArgsConventionTest`、`QueryRecordConstructionConventionTest` | **守护有效（PASS）** |
| **21** | 测试健壮性与统一抽取 | 扫描 `1,783` 测试文件：恒真断言 **0 处**、`@FlakyTest` **0 处**、`Thread.sleep` **84 处** | `check-test-conventions.py`、`check-flaky-test-governance.py` | 存量 `84` 处 `Thread.sleep` 作为持续收敛项记入 `CONV-1229-06` |
| **22** | 国际化 key 与环境切换 | 核对 `messages.properties` 与 `messages_zh_CN.properties`（均为 `1,335` 逻辑键值对齐）及 Profile 切换链 | `batch-common` i18n 对齐单测、`check-test-config-sources.py` | 国际化键值完全对齐；Compose 生产环境 Profile 切换断裂属 P0 系统问题（`BUG-1229-01`） |
| **23** | 配置、变量、key、枚举与常量 | 实跑 `check-direct-config-key-access.py`（0 高危，1 白名单 **PASS**）、`check-config-governance.py`（**PASS**） | 配置键单源守卫 + 状态/协议独立预期值契约测试 | **0 规约违规（PASS）** |
| **24** | 数据结构、策略与工厂 | 核对 `CONTROLLED_FACTORY_TYPE_PATHS` 状态参数私有构造保护与策略注册边界 | `PositionalArgsConventionTest`、`QueryRecordConstructionConventionTest` | 状态工厂封装完好；`ConsoleAiBudgetGatePort.settle` 结算/释放命令拆分并入 `CONV-1229-01` |
| **补 1** | FQN 与符号绑定 | 全仓扫描 `3,365` 生产 Java 非注释/非 import 行内全限定类名（仅 **1 文件 2 处** 命中） | `check-java-readability.py`（`explicit-type`）+ 编译检查 | **发现 1 处同名 DTO 冲突导致的行内 FQN**（`CONV-1229-03`） |
| **补 2** | 命名、日期时间、字符集、数值 | 全仓扫描 `ZoneId.systemDefault()`（**0 处**）、无参 `LocalDate*.now()`（**0 处**）、`Charset.forName`（仅 `EncodingUtils` 内 **5 处**）、金额浮点类型（**0 处**，均用 `BigDecimal`） | `CodingConventionsArchRules`（时区/字符集/后缀规则） | 运行时时间、字符集与数值精度 **0 违规**；后缀命名与子模块规则挂载见 `CONV-1229-02`、`GOV-CI-07` |
| **补 3** | 状态与模块所有权 | 实跑 `check-guard-boundaries.py`（4 边界 **PASS**）、`check-java-governance-test-coverage.py`（11 模块 46 测试 **PASS**） | 6 个 `Worker*JobTaskWriteGuardArchTest`、`OutboxWriteChokePointArchTest`、`MapperStatusWriteConventionTest` | **0 越权直写状态表违规（PASS）** |
| **补 4** | 安全、输入与 API/SDK | 实跑 `check-biz-table-tenant-rls.py`（**PASS**）、`zizmor`；结合源码深挖认证、脱敏、环境变量解析与多语言 SDK | `BaseMapperXmlTenantGuardArchTest`、`*BeanValidationContractTest`、`sdk-contract-parity.yml`、CodeQL/Trivy/Gitleaks | 深度审查检出真实跨边界安全/协议缺陷归入系统台账：`BUG-1229-01/03/04/08/09/16` 与 `GOV-SEC-01` |
| **补 5** | 指标、事件与可用性 | 核查 Actuator/Micrometer 观测契约测试、Alertmanager 规则与故障恢复脚本链路 | `MaintenanceHttpObservationConventionTest`、`AlertmanagerDeliveryChainE2eIT`、`check-observability-contract.py` | 指标与告警配置完好；告警手册配套的 `scripts/ops/` 应急恢复脚本失修记入 `BUG-1229-13` |
| **补 6** | 治理控制有效性 | 端到端穿透核查“规范文档 → 守卫脚本 → CI 工作流路由 → 模块测试挂载 → 守卫自测” | 元审计（实跑守卫 + 正反例路由推演 + 日期拨测） | 完整产出第二章 `GOV-CI-01`–`07`、`GOV-SEC-01`、`GOV-DOC-01` 控制缺口清单 |

### 3.2 代码规约整改台账（`CONV-*`）

| 编号 | 级别 | 违反条款 | 位置证据 | 行为保持约束与整改方法 | 局部验收标准 |
|---|---|---|---|---|---|
| **CONV-1229-01** | **P2** | [`docs/coding-conventions.md`](../coding-conventions.md) §1 / §1.6（公开应用端口方法禁 `= 6` 参数，且不用 `0` 哨兵重载取消/释放语义） | [`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/application/ai/ConsoleAiBudgetGatePort.java:22`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/application/ai/ConsoleAiBudgetGatePort.java#L22) `settle(...)`（6 参数） | 封装具名 `record` 命令（或拆分为真实用量 `settle(AiBudgetSettlement)` 与失败释放 `releaseReservation(...)`），保持配额扣减与并发账本行为不变。 | `batch-console-api` 编译与 AI 预算单测全部通过。 |
| **CONV-1229-02** | **P3** | [`docs/coding-conventions.md`](../coding-conventions.md) §3 / ADR-001（普通 `class` 禁用 `*Record` 后缀混淆 Java `record` 语义） | [`batch-worker/export/src/main/java/io/github/pinpols/batch/worker/exports/stage/format/OutboundTrailerRecord.java:24`](../../batch-worker/export/src/main/java/io/github/pinpols/batch/worker/exports/stage/format/OutboundTrailerRecord.java#L24)、[`batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/infrastructure/quality/TrailerControlRecord.java:21`](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/infrastructure/quality/TrailerControlRecord.java#L21) | 工具/值解析类重命名为 `OutboundTrailerFormatter`（或 `*Spec`）与 `TrailerControlRow`（或改为真 `record` 并让 `recordSuffixForbiddenRule` 豁免 `JavaClass.isRecord()`），保持导出/导入 trailer 格式零变化。 | `batch-worker-export`、`batch-worker-import` 全量单测及新增 ArchTest 通过。 |
| **CONV-1229-03** | **P3** | [`docs/coding-conventions.md`](../coding-conventions.md) §2（禁止因同名 DTO 冲突在业务代码中内联书写全限定类名） | [`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/workflow/infrastructure/DefaultConsoleWorkflowTriggerService.java:84-85,117-118`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/workflow/infrastructure/DefaultConsoleWorkflowTriggerService.java#L84-L85) | 将 Console 层响应 DTO 区分命名为 `ConsoleScheduledOccurrenceCatchUpResponse`（同步内部引用，JSON 字段不变）或抽取独立转换器隔离 `import`。 | `DefaultConsoleWorkflowTriggerServiceTest` 与 OpenAPI 字段契约测试通过。 |
| **CONV-1229-04** | **P3** | 工作包 13 固定结构强类型化（收口过渡期 `.toMap()` snake_case 桥接方法） | [`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/view/FileChannelConfigQueryView.java:26`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/view/FileChannelConfigQueryView.java#L26)、[`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/view/FileTemplateConfigQueryView.java:61`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/view/FileTemplateConfigQueryView.java#L61)（及 `ConsoleJobConfigViews`、`ResourceQueueRow` 同类桥接） | 将配置复制/导出调用方迁至强类型访问器或专属序列化 DTO，核对导出键名一致后删除 `.toMap()`。 | 配置导出、克隆与 Excel 回归测试全部通过。 |
| **CONV-1229-05** | **P2** | [`docs/coding-conventions.md`](../coding-conventions.md) §14（E2E 测试应驱动真实接口状态机，不直写状态列跳过业务围栏） | [`batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/TriggerAsyncLaunchFullChainE2eIT.java:525-535`](../../batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/TriggerAsyncLaunchFullChainE2eIT.java#L525-L535) | `reportSuccessfulTask()` 改为先经真实 Claim 入口领取 `claimToken` 再上报成功，完整验证 Claim → Report 租约链路。 | `TriggerAsyncLaunchFullChainE2eIT` 通过。 |
| **CONV-1229-06** | **P3** | [`docs/coding-conventions.md`](../coding-conventions.md) §14（测试异步等待优先使用有界条件断言替代固定 `Thread.sleep`） | 全仓 `src/test/java` 存量 `84` 处 `Thread.sleep(...)` | 触及对应测试类时，保留确需阻塞线程的故障模拟桩，将轮询等待逐步替换为 `Awaitility` / `CountDownLatch`。 | 修改后的测试无抖动且耗时缩短。 |

---

## 四、系统问题整改台账（`BUG-1229-*`）

### 4.1 P0 级（生产认证/密钥绕过、灾备删库丢失、权限永久驻留、机密外泄）

#### `BUG-1229-01` [P0 · 部署与认证安全] Compose 生产部署默认 `SPRING_PROFILES_ACTIVE=local` 导致认证/加密降级，且显式切 `prod` 时因缺少密钥环境变量透传 100% 启动崩溃

- **代码与配置位置**：
  - [`deploy/docker/compose/app.yml:327,393,457,525,587,651,713,782`](../../deploy/docker/compose/app.yml#L327)（8 个后端服务全部硬编码 `SPRING_PROFILES_ACTIVE: ${SPRING_PROFILES_ACTIVE:-local}`）
  - [`.env.example:397`](../../.env.example#L397)（默认示例为 `SPRING_PROFILES_ACTIVE=local`）
  - [`deploy/docker/compose/app.deploy.yml:18-57`](../../deploy/docker/compose/app.deploy.yml#L18-L57)、[`deploy/docker/compose/app.external.deploy.yml:5-42`](../../deploy/docker/compose/app.external.deploy.yml#L5-L42)（生产部署覆盖层未强制覆写 `SPRING_PROFILES_ACTIVE=prod`，也未透传生产必填安全变量）
  - [`scripts/deploy/compose-release.sh:214-239`](../../scripts/deploy/compose-release.sh#L214-L239)、[`.github/workflows/compose-cd-production.yml:242`](../../.github/workflows/compose-cd-production.yml#L242)
  - [`batch-console-api/src/main/resources/application.yml:114`](../../batch-console-api/src/main/resources/application.yml#L114)（硬编码 `batch.console.security.login-encryption.required: false`，无环境变量占位符）与 [`ConsoleSecurityProperties.java:219-225`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/config/ConsoleSecurityProperties.java#L219-L225)（`prod` 下 `required == false` 直接抛 `IllegalStateException` 拒绝启动）
  - [`scripts/ci/check-production-overlay-safety.py`](../../scripts/ci/check-production-overlay-safety.py)（仅校验 Helm `values-prod.yaml`，未检查 Compose 生产覆盖层）
- **触发路径与失效机制**：
  1. **Fail-Open 路径**：若目标主机部署 `.env` 漏配 `SPRING_PROFILES_ACTIVE`（或沿用 `.env.example` 的 `local`），`compose-cd-production.yml` 会将全部 8 个服务以 `local` Profile 部署上线：`BatchProfileSupport.isProductionProfile()` 返回 `false`，生产配置守卫全部绕过，`console-api` 使用公开默认 JWT 密钥 `"console-jwt-secret-change-me"`（可远程无凭据伪造 `ROLE_ADMIN` 令牌）、全零测试 KMS 密钥、`cookie-secure=false`、默认弱口令 `admin123` 仅打 WARN 不阻断。
  2. **Fail-Crash 路径**：若目标主机 `.env` 设置 `SPRING_PROFILES_ACTIVE=prod`，由于 Compose 未声明 `env_file:` 且 `environment:` 块未映射 `BATCH_CONSOLE_JWT_SECRET`、`BATCH_CONSOLE_LOGIN_ENCRYPTION_*`、`BATCH_SECURITY_KMS_*`，加之 `application.yml:114` 锁死 `login-encryption.required: false`，`console-api` 与 Worker 在启动校验阶段 **100% 崩溃退出**（外置库部署 `app.external.deploy.yml` 还漏透传 `BATCH_CONSOLE_PRIMARY_URL`/`REPLICA_URL`）。
- **修复建议**：
  1. 在 `app.deploy.yml` 与 `app.external.deploy.yml` 中强制要求生产/预发 Profile（如 `${SPRING_PROFILES_ACTIVE:?must set prod or staging}` 并在 `compose-release.sh` 校验属于 `prod`/`staging`），禁止回退 `local`；
  2. 在 Compose 服务定义补齐 `BATCH_CONSOLE_JWT_SECRET`、`BATCH_CONSOLE_COOKIE_SECURE`、`BATCH_CONSOLE_LOGIN_ENCRYPTION_*`、`BATCH_SECURITY_KMS_*` 及读写分离数据源 URL 透传，并将 `batch-console-api/src/main/resources/application.yml:114` 改为 `${BATCH_CONSOLE_LOGIN_ENCRYPTION_REQUIRED:false}`（或在 `application-prod.yml` 默认置 `true`）；
  3. 扩展 `check-production-overlay-safety.py` 校验 `deploy/docker/compose/app*.deploy.yml`。
- **端到端验收标准**：缺省或传 `SPRING_PROFILES_ACTIVE=local` 执行 `compose-release.sh` 立即被预检拦截；传入完整 `prod` 密钥变量时 Compose 渲染通过且全服务在 `prod` Profile 下健康就绪。

#### `BUG-1229-02` [P0 · 灾备演练删库风险] `dr-drill.sh --in-place` 未启用 `set -e` 且未校验 `pg_dump` 退出码，备份失败后仍直接 `DROP DATABASE` 销毁原库

- **代码位置**：[`scripts/db/backup/dr-drill.sh:24,150-156,179-185,200-208`](../../scripts/db/backup/dr-drill.sh#L24)
- **触发路径与失效机制**：
  - 第 `24` 行使用 `set -uo pipefail`（**无 `-e`**）；
  - 第 `150-156` 行执行两库 `pg_dump` 时未判断返回码，失败后仍无条件输出 `✓` 并继续执行；
  - `--in-place` 模式下第 `179-185` 行随即断开连接并执行 `DROP DATABASE` + `CREATE DATABASE` 删除原 `batch_platform` 与 `batch_business`；
  - 第 `200-208` 行 `pg_restore` 返回非零仅记警告，最后仅对比 3 张表行数即返回成功。
- **修复建议**：接入 `scripts/lib/destructive-ops.sh` 本地/确认护栏；开启严格退出码与 `pg_dump` 非空 + `pg_restore --list` 预校验，任何备份异常在 `DROP DATABASE` 前立即硬中止；`pg_restore` 非零退出码直接判败并扩展全表恢复校验。
- **验收标准**：替身单测模拟 `pg_dump` 失败或空文件时脚本非零退出且 `DROP DATABASE` 执行次数为 `0`；模拟 `pg_restore` 报错时脚本非零退出。

#### `BUG-1229-03` [P0 · 身份认证与会话吊销] `POST /api/console/auth/token` 续期不重查数据库账号启停与最新角色，且 `ConsoleUserAccountService.update` 漏校验角色-租户绑定与会话失效

- **代码位置**：
  - [`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleAuthApplicationService.java:191-210`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleAuthApplicationService.java#L191-L210)
  - [`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleUserAccountService.java:154-162`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleUserAccountService.java#L154-L162)（对比 `create` 第 `111` 行与 `resetPassword` 第 `169-170` 行）
- **触发路径与失效机制**：
  1. `issueToken(Authentication)`（`191-210` 行）直接复用请求 JWT 中的旧 `authorities` 与 `tenantId` 并递增 `sessionVersion` 签发新令牌，**不查询数据库账号是否已被禁用/删除或降权**，导致被封禁或从 `ROLE_ADMIN` 降权的用户可在过期前无限续期高权限令牌。
  2. `ConsoleUserAccountService.update`（`154-162` 行）漏调 `enforceRoleTenantBinding(row.tenantId(), normalizedAuthorities)`，且变更角色后未调用 `sessionRegistry.invalidateSession(...)` 与 `revokeTrustedDevicesIfAvailable(...)`。
  3. `/api/console/auth/token` 支持 Cookie 认证并写回新 Cookie，却被豁免了 CSRF 校验。
- **修复建议**：`issueToken(Authentication)` 强制回查数据库有效且 `enabled=true` 的账号并按库内最新角色/租户签发令牌；`update` 补齐 `enforceRoleTenantBinding` 并在权限变更（及禁用/删除）时立即吊销会话与受信设备；恢复 Cookie 续期端点的 CSRF 校验。
- **验收标准**：集成测试验证账号禁用后续期返回 `401`、角色降权后旧令牌立即失效且续期仅获新角色、`update` 非法绑定全局角色与普通租户返回 `400/403`。

#### `BUG-1229-04` [P0 · 跨边界机密外泄] `HttpTaskExecutor` 允许租户作业通过 `${ENV_NAME}` 无白名单读取任意 Worker 进程环境变量并外发

- **代码位置**：[`batch-worker/atomic/src/main/java/io/github/pinpols/batch/worker/atomic/http/HttpTaskExecutor.java:256-267,465-490`](../../batch-worker/atomic/src/main/java/io/github/pinpols/batch/worker/atomic/http/HttpTaskExecutor.java#L256-L267)
- **触发路径与失效机制**：`validateParameters` 将 `auth` 排除出敏感检查，`applyAuth` 直接调用 `CredentialEnvResolver.resolve(...)` 解析 `${ENV_NAME}`，**无任何前缀或白名单限制**。恶意或越权租户用户可配置 `auth.token: "${BATCH_INTERNAL_SECRET}"`（或数据库/KMS 密码环境变量）向外部白名单站点发起 HTTP 请求，在 `Authorization` 头中明文外泄 Worker 宿主机核心密钥。
- **修复建议**：限制 `HttpTaskExecutor` 仅允许解析租户专属授权前缀（如 `BATCH_HTTP_CRED_<TENANT>_*` 或管理员显式配置的白名单变量名，默认拒绝一切系统/平台环境变量），并对缺失变量的错误提示脱敏。
- **验收标准**：单测验证引用 `BATCH_INTERNAL_SECRET`、`SPRING_DATASOURCE_PASSWORD` 等平台变量时在发包前即被拒绝且响应/日志不泄露变量值。

---

### 4.2 P1 级（状态机脑裂、数据损坏、多语言协议失配、配置密钥回读泄漏、自愈脚本失效）

#### `BUG-1229-05` [P1 · 编排状态机脑裂] 终止/取消 `WorkflowRun` 未级联终止在途子 `JobInstance`/`Partition`/`Task` 即释放同业务日并发槽位；反向单取消 `JobInstance` 使父 `WorkflowRun` 永久悬停

- **代码位置**：
  - [`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/WorkflowRunManagementApplicationService.java:90-109,349-366`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/WorkflowRunManagementApplicationService.java#L90-L109)
  - [`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/task/InstanceManagementApplicationService.java:74-82,264-279`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/task/InstanceManagementApplicationService.java#L74-L82)
  - [`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/task/JobInstanceTerminalStatusApplicationService.java:42-75`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/task/JobInstanceTerminalStatusApplicationService.java#L42-L75)
- **触发路径与影响**：
  1. `WorkflowRunManagementApplicationService.cancel()` / `terminate()` 仅把 `workflow_run` 改写为 `TERMINATED`，未级联取消活跃的 `workflow_node_run`、`job_instance`、`job_partition` 与 `job_task`；同业务日唯一活跃槽位被立即释放后，新拉起的 `workflow_run` 会与上一轮未停下的孤儿 Worker 任务并发双写业务表/文件。
  2. 反向通过 `InstanceManagementApplicationService.cancel()` / `terminate()` 终止子 `job_instance` 时，`updateTerminalStatusAndReconcileChildren` 未推进父 `workflow_node_run` / `workflow_run`（对比超时路径 `enforceTimeoutAndReconcileWorkflow` 有推进），导致父工作流永远停留在 `RUNNING`。
- **修复建议**：`WorkflowRun` 取消/终止时原子级联收敛所有非终态子节点与子作业实例/待派发分区并吊销在途租约围栏；子 `JobInstance` 人工取消/终止完成后同步触发所属 `workflow_node_run` DAG 状态推进。
- **验收标准**：真实 PG 集成测试覆盖父取消级联收敛（旧任务迟到上报被拒）与子取消自动收敛父 `WorkflowRun` 两条路径。

#### `BUG-1229-06` [P1 · 作业版本管理与配置导入一致性] `V406` 作业定义版本回滚与配置包导入存在三处数据/版本不一致

- **代码位置**：
  - [`batch-console-api/src/main/resources/mapper/JobDefinitionMapper.xml:429-430`](../../batch-console-api/src/main/resources/mapper/JobDefinitionMapper.xml#L429-L430)
  - [`batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/job/infrastructure/JobDefinitionVersionService.java:192-217,220-255`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/job/infrastructure/JobDefinitionVersionService.java#L192-L217)
  - [`batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantJobDefinitionApplySupport.java:302-321,347-393`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantJobDefinitionApplySupport.java#L302-L321)
- **触发路径与影响**：
  1. `updateJobDefinitionMaintenance` 使用 `biz_type = coalesce(#{bizType}, biz_type)`，从 `v2(bizType='BILLING')` 回滚到 `v1(bizType=null)` 生成 `v3` 时，主表 `job_definition.biz_type` 仍残留 `'BILLING'`，而 `job_definition_version(v3)` 快照与返回值却是 `null`。
  2. `TenantJobDefinitionApplySupport:308-320` 更新存量作业未传 `expectedVersion` 做乐观锁 CAS，直接用旧 `existing.getVersion() + 1` 插快照表，并发修改时触发唯一键冲突 `500` 或版本错位。
  3. `mergeJobDefinitionChanges`（`347-393` 行）合并存量作业时漏掉 `spec.getBizType()` 与 `spec.getDagEnabled()`。
- **修复建议**：回滚/全量执行配置更新分支精确写回可空 `biz_type`（不使用 `coalesce` 吃掉 `null`）；配置包导入补齐 `expectedVersion` CAS 校验并在 `mergeJobDefinitionChanges` 纳入 `bizType` 与 `dagEnabled`。
- **验收标准**：PG 集成测试验证 `null -> 非空 -> 回滚至 null` 后主表与版本快照完全一致；并发更新返回 `409`；二次导入成功更新 `bizType`/`dagEnabled`。

#### `BUG-1229-07` [P1 · Spring Boot 4.2 序列化双栈分裂] `BatchJsonAutoConfiguration` 仅注册 Jackson 2，Spring MVC 默认走 Jackson 3 导致 `FlexibleInstantDeserializer` 与 Jackson 2 `JsonNode` DTO 失效

- **代码位置**：
  - [`batch-common/src/main/java/io/github/pinpols/batch/common/config/BatchJsonAutoConfiguration.java:18-31`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/BatchJsonAutoConfiguration.java#L18-L31)
  - [`batch-common/src/main/java/io/github/pinpols/batch/common/config/FlexibleInstantDeserializer.java:34`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/FlexibleInstantDeserializer.java#L34)
  - [`batch-console-api/src/main/java/io/github/pinpols/batch/console/application/config/ConfigBatchOperationRequest.java:5`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/application/config/ConfigBatchOperationRequest.java#L5)
- **触发路径与影响**：Spring Boot `4.2` 在未指定 `spring.http.converters.preferred-json-mapper=jackson2` 时默认使用 Jackson 3（`tools.jackson.databind.json.JsonMapper`）处理 HTTP 请求/响应，而 `BatchJsonAutoConfiguration` 仅定制了 Jackson 2 `ObjectMapper`，导致 HTTP 入参 `FlexibleInstantDeserializer` 完全未生效，且声明为 `com.fasterxml.jackson.databind.JsonNode` 的 MVC 请求 DTO 无法正常绑定树结构。
- **修复建议**：在 `batch-defaults.yml` / 自动配置中显式统一 JSON 栈（固定 `preferred-json-mapper=jackson2`，或全面对齐注册 Jackson 3 `JsonMapperBuilderCustomizer` 并迁移 MVC DTO 的 `JsonNode` 类型）。
- **验收标准**：真实 MockMvc HTTP 测试验证多格式 `Instant` 入参解析与 `ConfigBatchOperationRequest` JSON 树字段反序列化全部通过。

#### `BUG-1229-08` [P1 · Go SDK 协议断裂与误熔断] Go SDK 心跳请求字段名与服务端 DTO 不匹配（负载恒为 `0`），且 4xx 连续错误计数器在 2xx 成功后永不清零

- **代码位置**：
  - [`sdk/go/client/transport.go:135-140,257,497-516`](../../sdk/go/client/transport.go#L135-L140)
  - [`batch-common/src/main/java/io/github/pinpols/batch/common/dto/WorkerHeartbeatDto.java:18-35,59-64`](../../batch-common/src/main/java/io/github/pinpols/batch/common/dto/WorkerHeartbeatDto.java#L18-L35)
- **触发路径与影响**：Go SDK 心跳发送 `"inFlight"` 与 `"state"`，服务端 `WorkerHeartbeatDto` 读取 `"currentLoad"` 与 `"status"`（缺失时将 `currentLoad` 置 `0`），使 Orchestrator 永远看到 Go Worker 负载为 `0`；同时 `t.clientErrorCount` 在 2xx 成功分支（`500-501` 行）未归零，长期运行偶发 4xx 累计达阈值即误触发致命停机。
- **修复建议**：对齐心跳 JSON 字段为 `currentLoad` / `status` 并在 `sdk/contract` 增加请求体字段断言；在 2xx 响应时将 `clientErrorCount` 重置为 `0`。
- **验收标准**：`go test ./...` 与跨语言心跳契约回放测试全部通过。

#### `BUG-1229-09` [P1 · 配置快照机密泄漏] 配置发布（`ConfigRelease`）详情回读原样返回未脱敏 `configPayload` 明文凭据

- **代码位置**：[`batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/DefaultConsoleConfigApplicationService.java:156-166,605-647`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/DefaultConsoleConfigApplicationService.java#L605-L647)
- **触发路径与影响**：`toConfigReleaseResponse`（`615` 行）将 `entity.getConfigPayload()` 未经 `SecretMasking` 直接序列化返回，使拥有配置发布读取权限的用户可从历史快照读出通道密码/密钥明文。
- **修复建议**：在 `toConfigReleaseResponse` 及配置发布对比/导出回读出口统一执行 `SecretMasking` 递归脱敏。
- **验收标准**：接口测试验证配置发布详情与 Diff 响应中敏感字段全部掩码，且服务端内部版本回滚仍使用库内原值正常生效。

#### `BUG-1229-10` [P1 · 触发补跑并发竞态] `TriggerMisfirePendingMapper.xml` 将过渡态 `'APPROVED'` 等同于 `'EXECUTED'` 提前收敛 Misfire 与排期水位

- **代码位置**：[`batch-trigger/src/main/resources/mapper/TriggerMisfirePendingMapper.xml:175-196`](../../batch-trigger/src/main/resources/mapper/TriggerMisfirePendingMapper.xml#L175-L196)
- **触发路径与影响**：Console 审批补单先写 `'APPROVED'`、待 Trigger 成功落库 Outbox 后才变 `'EXECUTED'`。对账 SQL 匹配 `IN ('APPROVED', 'EXECUTED')` 会在两步之间或第二步瞬态失败时提前关闭 `workflow_misfire_pending`，导致未生成 Outbox 的补跑静默丢失。
- **修复建议**：仅以 `'EXECUTED'`（或存在已落库 `trigger_request`/`trigger_outbox_event`）作为收敛条件。
- **验收标准**：双连接集成测试验证 `'APPROVED'` 未落 Outbox 前对账不提前消费待办。

#### `BUG-1229-11` [P1 · Worker 导入/加工/分发数据正确性] 定长文件内存路径 `trim()` 破坏列偏移、`SqlTransformCompute` 重试幂等冲突与非数值水位线崩溃、分发回读失败重试后状态误判

- **代码位置**：
  - **11a**：[`batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/stage/PreprocessStep.java:280-286,337-347,587`](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/stage/PreprocessStep.java#L337-L347)
  - **11b**：[`batch-worker/process/src/main/java/io/github/pinpols/batch/worker/processes/sql/SqlTransformComputePlugin.java:373-379,768-777`](../../batch-worker/process/src/main/java/io/github/pinpols/batch/worker/processes/sql/SqlTransformComputePlugin.java#L373-L379)（对比 [`ProcessRuntimeKeys.java:25`](../../batch-worker/process/src/main/java/io/github/pinpols/batch/worker/processes/stage/ProcessRuntimeKeys.java#L25)）
  - **11c**：[`batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/stage/DispatchStageOutcome.java:66`](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/stage/DispatchStageOutcome.java#L66)
- **触发路径与影响**：
  1. `<16 MiB` 内存解码路径 `normalizeText` 调用 `normalized.trim()` 截断定长文件首行前导空格与末行尾随空格填充（`>=16 MiB` 流式路径不 `trim()`），且 `EncodingUtils.stripUtf8Bom` 未循环处理流短读；
  2. `SqlTransformComputePlugin.commitStaged` 对 `ON CONFLICT DO NOTHING` 模式仍强判 `publishedRows != expectedRows` 抛冲突异常，且 `queryMaxWatermark` 硬编码 `::numeric` 在时间戳/字符串水位线崩溃；
  3. `DispatchStageOutcome` 漏识别 `"DISPATCH_READBACK_MISMATCH"`，导致回读失败重试成功后仍误判文件失败。
- **修复建议**：去掉 `normalizeText` 的全文 `trim()` 并修复 `stripUtf8Bom` 循环读满 3 字节；`ON CONFLICT DO NOTHING` 模式放行 `0 <= publishedRows <= expectedRows` 并按水位线类型提取最大值；将 `"DISPATCH_READBACK_MISMATCH"` 纳入可恢复失败码。
- **验收标准**：定长首尾空格文件、含重复键的 `INSERT_IGNORE` 重试、时间戳水位线及回读失败后重试四组单测/集成测试全部通过。

#### `BUG-1229-12` [P1 · 容量调度优先级反转] `DefaultResourceScheduler` 与 `WaitingPartitionDispatchScheduler` 将优先级数值方向算反，高优作业排在低优之后且降级惩罚反变提权

- **代码位置**：
  - [`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/DefaultPriorityScheduler.java:14-16,35-43`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/DefaultPriorityScheduler.java#L14-L16)
  - [`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/DefaultResourceScheduler.java:186-190,384-410`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/DefaultResourceScheduler.java#L186-L190)
  - [`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/WaitingPartitionDispatchScheduler.java:85-90`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/WaitingPartitionDispatchScheduler.java#L85-L90)
- **触发路径与影响**：`DefaultPriorityScheduler` 约定 `1-3 HIGH / 4-6 MEDIUM / 7-9 LOW`（**数值越小优先级越高**），但 `resolveFairnessScore` 使用 `+ normalizedPriority * 1_000L`（数值越大分越高）、`_DEGRADED` 降级将 `effectivePriority` 设为 `1`（最高优值），且 `WaitingPartitionDispatchScheduler` 以 `priority` 降序（`.reversed()`）决胜，造成同档及平分时低优抢先派发。
- **修复建议**：公平分数改为 `+ (10 - normalizedPriority) * 1_000L`；`_DEGRADED` 置 `effectivePriority = 9`；候选比较器改为 `Comparator.comparingInt(WaitingDispatchCandidate::priority)` 升序。
- **验收标准**：单测验证 `priority=1..9` 公平分数严格递减、平分时 `1` 先于 `9`、降级任务落入队尾。

#### `BUG-1229-13` [P1 · 运维自愈脚本线上不可用] `scripts/ops/` 四支应急脚本存在路由 404、缺必填幂等头 400 及 `OFFSET` 翻页漏修 50% 失败记录

- **代码位置**：
  - [`scripts/ops/trigger-compensation.sh:60`](../../scripts/ops/trigger-compensation.sh#L60)（误请求 `/api/console/jobs/compensate` → `404`，真实路径为 `/api/console/jobs/compensations`）
  - [`scripts/ops/heal-drain-timeout.sh:50-56,111-113`](../../scripts/ops/heal-drain-timeout.sh#L50-L56)（调用 `/force-offline` 缺 `Idempotency-Key` → `400`）
  - [`scripts/ops/heal-retry-tasks.sh:109-148`](../../scripts/ops/heal-retry-tasks.sh#L109-L148)、[`scripts/ops/heal-retry-partitions.sh:107-146`](../../scripts/ops/heal-retry-partitions.sh#L107-L146)（改离 `FAILED` 状态后仍递增 `OFFSET += 50`，每轮漏跳 50% 待重试记录）
  - [`scripts/ops/manage-trigger.sh:112-128`](../../scripts/ops/manage-trigger.sh#L112-L128)（`pause-tenant`/`resume-tenant` 缺租户编码校验且 `require_secret` 先于 `DRY_RUN`）
- **修复建议**：修正 URL 与 `Idempotency-Key` 请求头；自愈查询改为 `id > last_id` 游标分页；补齐租户正则校验并前移 `DRY_RUN` 分支。
- **验收标准**：脚本桩测试验证四支脚本请求路径/头契约正确且多页失败记录 100% 收敛无遗漏。

---

### 4.3 P2 / P3 级（数据库回滚/授权同步、排水原子性、多语言 SDK 边界、分页过滤与脚本卫生）

| 编号 | 级别 | 领域 | 位置与问题描述 | 修复建议与验收标准 |
|---|---|---|---|---|
| **BUG-1229-14** | **P2** | 数据库迁移与运维 SQL | 1. [`scripts/db/rollback-workflow-single-job-promotion.sql:81-116`](../../scripts/db/rollback-workflow-single-job-promotion.sql#L81-L116) 删除托管壳 `workflow_definition` 前未检查/清理 `workflow_definition_version`、`scheduled_occurrence*` 等其余 8 张外键子表；<br>2. `V405` 新增表未登记至 [`scripts/db/platform-control-plane-grants.json`](../../scripts/db/platform-control-plane-grants.json)；<br>3. [`scripts/db/reset_platform_flyway_history.sh:1-22`](../../scripts/db/reset_platform_flyway_history.sh#L1-L22) 未接入 `destructive-ops.sh` 护栏，[`scripts/db/wipe-non-system-tenants.sql`](../../scripts/db/wipe-non-system-tenants.sql) 与 [`scripts/db/wipe-tenants.sql`](../../scripts/db/wipe-tenants.sql) 未纳入 `V347`–`V406` 新增表。 | 补齐回滚脚本全部 10 张子表处理、授权清单与清租户表清单，并为 `reset_platform_flyway_history.sh` 接入 `destructive-ops.sh`。 |
| **BUG-1229-15** | **P2** | Trigger 排水状态一致性 | [`batch-trigger/src/main/java/io/github/pinpols/batch/trigger/infrastructure/TriggerGracefulShutdown.java:117-134`](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/infrastructure/TriggerGracefulShutdown.java#L117-L134)：`startDraining`/`stopDraining` 先翻转内存 `drainState` 再调 Quartz `scheduler.standby()`/`start()`，Quartz 抛异常时未回滚内存标志位导致流量准入与调度器实际状态分裂。 | 在 `scheduler.standby()`/`start()` 异常分支回滚 `drainState` 与 `ReadinessState`，补充异常注入单测。 |
| **BUG-1229-16** | **P2** | 多语言 SDK 边界对齐 | `sdk/{python,ts,rust}` 上报超长 `errorMessage`（`>4KB`）时未统一在客户端侧安全截断，可能触发服务端 DTO 长度校验 `400` 导致终态回执丢失；同时需在 `sdk/contract` 补齐动态降并发指令与超长错误摘要一致性 fixture。 | 五语言 SDK 统一按契约上限截断 `errorMessage` 并新增 `sdk/contract` 跨语言 fixture 验证。 |
| **BUG-1229-17** | **P2** | Console 分页与审计索引 | 1. `ConsoleTenantApplicationService.listTenants` 在 SQL 分页后于 Java 内存过滤系统隐藏租户，导致 `total` 失真与单页不满；<br>2. `batch.file_audit_log` 缺少 `(tenant_id, id DESC)` / `(tenant_id, file_id)` 复合索引。 | 将隐藏系统租户条件推入 Mapper SQL `WHERE`；通过合规迁移补齐 `file_audit_log` 租户复合索引。 |
| **BUG-1229-18** | **P3** | 本地/模拟脚本卫生 | 1. [`scripts/sim/03-import-tenants.sh:24-31,45-58`](../../scripts/sim/03-import-tenants.sh#L24-L31) 使用固定 `/tmp/sim-console-login.json`、未转义 JSON 口令且退出未清理 `$COOKIE_JAR`；<br>2. [`scripts/dev/sonar-scan.sh:324`](../../scripts/dev/sonar-scan.sh#L324) 硬编码 JaCoCo `0.8.15`（[`pom.xml:574`](../../pom.xml#L574) 已为 `0.8.16`）。 | 改用 `mktemp` + `trap` 安全清理并安全构造登录 JSON；对齐 JaCoCo `0.8.16`。 |

---

### 4.4 已验证成立的核心系统不变量与排除项

以下高风险机制经逐行源码与现有单测核实，在基线 `f40fd2a4c` 下**实现严密、排除缺陷假设**：

1. **Trigger Outbox 原子领取、退避与 `"null"` 载荷防护**：单条 `UPDATE ... FOR UPDATE SKIP LOCKED ... RETURNING` 精确返回最新 `publish_attempt` 并保护退避期，JSON `"null"` 载荷带 `claimToken` 直接收敛 `GIVE_UP`（`BUG-1226-01/04` 无回退）。
2. **作业执行快照冻结公共组件（`JobExecutionSnapshotSupport`）**：启动、重跑、回放、等待分片预览与释放全链路统一校核冻结快照身份与版本（`#1693` 60/60 通过）。
3. **`V405` 定时单作业原地升格防双触发**：保留原 `workflow_definition.id` 与 `workflow_code`（Quartz `JobKey` 不变），新建托管壳固定 `MANUAL / schedule_enabled = FALSE` 并被调度查询排除。
4. **Daily CI 历史清洗基线回退（`BE-CI-1229-01`）**：[`scripts/ci/daily-validation-change-gate.py:135-159`](../../scripts/ci/daily-validation-change-gate.py#L135-L159) 已正确处理 `git merge-base --is-ancestor` 返回码 `>1` 自动回退全量（19/19 单测通过）。
5. **内部控制面 HMAC 签名与防重放、业务基表租户 RLS（9/9）与状态表写入口收口（4 边界）**：均经对应守护脚本与契约测试实跑验证通过。

---

## 五、三维交叉映射与分维度推进顺序

### 5.1 三维交叉映射表

| 工程域 | 系统问题（`BUG-*`） | 代码规约（`CONV-*`） | 治理控制缺口（`GOV-*`） | 独立关闭要求 |
|---|---|---|---|---|
| **Compose 生产部署与密钥** | `BUG-1229-01`（P0） | — | `check-production-overlay-safety.py` 扩展 Compose 校验 | 先修真实 Compose 覆盖层、`application.yml` 与发布预检，再补静态门禁防退化 |
| **数据库迁移 `V405`/`V406` 与灾备 SQL** | `BUG-1229-02`（P0）、`BUG-1229-06`（P1）、`BUG-1229-14`（P2） | — | `GOV-CI-02`（P1，PR Gate 补跑平台迁移 IT） | 脚本/Mapper 数据一致性修复与 PR 迁移集成测试补挂分别独立验收 |
| **Console RBAC / 配置 / AI 契约** | `BUG-1229-03`（P0）、`BUG-1229-07`（P1）、`BUG-1229-09`（P1） | `CONV-1229-01`、`CONV-1229-03`、`CONV-1229-04` | `GOV-CI-03`、`GOV-CI-04` | 认证吊销、脱敏与 Jackson 2/3 序列化按安全/契约集成测试关闭；OpenAPI 自测与增量路由按门禁回归关闭 |
| **多语言 SDK 与 Java SDK** | `BUG-1229-08`（P1 Go SDK）、`BUG-1229-16`（P2） | — | `GOV-CI-01`（Full Gate 纳入 `sdk/java`）、`GOV-CI-07` | Go SDK 协议/熔断修复后同步补 `sdk/contract` 双向断言与主干门禁触发 |
| **编排状态机、调度与异步触发** | `BUG-1229-05`（P1）、`BUG-1229-10`（P1）、`BUG-1229-12`（P1）、`BUG-1229-15`（P2） | `CONV-1229-05`（E2E 改走 Claim API） | — | 状态机级联与优先级公式修复后，E2E 用例切回真实 Claim/Report 闭环验证 |

### 5.2 分维度建议实施顺序

1. **第一优先级（立即阻断与 P0 高危 · `2026-12-31` 前）**：
   - `GOV-CI-05`：处置 `docs/governance/soft-gates.json` 的 `2026-12-31` 到期项，解除 `2027-01-01` 全仓提交/CI 硬阻断风险；
   - `BUG-1229-01`（Compose 生产 Profile 与密钥透传）、`BUG-1229-02`（`dr-drill.sh` 删库前置保护）、`BUG-1229-03`（Token 续期查库与账号角色变更吊销）、`BUG-1229-04`（`HttpTaskExecutor` 环境变量前缀白名单）。
2. **第二优先级（核心业务状态机、数据正确性、协议与应急脚本 · P1）**：
   - `BUG-1229-05`、`BUG-1229-12`、`BUG-1229-10`（编排双向取消、优先级方向、Misfire 收敛）；
   - `BUG-1229-06`、`BUG-1229-07`、`BUG-1229-09`（作业版本回滚/导入 CAS、Jackson 2/3 统一、`ConfigRelease` 回读脱敏）；
   - `BUG-1229-11`、`BUG-1229-08`、`BUG-1229-13`（Worker 定长/暂存/回读恢复、Go SDK 协议与 4xx 清零、`scripts/ops/*.sh` 修复）。
3. **第三优先级（P2/P3 收口、代码规约清账与 CI 门禁补强）**：
   - 先完成 `BUG-1229-14..18` 与 `CONV-1229-01..06`；
   - 再落地 `GOV-CI-01..04`、`GOV-CI-06..07`、`GOV-SEC-01` 并刷新 `docs/stats/*`（`GOV-DOC-01`）。

---

## 六、实际验证记录与未覆盖边界

### 6.1 本轮实际执行命令与结果

| 检查类别 | 实际执行命令 | 结果 | 说明 |
|---|---|---|---|
| **GitHub Actions 语法与安全** | `actionlint`；`.github/ci-tools/python/.venv/bin/zizmor .github/workflows .github/actions` | `actionlint`: **PASS**（0 错误）；`zizmor`: **0 high/medium**（43 low） | 供应链加固项记入 `GOV-SEC-01` |
| **Shell 脚本语法全扫** | `find scripts -name '*.sh' -print0 \| xargs -0 -n1 bash -n` | **PASS**（`119/119`） | 运行期接口/退出码问题由逻辑审查检出（`BUG-1229-02/13`） |
| **16 项 Python/Shell 工程治理门禁** | `check-java-suppression-registry.py`、`check-java-contract-governance.py`、`check-test-conventions.py`、`check-direct-config-key-access.py`、`check-java-logging-governance.py`、`check-java-lombok-injection.py`、`check-java-readability.py`、`check-java-text-block-style.py`、`check-guard-boundaries.py`、`check-java-governance-test-coverage.py`、`check-biz-table-tenant-rls.py`、`check-production-overlay-safety.py`、`check-config-governance.py`、`check-flaky-test-governance.py`、`check-script-governance.py`、`check-hardcoded-runtime-config.sh` | **PASS**（全部返回 `0`） | 验证现行代码在既有静态守卫覆盖范围内全部达标 |
| **软门禁到期拨测与统计快照校验** | `python3 scripts/ci/check-soft-gate-governance.py`（今日 `PASS`） vs `--today 2027-01-01`（**FAIL**）；`python3 scripts/ci/check-loc-snapshot.py`（**FAIL**）；`python3 scripts/ci/report-java-readability-inventory.py --check docs/stats/java-readability-inventory.md`（**FAIL**） | 今日 `PASS` / 跨年拨测与统计快照 **FAIL** | 实证复现 `GOV-CI-05` 与 `GOV-DOC-01` |
| **CI 守卫单测核查** | `python3 -m unittest scripts/ci/tests/test_daily_validation_*.py`（`19/19` **PASS**）；`python3 -m unittest scripts/ci/tests/test_openapi_approved_request_constraints.py scripts/ci/tests/test_openapi_skip_reason_cutover.py`（**FAIL**，19 例失败） | Daily 单测 **PASS**；被排除的 OpenAPI 守卫自测 **FAIL** | 实证确认 `BE-CI-1229-01` 已修复及 `GOV-CI-03` 损坏事实 |
| **文档结构、日期策略与引用检查** | `python3 scripts/ci/check-docs-structure.py`；`python3 scripts/ci/check-doc-timestamp-policy.py`；`python3 scripts/ci/check-code-doc-references.py`；`git diff --check -- docs/review/ docs/plans/todo-master.md` | **PASS** | 确认本报告、审查索引与待办总表零死链、零格式与日期违规 |

### 6.2 未运行与待外部环境验证边界

- **未运行 Maven 编译与 JUnit / Testcontainers 集成测试、五语言 SDK 实跑测试**：本轮为只读审查留档，后续修复须按模块执行测试先行与真实 PostgreSQL 集成回归。
- **未运行 Docker Compose `prod` Profile 实机拉起与完整 SIM 压测**：待 `BUG-1229-01` 修复后在容器环境下执行完整启动与冒烟验证。
- **未覆盖配对前端仓库 `batch-console`、桌面端 `batch-toolkit` 与 Staging / 生产集群环境**：跨仓联验与外部集群演练按 [`docs/plans/todo-master.md`](../plans/todo-master.md) 第二、三节推进。

## 七、本地整改复核（2026-12-29，基线 f40fd2a4c）

复核本地未提交差异。工作区有并行变更，以下证据仅对应所列路径和实现。建议先处理三项 P1，再复验发布、回滚和运行终止。

| 级别 | 位置 | 复核证据与验收条件 |
| --- | --- | --- |
| P1 | `scripts/db/rollback-workflow-single-job-promotion.sql:134` | 替换壳 ID 非空时引用不存在的 `batch.workflow_launch_capacity_wait`。容器 PostgreSQL 对第 82–136 行查询执行 EXPLAIN 返回 42P01。换成 V280 第 3 行创建的 `batch.workflow_launch_wait` 后可生成计划。补租户条件，并分别验证有等待记录时归档、无引用时清理。 |
| P1 | `WorkflowRunManagementApplicationService.java:452,474` | 级联终止忽略节点和子实例更新行数。父流程读取 PAUSED 子实例 v7，子实例并发恢复为 RUNNING v8，旧版本终止未命中，父流程仍写终态事件。按 JobInstanceMapper.xml 第 629、667 行 SQL 在 PG 临时表依次得到 UPDATE 1、UPDATE 0、RUNNING v8，已回滚。建议冲突时重读，仍活跃就回滚整笔或按统一锁序重新收敛。新增并发用例需断言最终状态和事件，现有测试仅验证调用。 |
| P1 | `scripts/deploy/compose-release.sh:284–291` | 宿主 local、env 文件 prod，校验返回 0，Compose 渲染部署覆盖层的 8 个服务均为 local。校验应取与实际部署相同的最终配置，拒绝冲突及非发布环境。补宿主覆盖、行尾注释和多 profile 用例。 |
| P2 | `sdk/python/src/batch_worker_sdk/dispatcher/dispatcher.py:684,739`、`sdk/rust/src/decide.rs:608` | 实测 5000 个补充平面字符经 Python 截取后仍占 10000 个 UTF-16 单元，Rust 3000 个占 6000，超过 TaskExecutionReportDto 第 35、39 行的 8192 和 4096。Rust 对已有 JSON 直接截断还会留下未闭合字符串。按 UTF-16 单元计长，在序列化前缩短消息，复验 JSON 可解析和 DTO 接受。Rust 仅验证函数输出。 |

本轮脚本定向测试 test_compose_release、test_detect_change_scope、test_dr_drill_rls_rebuild 共 58 项通过。未执行真实回滚、服务发布、双连接 Java 并发链路、完整 Maven 和多语言 SDK 集成测试。

## 八、报告与整改对照复核（2026-12-29，f40fd2a4c 工作区）

原报告第 4 节是问题清单。第 7 节的 01、05、14、16 仍未关闭。本节按 18 个 BUG 编号复核方向与缺口，工作区并行变更，未逐项运行集成验收。

| 结论 | BUG-1229 编号 | 证据与下一步 |
| --- | --- | --- |
| 方向合理 | 03、04、06、07、08、10、12、13、18 | 换票回查、凭据引用白名单、回滚空值与导入版本检查、双 Jackson 解析、Go 心跳字段与计数重置、补跑仅认 EXECUTED、优先级方向、运维脚本和模拟登录临时文件均有对应修改。仍需按原验收条件证明实际效果。 |
| P0 重新打开 | 02 | `scripts/db/backup/dr-drill.sh:223–236,260–266` 在原地恢复失败后仅保留残缺的恢复库，仍无条件清理容器 dump。未传 --backup-dir 时可能失去唯一副本。模拟 docker 失败并执行原脚本清理段，观察到 fails=1、KEEP=1 后仍请求删除临时目录。现有测试第 114–136 行止于函数返回。应在恢复与校验均成功后才清理，失败打印保留位置。另需验证跳过 ACL 后应用角色能否访问恢复库。 |
| 部分完成 | 09、11、17 | 09 的正常详情和差异已脱敏，但 DefaultConsoleConfigApplicationService.java:666–674 解析异常仍返回原值。JSONB 限制了坏数据场景，尚未复现实际泄露，建议失败时隐藏。11 的定长、冲突行数和派发修正有依据，水位线依赖目标列类型支持 max，需按允许类型运行 PG 用例。17 已下推分页过滤，索引先用典型查询计划确认收益。 |
| P2 并发缺口 | 15 | TriggerManagementController.java:82,87 可并发进入 TriggerGracefulShutdown.java:117–145。开启置位后暂停在 standby 前，关闭清位并执行 start，开启再执行 standby，最终准入开放而调度器停派。单个原子标志无法串行化整次操作。建议统一串行处理并补交错测试。源码推演，未实跑 Quartz。 |

### 治理与测试

- GOV-CI-01 的建议本身需要修正。按 [GitHub Actions 路径过滤规则](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax#onpushpull_requestpull_request_targetpathspaths-ignore)，混合包含和排除应使用 paths。full-ci-gate.yml:36–37 在 paths-ignore 内反选 Java SDK 缺少可靠依据，建议只列明确排除的四个非 Java 目录，用仅改 Java SDK 的 push 验证。
- GOV-CI-05 调整了期限，仍须分别跟踪三个控制项。BUG-1229-14 的 V405 表由迁移和回滚脚本使用，未发现运行时 Mapper 消费，撤回直接补运行时授权的建议。
- CONV-1229-05 使用应用服务 claim 比直写状态更符合业务流程，尚未覆盖 HTTP。CONV-1229-06 中 ShellTaskExecutorTest.java:273–278 轮询反复发送 cancel，不能证明一次取消生效。应等进程就绪后仅取消一次，再等待结果。

本轮只读查询 PostgreSQL 目录并模拟脚本命令，未执行删库、恢复、真实发布或远端 CI。

## 九、二次整改、#1693 主干 CI 故障修复与定向容器验证（2026-12-29）

针对第七、八节复核发现的全部 9 项缺陷（1 P0、3 P1、4 P2、1 P3）、`CONV-1229-05/06`、`GOV-SEC-01` 以及 `main@3dff3b1`（`#1693`）Full CI run `52429083275` 的双分片失败，本轮已完成代码修复与分级验证：

### 9.1 已修复缺陷与 `#1693` 失败根因

| 类别 | 项 | 修复摘要 |
| --- | --- | --- |
| P0 | `BUG-1229-02` | `scripts/db/backup/dr-drill.sh` 仅在 `fails == 0 && KEEP != 1` 时删除 `$INDB_DIR`，失败保留并输出 `${PG_CONTAINER}:${INDB_DIR}`；新增 `test_dr_drill_rls_rebuild.py` 回归测试。 |
| P1 | `BUG-1229-05` | `WorkflowRunManagementApplicationService` 级联收敛节点与子 `job_instance` 补齐 CAS 0 行重读重试（`MAX_CASCADE_CAS_ATTEMPTS=3`），未能收敛时抛 `STATE_CONFLICT` 回滚整笔事务且阻断 `workflowTerminalOutboxService.writeTerminalEvent`；补齐并发重试与持续冲突阻断单测。 |
| P1 | `BUG-1229-14` | `scripts/db/rollback-workflow-single-job-promotion.sql` 修正错误表名为 `batch.workflow_launch_wait` 并补租户过滤；撤回 V405 非运行时表授权建议。 |
| P1 | `BUG-1229-01` | `scripts/deploy/compose-release.sh` 统一按 Compose 环境变量优先级校验，拦截宿主/文件冲突、行尾注释、空 token（含尾逗号）及非发布 profile；本机 Docker Compose `--profile *` 实测 8 服务均渲染为 `prod`。 |
| P2 | `BUG-1229-16` | Python（`dispatcher.py`）与 Rust（`decide.rs`）改为 UTF-16 代码单元计长，Rust 对 `{"code":...,"message":...}` 保持合法 JSON 截断，补补充平面字符回归。 |
| P2 | `BUG-1229-15` | `TriggerGracefulShutdown` 增加 `drainLock` 串行化 `startDraining`/`stopDraining` 并补并发交错测试。 |
| P2 | `BUG-1229-09` | `DefaultConsoleConfigApplicationService#safeMaskSensitiveJson` 对损坏 JSON 改为 fail-closed 返回 `{"redacted":true,"reason":"malformed_json"}`（Diff `payloadA/B` 置 `null`）。 |
| P2 | `GOV-CI-01` | `full-ci-gate.yml` `paths-ignore` 改为显式列出 4 个非 Java SDK 目录 `sdk/{go,python,rust,typescript}/**`。 |
| P2/P3 | `CONV-1229-05/06`、`GOV-SEC-01` | `TriggerAsyncLaunchFullChainE2eIT` 改为真实 `claim` + `applyTaskOutcome`；全仓测试 `Thread.sleep(` 84→0，`ShellTaskExecutorTest` 改为就绪后单次 `cancel()`；3 个 CI 工作流 7 处二进制下载补齐官方 `sha256sum -c -` 校验。 |
| `#1693` CI 双分片 | `01 Orchestration & Core` + `06 Console API` | ① `WorkflowSingleJobPromotionMigrationIntegrationTest` 补齐前置 `START->JOB->END` 节点边并新增 PAUSED/多节点守卫回归；② `JobMonitoringPolicyMapperIntegrationTest` 手工 DDL 补齐 `biz_type`/`dag_enabled` 列。 |

### 9.2 分级实跑验证证据（区分单测 / 本机容器 PG 17.11 集成 / 未验证项）

- **全模块单元测试**：`batch-common`（830/830）、`batch-trigger`（310/310）、`batch-orchestrator`（2,441/2,441）、`batch-console-api`（2,881/2,881，含 `PositionalArgsConventionTest` 修复后复测 56/56）、`batch-worker-{core,import(421),export,process,dispatch,atomic}`、`batch-worker-sdk` 全部通过；`batch-e2e-tests`（101 文件）`test-compile` 通过；Rust（87/87）、Go、TypeScript（182/182）、Python UTF-16 截断及 CI 脚本单测（`test_compose_release` + `test_dr_drill_rls_rebuild` 20/20、其余定向 66/66）全部通过。
- **本机 OrbStack Docker + PostgreSQL 17.11 定向集成测试（未跑全量重 E2E）**：
  - `batch-orchestrator`：`WorkflowSingleJobPromotionMigrationIntegrationTest`（1/1）、`CompensationFailureRecoveryIntegrationTest`（9/9）、`LocalFlywayPlatformMigrationsIntegrationTest`（13/13）、`WorkflowRunRerunSnapshotIntegrationTest`、`WorkflowFrozenPartitionPlanIntegrationTest`、`ReplayExecutionIdentityIntegrationTest`、`ResourceAdmissionConcurrencyIntegrationTest` 全部通过。
  - `batch-console-api`：`JobMonitoringPolicyMapperIntegrationTest`（5/5）、`JobDefinitionVersioningIntegrationTest`、`ConsoleJobDefinitionMutationIntegrationTest`、`TenantConfigInitCommitOutcomeIntegrationTest`、`ConsoleTotpConcurrencyIntegrationTest`、`WebhookDeliveryLogTenantReferenceIntegrationTest`（合计 30/30）、`ConsoleTenantConfigPackageExcelUploadIntegrationTest`、`JobCodeExcelImportIntegrationTest`、`ConsoleJobDefinitionAuthenticatedJourneyIntegrationTest`、`TenantConfigBatchInitStrictAtomicityIntegrationTest`、`ConsoleHttpIntegrationTest`、`TenantWipeScriptsIntegrityIntegrationTest`（合计 89/89）全部通过。
  - `batch-trigger`：`TriggerMisfirePendingMapperIntegrationTest`（13/13）通过。
  - `batch-worker-process`：`SqlTransformComputePluginIntegrationTest`、`PlatformProcessInvocationFenceIntegrationTest` 全部通过。
- **静态门禁与格式**：`spotless:apply`/`check`（17/17）、`actionlint`、`bash -n`（全量 `scripts/**/*.sh`）、`check-java-readability.py`、`check-java-fqn-diff.py --base-ref HEAD`、`check-test-conventions.py`、`check-dependency-boundaries.py`、`check-production-overlay-safety.py`、`check-config-governance.py`、`check-script-governance.py`、`check-java-governance-test-coverage.py`、`check-soft-gate-governance.py`（今日与 `2027-01-01`）全部通过。
- **明确未验证项（需 CI / Staging / 外部环境闭环）**：
  - 完整 E2E 套件（含 `TriggerAsyncLaunchFullChainE2eIT` 真实 HTTP/Kafka 实跑）未在本机执行，留待 CI 验证；
  - 真实 Compose PG 执行 `dr-drill.sh` 全流程及 `--no-owner --no-privileges` 恢复后应用角色 ACL 验证；
  - `WorkflowRunManagementApplicationService` 双连接真实 PG 并发终止交错集成验证；
  - `batch.file_audit_log` 真实样本 `EXPLAIN ANALYZE` 评估（暂未新增索引迁移）；
  - `test_openapi_approved_request_constraints.py`（需 CI `oasdiff 1.32.1`）与 `GOV-CI-05` 3 项软门禁到期前升级硬门禁；
  - 生产/Staging 集群真机拉起 `prod` Profile 冒烟与全量 Full CI 复核。

## 十、第三次复核（2026-12-29，f40fd2a4c 本地差异）

复核第九节所列九项。六项原整改路径有源码或定向证据，三项仍有反例。建议暂缓合并。

| 等级 | 项目 | 反例与处理 |
| --- | --- | --- |
| P1 | BUG-1229-16 Python | `sdk/python/src/batch_worker_sdk/dispatcher/dispatcher.py:684,735` 重命名常量后失败上报仍读取未定义的 _MAX_MESSAGE_CHARS。仓库虚拟环境执行 tests/test_dispatcher.py 得到 23 passed、3 failed、4 errors（含清理阶段）。普通失败、异常、取消均未发出预期报告。临时副本仅替换为 _MAX_MESSAGE_UTF16_UNITS 后 26/26 通过。 |
| P1 | BUG-1229-02 灾备 | `scripts/db/backup/dr-drill.sh:117–123,137–144,248–267` 已保护显式恢复失败。模拟恢复前后 q_file 均返回 1 且输出为空，原函数把三个空值对比全判为成功，fails=0，仍发出删除容器备份的命令。基线查询失败应在重建前中止，恢复后查询失败应计失败并保留备份。仅用替身模拟，无真实删库。 |
| P2 | BUG-1229-16 Rust | `sdk/rust/src/decide.rs:608–615,759–770` 编译原函数验证，同一补充平面字符重复 3000 次，直接字符可通过，JSON 转义代理对却使解析返回 None，退回按文本切割，产物在第 4093 列出现无效转义。需解码代理对并对最终 JSON 做解析与长度双重断言。 |
| P2 | BUG-1229-01 部署 | `scripts/deploy/compose-release.sh:293–300,325` 已拦截宿主 local 与文件 prod 冲突。但 p r o d 会被校验器删空格后接受，Compose 渲染八个服务仍为原值。带引号的 "prod" 后加空格与行尾注释时脚本拒绝，Compose 实际得到 prod。应按最终渲染值校验。 |

其余六项为工作流子作业 CAS 冲突重读及回滚、回滚 SQL 表名与租户限定、排水串行化、异常脱敏、CI 显式排除四个 SDK 目录和 Shell 单次取消。容器 PG 已对回滚引用查询执行 EXPLAIN 成功，发布与灾备脚本测试 20/20 通过。未重跑完整 Maven、真实双连接终止交错、灾备恢复、服务部署和远端 CI。第九节的 Python 截断函数验证不能覆盖调度器失败上报。

### 10.1 第三次复核 4 项问题一次性整改与验证（2026-12-29）

| 等级 | 项目 | 修复与实测证据 |
| --- | --- | --- |
| P1 | `BUG-1229-16` Python | `sdk/python/src/batch_worker_sdk/dispatcher/dispatcher.py:684` 将未定义常量 `_MAX_MESSAGE_CHARS` 修正为 `_MAX_MESSAGE_UTF16_UNITS`；使用仓库 Python 虚拟环境依赖执行完整 `pytest sdk/python/tests/`：**531 passed, 5 skipped, 0 failed**（含 `tests/test_dispatcher.py` 26/26 全部通过，覆盖普通失败、异常、取消与超长截断完整上报链路）。 |
| P1 | `BUG-1229-02` 灾备 | `scripts/db/backup/dr-drill.sh` 新增 `capture_baseline_metric`（基线或 `database-exists` 查询非零/空值立即 `|| exit 1` 在删库前中止）与 `verify_restored_metric`（恢复后查询非零/空值计 `fails+1`、`KEEP=1` 并拒绝空值等值误判）；`test_dr_drill_rls_rebuild.py` **8/8 通过**（新增基线失败中止与恢复后查询失败保留备份两项回归）。 |
| P2 | `BUG-1229-16` Rust | `sdk/rust/src/decide.rs` 的 `read_json_string` 补齐 RFC 8259 UTF-16 代理对（`\uD800..\uDBFF` + `\uDC00..\uDFFF`）解码并拒绝孤立代理项，`parse_code_message_json` 收紧逗号/尾字符语法，`build_result_summary_json` 兜底超长 `code`；`cargo test --lib` **88/88 通过**（含 `\\uD83D\\uDE80` × 3,000 代理对截断后合法 JSON 与 UTF-16 `<=4096` 双重断言）。 |
| P2 | `BUG-1229-01` 部署 | `scripts/deploy/compose-release.sh` 的 `validate_release_env_profile` 改为 Compose 等价引号与行尾 `#` 注释解析、禁用删除 token 内部空格（拒绝 `p r o d`、`prod#notcomment`、`"prod" bogus`；放行 `"prod" # comment`、`'prod' # comment`、`"prod,metrics" # trailing`），并在真实 `docker compose config --format json` 可用时对每个服务的最终渲染值二次校验；`test_compose_release.py` **15/15 通过**，且本机 OrbStack 真实 `docker compose --profile * config --format json` 8 组矩阵用例 **8/8 一致通过**。 |

## 十一、第四次复核（2026-12-29，f40fd2a4c 本地差异）

第 10.1 节四个原反例已通过。失败上报不再引用旧常量，灾备基线失败中止、恢复后查询失败保留备份，Rust 代理对可解析，发布校验拒绝内部空格并接受引号后注释。扩展检查仍有以下三项。

| 等级 | 位置与证据 | 验收建议 |
| --- | --- | --- |
| P1 | `scripts/deploy/compose-release.sh:272–280,408–421,687–695,860–867` 在生成发布覆盖文件、设置 COMPOSE_ARGS 之前读取默认项目，渲染失败也会继续。实际参数只执行 config --quiet。使用仓库模拟 Docker，默认项目返回 staging、带 --env-file 的目标项目返回 local。migrate 仍返回 0，记录了 pull 与 run。现有 test_compose_release.py:212 的替身未区分两组参数。 | 保留文件预检，在生成各自覆盖文件后用完整参数校验目标项目，失败或缺服务应停止。通过标准输入或文件描述符传递渲染内容，避免把含凭据的完整配置放在进程参数中。验证失败时不得执行拉取、迁移或启动。 |
| P2 | `sdk/rust/src/decide.rs:608–615,702–743` 有效 JSON 中增加 count 数值字段后，专用解析器拒绝该结构，回退为截断整段文本。实测 5000 字符消息输出无法解析。 | 支持的结构应保持可解析，其他结构改用有效 JSON 摘要或显式拒绝。仅验证请求构造函数。 |
| P2 | `sdk/python/src/batch_worker_sdk/dispatcher/dispatcher.py:760–775` 仅缩短 message。SdkTaskResult.fail 传入 1000 个汉字的自定义错误码，空消息摘要仍有 6027 个 UTF-16 单元，超过 4096 限制。 | 为错误码设置合理上限，并按序列化后总长度进行断言。未实测服务端 HTTP。 |

本轮实跑 Python 调度器 26/26、Rust 离线测试 102/102、发布及灾备脚本 23/23。未执行真实部署、灾备删库恢复、完整 Maven 或远端 CI。

### 11.1 第四次复核 3 项问题整改与验证（2026-12-29）

| 等级 | 项目 | 修复与实测证据 |
| --- | --- | --- |
| P1 | `BUG-1229-01` Compose 目标项目校验顺序 | `scripts/deploy/compose-release.sh` 拆分文件预检（`validate_release_env_profile`）与目标项目渲染校验（`validate_rendered_compose_profiles`）：在 `render_overlay` + `compose_args` 之后、`pull`/`run`/`up` 之前执行 `docker compose "${COMPOSE_ARGS[@]}" config --format json` 并经标准输入管道传入 Python 校验（不通过进程参数传递含凭据的渲染配置）；渲染失败、输出为空、缺必需服务（`activate_manifest` 核对全部 8 个后端服务，`migrate_command` 核对 `orchestrator`）或任意服务含非法/非生产 profile 均立即阻断。`test_compose_release.py`（含默认项目 `staging` / 目标项目 `local` 分叉、缺服务、渲染失败回归，均断言零 `pull`/`run`/`up`）与本机 OrbStack 真实 `docker compose --profile apps --profile replica` 8 服务管道校验全部通过。 |
| P2 | `BUG-1229-16` Rust 通用 JSON 截断 | `sdk/rust/src/decide.rs` 新增 RFC 8259 递归值跳过器 `skip_json_value` 与通用对象解析 `parse_json_object_code_message` / `is_valid_json_value`：含额外数值/布尔/嵌套字段或任意结构的超长 JSON 均安全输出合法 `{"code":...,"message":...}` 摘要且严格 `<= 4096` UTF-16 单元；`fit_escaped_code` 对超长 `code` 按序列化后 UTF-16 长度二分截断至 `<= 512`。`cargo test --offline` **103/103 通过**（89 单测 + 1 常量对齐 + 4 契约 + 9 运行时）。 |
| P2 | `BUG-1229-16` Python 超长错误码 | `sdk/python/src/batch_worker_sdk/dispatcher/dispatcher.py` 新增 `_fit_summary_code`（按 `json.dumps({"code":..., "message": ""})` 的 UTF-16 长度二分约束在 `<= 512`），确保含 1000 汉字/emoji 的自定义错误码序列化后 `resultSummary` 严格 `<= 4096` UTF-16 单元且合法 JSON；完整 `pytest sdk/python/tests/` **532 passed, 5 skipped, 0 failed**（含 `tests/test_dispatcher.py` 27/27 及 `httpx_mock` 真实失败上报链路回归）。 |

---

## 十二、PR `#1694` 首轮 CI 实跑反馈与收口修复（2026-12-29）

PR `#1694` 首轮 GitHub Actions 运行（40+ 作业）中，`00b/01/03`、`CodeQL`、`Security Scan`、`Workflow lint`、`Go/Java/TS/live transport SDK` 以及 `Unit & IT / 01、03、04、05、06a、06b、07、08` 全部通过（确认 `#1693` 双分片已彻底修复），共检出 4 处根因并已全部定位、复现与修复：

| CI 作业 | 根因 | 修复与本地复验 |
| --- | --- | --- |
| `Checks / 02 Supply Chain` (`PR_SBOM_SYNC`) | `CONV-1229-06` 新增 `awaitility` 依赖后未同步入库 SBOM 快照 | 执行 `./mvnw -q -P compliance cyclonedx:makeAggregateBom -DskipTests` 并同步 [`docs/compliance/sbom.json`](../compliance/sbom.json)。 |
| `SDK tests / Python contract (3.12 / 3.14)` | Ruff 拦截 10 处全角标点与函数内导入（`RUF002`/`RUF003`/`PLC0415`）及 2 文件格式差异 | 清理 `dispatcher.py` / `test_dispatcher.py` 标点与顶层导入；本地 `ruff check`、`ruff format --check`、`mypy src`（68 文件 0 错误）与 `test_dispatcher.py`（27/27）全绿。 |
| `SDK tests / Rust contract` | `sdk/rust/src/decide.rs` 新增测试 3 处换行未过 `cargo fmt --check` | 执行 `cargo fmt`；本地 `cargo fmt --check` 与 `cargo test --offline`（103/103）全绿。 |
| `Unit & IT / 02 Orchestration Recovery` | `JobNodeDispatchIntegrationTest` 13 项暴露两层问题：① `convergeNodeRunToFailed` 遗漏 `duration_ms` 违反 `NOT NULL`；② 同事务内级联终止子 `job_instance` 反向获取 `instanceAdvisoryLock`，与 Worker 回报链路（`instanceAdvisoryLock → settlementFenceShared → workflow_run FOR UPDATE`）形成真实 AB-BA 死锁超时，且违背 R11 批日 `IN_FLIGHT` 结算不变量（在途 Worker 未停止前子 `job_instance` 须保持活跃）。 | 调整 [`WorkflowRunManagementApplicationService.java`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/WorkflowRunManagementApplicationService.java) 保留 R11 锁序与批日不变量，在 `flipToTerminated` 事务提交后（`afterCommit`）向关联子作业下发协作取消信号（`requestCancelByInstance` 设置 `cancel_requested = true`）；反向「单取消子 `JobInstance` 推进父工作流」完整保留。本地 OrbStack PostgreSQL 17.11 复跑 `WorkflowRunManagementApplicationServiceTest`（5/5）+ `JobNodeDispatchIntegrationTest` 5 组 13 项终止集成测试 **18/18 全部通过**。 |
