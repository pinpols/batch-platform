# Flyway 平台库基线重整与表结构瘦身方案

2026-12-31 · BE-DB-1231 · 当前待做（方案已拍板，尚未开始代码与 DDL 实施）。基线为后端 `fd0472806`（`main`）的 [`db/migration/`](../../db/migration/)（`V1`–`V406` 共 406 个迁移文件）、[`fresh-platform-schema-manifest.sha256`](../../batch-orchestrator/src/test/resources/db/fresh-platform-schema-manifest.sha256)（PostgreSQL 19 实库 12,964 条目录对象摘要）与 [`fresh-platform-migration-seed-manifest.jsonl`](../../batch-orchestrator/src/test/resources/db/fresh-platform-migration-seed-manifest.jsonl)（82 条迁移种子与空回填目标清单）。项目尚未正式投产上线，具备一次空库切换窗口；工程上严禁将「Flyway 基线等价重整」与「表结构语义改动」混入同一提交，拆分为 **PR-1（纯结构与种子 100% 等价收口 `V1`–`V12`）** 与 **PR-2（定向执行 `1 + 2 + 3a + 3b` 四项表结构瘦身与类型统一）** 两步独立交付。

---

## 一、背景与源码复核结论

### 1.1 当前基线现状

- 平台库 `db/migration/` 已累计演进至 `V406`（含中途建表又在 `V347` 退役的 9 张表、先建普通表再在 `V172`/`V173` 改名切换月分区的历史搬迁过程、多次约束先删后加与列注释后补脚本），新环境空库初始化需顺序回放 406 个历史脚本。
- 业务库 `biz.*` 权威 DDL 单源位于 [`scripts/db/business/create_biz_tables.sql`](../../scripts/db/business/create_biz_tables.sql) 及配套 RLS 脚本（非 Flyway 托管），本方案保持平台库与业务库既有职责边界不变。
- 基于 PostgreSQL 19 实库目录盘点，当前 190 张平台逻辑表（含 `batch`、`archive`、`quartz`）整体结构健康：0 处重复索引、0 张无主键表、表与关键列注释 100% 覆盖。

### 1.2 实施前复核识别的阻断风险与事实纠偏

1. **测试与 Maven 打包对历史 `Vxxx` 版本号存在硬耦合（PR-1 必须同批解耦，并非零测试改动）**：
   - [`batch-worker/core/pom.xml`](../../batch-worker/core/pom.xml) 显式打包 `V96__worker_report_outbox.sql` 与 `V360__worker_report_outbox_delivery_identity.sql` 作为测试夹具；
   - 12 个集成测试类通过 `ClassPathResource` 或 `Path.of` 直接加载单个历史迁移文件（`V6`/`V19`/`V124`/`V224`–`V229`/`V234`/`V330`/`V351`/`V353`–`V357`/`V378`）；
   - 4 个迁移集成测试类（`LocalFlywayPlatformMigrationsIntegrationTest`、`BatchDaySqlMigrationsIntegrationTest`、`SecretPayloadMigrationIntegrationTest`、`WorkflowSingleJobPromotionMigrationIntegrationTest`）硬编码了 `.target("29" / "209" / "286" / "346" / "369".."394" / "404")` 检验历史单步增量过程。
2. **五道 CI 静态与契约门禁的适配要求**：
   - **Flyway 防篡改门禁** [`scripts/ci/validate-flyway-schema.sh`](../../scripts/ci/validate-flyway-schema.sh)：默认将相对 `BASE_REF` 删除或改写的已提交 `V*.sql` 判为 `SQL` checksum 漂移并阻断 PR，需引入显式受控的基线纪元（Epoch）声明机制而非关闭门禁；
   - **Squawk 在线 DDL 安全门禁** [`scripts/ci/check-migration-safety.sh`](../../scripts/ci/check-migration-safety.sh)（规则见 [`.squawk.toml`](../../.squawk.toml)）：禁止直接粘贴 `pg_dump` 默认拆出的表外 `ALTER TABLE ... ADD CONSTRAINT ... UNIQUE / CHECK`（会触发 `disallowed-unique-constraint` 与 `constraint-missing-not-valid`），所有 `PRIMARY KEY`、`UNIQUE`、`CHECK` 必须内联在 `CREATE TABLE (...)` 中；
   - **注释同置门禁** [`scripts/ci/check-db-comment-coverage.sh`](../../scripts/ci/check-db-comment-coverage.sh)：要求新建表的 `COMMENT ON TABLE` 及关键列的 `COMMENT ON COLUMN` 必须与 `CREATE TABLE` 位于**同一个** `V*.sql` 文件内，禁止拆分为独立的全局注释文件；
   - **破坏性操作预算门禁** [`scripts/ci/baselines/destructive-ops-baseline.json`](../../scripts/ci/baselines/destructive-ops-baseline.json)：删除旧 `V14`–`V393` 后必须同步移除已失效的历史 `database-drop` / `database-delete` 豁免条目；
   - **变更日志同步门禁** [`scripts/ci/check-changelog-sync.py`](../../scripts/ci/check-changelog-sync.py)：触及 `db/migration/` 必须同步 `CHANGELOG.md` 或新增 `docs/changelog.d/<slug>.md`；若 PR-2 同步修订 `docs/architecture/adr/ADR-028-sensor-wait-node.md`，还须同步 [`docs/changelog.md`](../changelog.md)。
3. **动态月度滑窗分区不可固化为静态月份名**：
   - `outbox_event`、`job_instance`、`console_usage_daily` 依赖 `date_trunc('month', CURRENT_DATE)` 动态创建 `[-23..12]` 共 36 个月分区与 `DEFAULT` 分区，`LocalFlywayPlatformMigrationsIntegrationTest` 通过 `RollingMonthCatalogNormalizer` 按会话当月归一化比对哈希；基线必须保留动态 `DO $$` 建分区块，禁止写死某一日导出的静态年月表名。
4. **源码事实纠偏**：
   - `batch.shedlock` 当前在 `V30__create_shedlock.sql` 与 [`ShedLockProviderFactory.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/ShedLockProviderFactory.java) 中均为 `TIMESTAMP WITHOUT TIME ZONE`，而 [`deploy/docker/postgres/init/002-batch-shedlock.sql`](../../deploy/docker/postgres/init/002-batch-shedlock.sql) 为 `TIMESTAMPTZ`，Docker 初始化库与纯 Flyway 库已存在列类型漂移；
   - `batch.job_definition` 上的 `schedule_type`、`schedule_expr`、`trigger_mode` 仍被后端 `JobDefinitionView`、Excel 配置包导入校验（`CronExpressionFormatRule`）、作业版本快照、OpenAPI 及配对前端 `batch-console`（`JobDefinitionList.vue`、`jobEditFormTypes.ts`）消费，不属于可顺手删除的死列。

---

## 二、5 类表结构体检项裁定矩阵

| 编号 | 体检项 | 现状与源码证据 | 裁定状态 | 归属阶段与理由 |
| --- | --- | --- | --- | --- |
| **1** | `shedlock` 与 `idempotency_record` 时间列统一 `TIMESTAMPTZ` | `V30` + `ShedLockProviderFactory` 为 `TIMESTAMP`，`002-batch-shedlock.sql` 为 `TIMESTAMPTZ`；`V38` `idempotency_record.created_at` 与 `IdempotencyRecordMapper.xml` 注释为 `TIMESTAMP`，其余全库均为 `TIMESTAMPTZ` | **已拍板实施（P1）** | **PR-2**：消除 Docker init 与 Flyway 空库列类型漂移，统一数据库会话时区语义 |
| **2** | 22 张 `archive.*_archive` 冷表剥离热表 Sequence 默认值 | `archive.*_archive.id` 因历史 `LIKE ... INCLUDING DEFAULTS` 仍挂载 `DEFAULT nextval('batch.*_id_seq')`，归档写入均显式携带原热表 `id` | **已拍板实施（P2）** | **PR-2**：保留 `id BIGINT NOT NULL` 无默认值，防止手工/异常漏传 `id` 时静默消耗热表序列 |
| **3a** | 退役存量升格过渡审计表 `workflow_single_job_promotion_log`（原 `V405`） | `src/main` 零引用，仅服务于上线前存量单作业定时工作流原地升格与 `rollback-workflow-single-job-promotion.sql` | **已拍板实施（P2）** | **PR-2**：未投产新库初始即遵循方案 B 纯工作流持有调度，无需保留存量迁移审计表与回滚脚本 |
| **3b** | 退役历史渠道兼容列 `file_record.legacy_channel_fallback`（含冷表镜像） | 原 `V378` 用于区分升级前无 `arrival_channel_code` 的旧文件；全新库恒为 `false`，成为死分支 | **已拍板实施（P2）** | **PR-2**：一并清理热/冷表列、4 处 Mapper XML、`SensorFileArrivalView`、`FileArrivalSensorPolicy`、5 个测试及关联文档 |
| **3c** | 剥离 `job_definition` 旧调度字段 | 后端视图/配置包/版本快照与配对前端 `batch-console`、OpenAPI 仍在读写 | **不做（剔除本轮）** | 属于跨双仓与导入导出模板契约专项，禁止混入数据库基线整理 |
| **4** | 宽表拆分与 `_p_` 历史约束/索引重命名 | `uk_job_instance_p_dedup`、`uk_outbox_event_key` 等约束名被应用冲突识别与 SQL 隐性依赖 | **不做（剔除本轮）** | 基线直接建最终态分区表即可，保持表结构与约束/索引名不变，避免无收益破坏应用契约 |
| **5** | 其余 ~99 张 `batch.*` 控制面表批量开启 `FORCE RLS` | 控制面大量后台调度/清理线程跨租户扫描，无 `app.tenant_id` 会话上下文时强开 RLS 会导致静默漏扫 | **不做（剔除本轮）** | 保持现有经验证的 43 张表 RLS 策略不变；后续扩面须逐表核对角色与连接池 GUC 生命周期 |

---

## 三、分阶段实施方案

### 3.1 第一步（PR-1）：纯结构与种子 100% 等价基线重整（`V1`–`V12`）

#### A. `V1`–`V12` 领域基线划分

按外键拓扑依赖由底向上划分为 12 个自包含脚本，直接声明最终态对象（零历史废弃表、零先建后删、零表重命名搬迁）：

| 版本文件 | 领域范围 | 关键对象与约束要求 |
| --- | --- | --- |
| `V1__baseline_extensions_and_schemas.sql` | 扩展、Schema 与通用基础函数 | `batch`、`archive`、`quartz` schema 及注释、扩展、通用触发器辅助函数 |
| `V2__baseline_tenant_and_rbac.sql` | 租户、认证、RBAC 与控制面账号 | `tenant`、`console_user_account`、`console_external_identity`、`console_auth_*`、`api_key` 等及同文件注释 |
| `V3__baseline_calendar_window_and_resource_config.sql` | 日历、窗口、队列、配额与参数底座 | `business_calendar`、`calendar_holiday`、`batch_window`、`resource_queue`、`resource_tag`、`tenant_quota_*`、`system_parameter`、`batch_runtime_default_parameter`、`step_registry`、`tenant_configuration_revision` |
| `V4__baseline_job_and_workflow_definitions.sql` | 作业定义、版本快照与工作流定义图 | `job_definition`、`job_definition_version`、`job_dependency`、`workflow_definition`、`workflow_definition_version`、`workflow_node`、`workflow_edge`、`file_template_config`、`file_channel_config` |
| `V5__baseline_quartz_and_trigger_scheduling.sql` | Quartz 存储与 Trigger 调度账本 | `quartz.qrtz_*`、`trigger_request`、`trigger_runtime_state`、`trigger_outbox_event`、`trigger_misfire_pending`、`trigger_launch_recovery`、`scheduled_occurrence*`、`expected_work_occurrence`、`readiness_wait`、`external_event_delivery` |
| `V6__baseline_execution_runtime_and_partitions.sql` | 作业/工作流/Pipeline 运行态与月分区 | `workflow_run`、`workflow_node_run`、`workflow_launch_wait`、`job_instance`（含 `CURRENT_DATE` `[-23..12]` 月分区 + `DEFAULT`）、`job_step_instance`、`job_partition`、`job_task`、`job_execution_log`、`pipeline_instance`、`pipeline_step_run`、`outbox_event`（含动态月分区）、`worker_registry`、`worker_report_outbox`、`waiting_partition_scan_cursor` |
| `V7__baseline_file_and_bundle_governance.sql` | 文件到达、Bundle、投递、行错与对账 | `file_record`、`file_bundle*`、`file_dispatch_record`、`file_error_record`、`file_audit_log`、`import_ingress_scan_*`、`data_quality_*` |
| `V8__baseline_alert_notification_and_observability.sql` | 告警、通知、Webhook、SLA 与诊断观测 | `alert_event`、`alert_routing_config`、`alert_notification_receipt*`、`notification_channel`、`subscription_rule`、`webhook_*`、`event_delivery_log`、`dead_letter_task`、`job_monitoring_policy`、`workflow_monitoring_policy`、`console_usage_daily`（含动态月分区）、`console_push_subscription`、`job_push_intent` |
| `V9__baseline_batch_day_replay_and_ops_control.sql` | 批日状态机、重放/补跑/Dry-run、审批与幂等 | `batch_day_*`、`approval_command`、`compensation_command`、`result_version`、`console_operation_audit`、`console_maintenance_state`、`forensic_export_log`、`archive_policy`、`secret_version*`、`shedlock`、`idempotency_record`（注：PR-1 保持原列类型以确保 SHA-256 零差异，PR-2 再改类型） |
| `V10__baseline_console_ai_control_plane.sql` | Console AI 会话、附件、共享与成本治理 | `console_ai_*` 全系表、约束、索引及同文件注释 |
| `V11__baseline_archive_mirrors_triggers_and_rls.sql` | `archive.*` 冷表镜像、跨表外键/触发器与 RLS | 全部 `archive.*` 表及同文件注释、循环依赖外键收口、43 张平台表 `ENABLE/FORCE ROW LEVEL SECURITY` 与 `CREATE POLICY` |
| `V12__baseline_platform_seed_data.sql` | 平台内置种子数据 | 内置 `system`/`default`/`default-tenant` 租户、内置账号、`archive_policy`、`batch_runtime_default_parameter`、`batch_window`、`business_calendar`、`console_maintenance_state`、`file_template_config`、`resource_queue`、`tenant_quota_policy`、`waiting_partition_scan_cursor`（全部幂等 `ON CONFLICT`） |

**每个基线文件的硬性编写规范**：
- 表级 `PRIMARY KEY`、`UNIQUE`、`CHECK` 统一内联写入 `CREATE TABLE (...)` 体内，确保 `check-migration-safety.sh`（Squawk）零告警；
- 每张表的 `COMMENT ON TABLE` 与全部列的 `COMMENT ON COLUMN` 紧随该 `CREATE TABLE` 写入同一文件，确保 `check-db-comment-coverage.sh` 零告警；
- 无 BOM、纯 LF 换行、不含任何 `DROP TABLE/COLUMN` 或 `DELETE` 语句。

#### B. 门禁、打包、测试与文档同步范围（PR-1 同批完成）

1. **受控基线纪元守卫**：
   - 新增 `db/migration/.flyway-baseline-epoch` 记录本次基线收口版本标识与替换边界；扩展 [`scripts/ci/validate-flyway-schema.sh`](../../scripts/ci/validate-flyway-schema.sh) 与 [`scripts/ci/tests/test_validate_flyway_schema.py`](../../scripts/ci/tests/test_validate_flyway_schema.py)，仅在 `.flyway-baseline-epoch` 显式变更的基线重整提交中允许移除旧纪元文件，常规 PR 修改/删除任何已提交 `V1`–`V12` 文件仍严格 fail-closed 阻断；同步更新 [`scripts/ci/README.md`](../../scripts/ci/README.md) 与 [`docs/standards/convention-drift-guard-index.md`](../standards/convention-drift-guard-index.md)。
2. **清理破坏性操作旧基线**：
   - 从 [`scripts/ci/baselines/destructive-ops-baseline.json`](../../scripts/ci/baselines/destructive-ops-baseline.json) 移除已删除的 `db/migration/V14`–`V393` 豁免项。
3. **解耦 Maven 资源与 15 个历史版本号耦合测试**：
   - [`batch-worker/core/pom.xml`](../../batch-worker/core/pom.xml)：将 `V96`/`V360` 单文件抽取改为引用新基线对应文件（`V6__baseline_execution_runtime_and_partitions.sql`）或专用最小测试 fixture；
   - 12 个按单文件加载 `Vxxx__*.sql` 的集成测试（`PlatformFileRecordRepositoryIntegrationTest`、`JobMonitoringMapperIntegrationTest`、`WorkflowMonitoringMapperIntegrationTest`、`AlertmanagerReemitMapperIntegrationTest`、`ReadinessWaitFairnessIntegrationTest`、`JobExecutionStartMapperIntegrationTest`、`DispatchSecretVersionMapperIntegrationTest`、`WorkflowMonitoringPolicyMapperIntegrationTest`、`JobMonitoringPolicyMapperIntegrationTest`、`JobPushDeliveryIntegrationTest`、`AlertNotificationReceiptMapperIntegrationTest` 等）：统一切换至新基线对应领域文件或完整 Flyway migrate；
   - 4 个分步 `.target(...)` 历史过程测试（`LocalFlywayPlatformMigrationsIntegrationTest`、`BatchDaySqlMigrationsIntegrationTest`、`SecretPayloadMigrationIntegrationTest`、`WorkflowSingleJobPromotionMigrationIntegrationTest`）：退役已完成历史使命的旧单步升级过程断言（如 `V346→V347`、`V369→V370`），保留空库全量迁移、三份清单哈希校验、种子幂等校验、核心约束不变量校验，并将 `shouldResumeMigrationAfterFailedMigrationIsRepaired` 改写为基于 `V1`–`V12` 的冲突修复续跑断言。
4. **文档与变更日志同步**：
   - 更新 [`docs/design/database-schema-governance.md`](../design/database-schema-governance.md)（补充 `V1`–`V12` 基线收口说明，将原 `V347` 收尾标记为已并入基线的历史背景）、[`docs/design/database-schema-guide.md`](../design/database-schema-guide.md) 中的迁移文件链接、[`docs/changelog.md`](../changelog.md) 及 `docs/changelog.d/` 发布片段。

---

### 3.2 第二步（PR-2）：定向表结构优化与过渡资产清理（`1 + 2 + 3a + 3b`）

在 PR-1 合入且三份 Manifest 零差异验证通过后，单独开启 PR-2（因项目尚未上线，直接修订对应领域基线文件并通过 [`scripts/local/refresh-fresh-schema-manifest.sh`](../../scripts/local/refresh-fresh-schema-manifest.sh) 显式审查每一处目录对象差异）：

#### 改动 1：`shedlock` 与 `idempotency_record` 时间列统一为 `TIMESTAMPTZ`
- **数据库与初始化脚本**：
  - `V9__baseline_batch_day_replay_and_ops_control.sql`：`batch.shedlock.lock_until`、`batch.shedlock.locked_at` 及 `batch.idempotency_record.created_at` 改为 `TIMESTAMPTZ`；
  - [`deploy/docker/postgres/init/002-batch-shedlock.sql`](../../deploy/docker/postgres/init/002-batch-shedlock.sql)：核对保持 `TIMESTAMPTZ` 与 `pk_shedlock` 主键约束名完全一致，消除先跑 Docker init 与先跑 Flyway 的结构差异。
- **Java / MyBatis 同步**：
  - [`ShedLockProviderFactory.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/ShedLockProviderFactory.java)：`CREATE_SHEDLOCK_TABLE_SQL` 的 `lock_until` / `locked_at` 同步改为 `TIMESTAMPTZ NOT NULL`；
  - [`IdempotencyRecordMapper.xml`](../../batch-orchestrator/src/main/resources/mapper/IdempotencyRecordMapper.xml)、[`ConsoleIdempotencyMapper.xml`](../../batch-console-api/src/main/resources/mapper/ConsoleIdempotencyMapper.xml)、[`ConsoleClusterDiagnosticMapper.xml`](../../batch-console-api/src/main/resources/mapper/ConsoleClusterDiagnosticMapper.xml)：同步注释与时间映射类型，跑通 `ShedLockProviderFactoryTest`、`ShedLockJdbcConfigurationIntegrationTest`、`ConsoleClusterDiagnosticMapperIntegrationTest`。

#### 改动 2：剥离 22 张 `archive.*_archive` 冷表对热表 Sequence 的 `DEFAULT` 挂载
- **数据库基线**：
  - `V11__baseline_archive_mirrors_triggers_and_rls.sql`：移除 22 张 `archive.*_archive` 表 `id` 列上的 `DEFAULT nextval('batch.*_id_seq'::regclass)`（保持 `id BIGINT NOT NULL` 及主键约束，同时确认 `batch.*_id_seq` 的 `OWNED BY` 仍归属热表列）。
- **验证回归**：
  - 跑通 `ArchiveColdStorageIntegrationTest` 全量冷归档搬运与回查用例，并新增一条漏传 `id` 插入冷表必须报 `NOT NULL` 拒绝（而非消耗热表 sequence）的断言。

#### 改动 3a：退役 `workflow_single_job_promotion_log` 及配套存量回滚脚本
- **数据库与运维脚本**：
  - 从基线 DDL 中移除 `batch.workflow_single_job_promotion_log`；
  - 删除 [`scripts/db/rollback-workflow-single-job-promotion.sql`](../../scripts/db/rollback-workflow-single-job-promotion.sql)，并同步更新 [`scripts/db/README.md`](../../scripts/db/README.md)（确保 `check-script-governance.py` 通过）；
  - 从 [`scripts/db/wipe-non-system-tenants.sql`](../../scripts/db/wipe-non-system-tenants.sql) 与 [`scripts/db/wipe-tenants.sql`](../../scripts/db/wipe-tenants.sql) 移除该表 `DELETE` 语句；
  - 退役 `WorkflowSingleJobPromotionMigrationIntegrationTest`，跑通 `TenantWipeScriptsIntegrityIntegrationTest`。
- **文档同步**：
  - 更新 [`docs/design/database-schema-guide.md`](../design/database-schema-guide.md)（移除该活跃表登记，确保 `check-new-table-doc-coverage.py` 通过）与 [`docs/runbook/trigger-operations.md`](../runbook/trigger-operations.md)（改为按方案 B 原生约束执行只读缺省值审计）。

#### 改动 3b：退役 `file_record.legacy_channel_fallback`（含归档镜像与 Mapper 分支）
- **数据库基线**：
  - 从 `V7__baseline_file_and_bundle_governance.sql` 的 `batch.file_record` 与 `V11__baseline_archive_mirrors_triggers_and_rls.sql` 的 `archive.file_record_archive` 移除 `legacy_channel_fallback` 列（保留 `arrival_channel_code` 可信渠道身份列）。
- **Java / MyBatis 同步**：
  - [`SensorFileArrivalMapper.xml`](../../batch-orchestrator/src/main/resources/mapper/SensorFileArrivalMapper.xml)：移除 `legacyChannelFallback` 构造参数及 `OR (file.legacy_channel_fallback AND file.arrival_channel_code IS NULL AND file.source_type = #{sourceType})` 历史回退分支，`channelCode != null` 时严格按 `file.arrival_channel_code = #{channelCode}` 匹配；
  - [`SensorFileArrivalView.java`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/domain/view/SensorFileArrivalView.java) 与 [`FileArrivalSensorPolicy.java`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/sensor/FileArrivalSensorPolicy.java)：移除 `legacyChannelFallback` 字段及节点输出告警分支；
  - [`FileGovernanceMapper.xml`](../../batch-orchestrator/src/main/resources/mapper/FileGovernanceMapper.xml)、[`SuccessInstanceArchiveMapper.xml`](../../batch-orchestrator/src/main/resources/mapper/SuccessInstanceArchiveMapper.xml)、[`PlatformFileRuntimeMapper.xml`](../../batch-worker/core/src/main/resources/mapper/PlatformFileRuntimeMapper.xml)：移除 `legacy_channel_fallback` 投影、归档拷贝列与 `and f.legacy_channel_fallback = false` 过滤条件。
- **测试与文档同步**：
  - 更新 `SensorFileArrivalMapperXmlTest`、`FileArrivalPatternIntegrationTest`、`ImportIngressScanPersistenceIntegrationTest`、`PlatformFileRecordRepositoryIntegrationTest`、`ArchiveColdStorageIntegrationTest`、`LocalFlywayPlatformMigrationsIntegrationTest`；
  - 同步更新 [`docs/architecture/adr/ADR-028-sensor-wait-node.md`](../architecture/adr/ADR-028-sensor-wait-node.md)、[`docs/runbook/event-driven-arrival.md`](../runbook/event-driven-arrival.md) 及 [`docs/changelog.md`](../changelog.md)（说明未投产基线直接收口为严格 `arrival_channel_code` 可信渠道匹配，移除升级前历史回退列）。

---

## 四、验收标准与门禁清单

| 阶段 | 验证层级 | 必跑命令 / 检查项 | 通过标准 |
| --- | --- | --- | --- |
| **PR-1** | 静态与文档门禁 | `validate-flyway-schema.sh`、`check-migration-safety.sh`、`check-db-comment-coverage.sh`、`check-biz-table-tenant-rls.py`、`check-new-table-doc-coverage.py`、`check-script-governance.py`、`check-docs-structure.py`、`check-changelog-sync.py` | 全部 `PASS`（Squawk 0 违规、注释覆盖 100%、旧破坏性基线清零） |
| **PR-1** | 真实 PostgreSQL 19 目录与种子等价 | `./mvnw -pl batch-orchestrator -am -Dtest=LocalFlywayPlatformMigrationsIntegrationTest test` | `fresh-platform-schema-manifest.sha256`（12,964 项）、`fresh-platform-migration-seed-manifest.jsonl`（82 项）、`platform-test-seed-manifest.sha256` **0 行 diff** |
| **PR-1** | 受影响模块集成回归 | `batch-orchestrator`、`batch-console-api`、`batch-trigger`、`batch-worker/core`、`batch-worker/dispatch` 下全部 `*MigrationIntegrationTest` 与 `*MapperIntegrationTest` | 100% 通过，无旧 `Vxxx` 资源加载失败 |
| **PR-2** | 目录清单受控更新审查 | `bash scripts/local/refresh-fresh-schema-manifest.sh` + 人工核对 catalog diff | 清单变化**仅限**：① `shedlock`/`idempotency_record` 3 列类型变 `timestamp with time zone`；② 22 张 `archive.*_archive.id` 默认值变为 `null`；③ 移除 `workflow_single_job_promotion_log` 表对象及 2 张文件表上的 `legacy_channel_fallback` 列 |
| **PR-2** | 业务与端到端回归 | ShedLock/Idempotency/Archive/FileArrival/TenantWipe 相关真实 PG 19 集成测试 + 平台最小权限守卫 + 全套静态门禁 | 全部 `PASS`；Docker `002-batch-shedlock.sql` 预建后再跑 Flyway `V1`–`V12` 的目录哈希与纯空库直跑 Flyway **100% 一致** |
| **开发库切换** | 本地/测试环境重置说明 | 重建空库或按受控参数执行新库初始化（禁止对旧 406 版本库无动作原位启动新基线） | 应用启动 `flyway.validate()` 通过，`batch.flyway_schema_history` 为 `V1`–`V12` 连续成功记录 |
