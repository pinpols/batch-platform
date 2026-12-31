# Flyway 平台库基线重整、表结构瘦身与上线前拆雷方案

2026-12-31 · BE-DB-1231 · **PR-1（`#1727` / `8b7542188`）与 PR-2a（`#1732` / `636f4a5e1`，4 项结构瘦身）均已合入 `main`；PR-2b（4 类中长期容量与运维拆雷 `6+7+8+9`）已完成仓内实现与本机 PostgreSQL 19 实证验证（待 PR/CI 合入）；PR-3（大冷表按月分区化）按生产目标规模条件触发**。当前核查基线为后端 `636f4a5e1`（`main`）基础上的 PR-2b 变更集，覆盖 [`db/migration/`](../../db/migration/)（`V1`–`V12` 共 12 个领域基线文件）、[`scripts/db/business/create_biz_tables.sql`](../../scripts/db/business/create_biz_tables.sql)、[`fresh-platform-schema-manifest.sha256`](../../batch-orchestrator/src/test/resources/db/fresh-platform-schema-manifest.sha256)（PostgreSQL 19 实库 12,945 条目录对象摘要）、[`fresh-business-schema-manifest.sha256`](../../batch-orchestrator/src/test/resources/db/fresh-business-schema-manifest.sha256)（2,535 条业务库目录对象摘要）与 [`fresh-platform-migration-seed-manifest.jsonl`](../../batch-orchestrator/src/test/resources/db/fresh-platform-migration-seed-manifest.jsonl)（82 条迁移种子与空回填目标清单）。项目尚未正式投产上线，具备空库基线直接优化窗口；工程上坚持将「等价基线合并（PR-1）」、「表结构语义瘦身（PR-2a）」、「容量与运维拆雷（PR-2b）」及「超大规模冷表分区（PR-3）」分批独立交付。

---

## 一、背景、PR-1 / PR-2a 收口事实与全库深扫结论

### 1.1 PR-1（`#1727`）与 PR-2a（`#1732`）已交付基线事实

- **PR-1（`#1727` / `8b7542188`）**：平台库原 `V1`–`V406`（406 个增量迁移脚本）100% 纯结构与种子等价收口为 `V1`–`V12` 领域基线文件，并完成 `batch-worker/core/pom.xml` 与 15 个历史版本号耦合集成测试解耦，PostgreSQL 19 目录清单与种子清单验证通过。
- **PR-2a（`#1732` / `636f4a5e1`）**：完成 4 项结构瘦身与迁移兼容性收口——(1) `batch.idempotency_record.created_at` 统一为 `TIMESTAMPTZ`，对齐 `002-batch-shedlock.sql`、`ShedLockProviderFactory` 与 `V2` 的 `batch.shedlock` 列类型与 `pk_shedlock` 主键名；(2) 移除 `V10` 中 22 张 `archive.*_archive` 冷表 `id` 列的 `DEFAULT nextval('batch.*_id_seq'::regclass)`；(3) 退役 `batch.workflow_single_job_promotion_log`、`rollback-workflow-single-job-promotion.sql` 与 `file_record.legacy_channel_fallback`（及冷表/Mapper/Policy/文档）；(4) 补齐 `V3`–`V9` 89 处外键与 `batch.gin_trgm_ops` 的显式 `batch.` schema 限定。
- 业务库 `biz.*` 与 `batch.process_staging` 权威 DDL 单源保持在 [`scripts/db/business/create_biz_tables.sql`](../../scripts/db/business/create_biz_tables.sql) 及同目录 RLS 脚本（非 Flyway 托管），双库职责边界不变。
- 核心建模底子核查通过：全库主键与流水号 100% 使用 `BIGINT`（无 32 位 21 亿溢出风险）、多租户复合唯一/外键围栏完整、部分唯一索引已消除 `NULL != NULL` 幂等绕过、且分区父表 `batch.job_instance` / `batch.outbox_event` 无外部硬外键锁死。

### 1.2 全库长期演进深扫识别的 5 类新增隐患（纠偏此前快速体检结论）

基于 `V1`–`V12` 与 `create_biz_tables.sql` 的逐表、逐索引、逐清理链路深扫，除 PR-2a 的 4 项表结构瘦身项外，识别出以下 **5 类面向投产后 6～24 个月中大规模运行的隐蔽隐患**（趁未投产在基线内直接拔除零存量迁移成本）：

1. **分区扩建漏表与业务库开局落入 `DEFAULT` 排他锁死隐患（P1）**：
   - 平台库共有 3 张动态月分区表（`outbox_event`、`job_instance`、`console_usage_daily`），但扩分区运维脚本 [`scripts/db/partition-migration/03-add-future-partitions.sql`](../../scripts/db/partition-migration/03-add-future-partitions.sql) 原仅维护前两张，**漏掉了 `batch.console_usage_daily`**（`V9`），运行 12 个月后新数据将静默落入 `console_usage_daily_default`。
   - [`scripts/db/business/create_biz_tables.sql`](../../scripts/db/business/create_biz_tables.sql) 中 `biz.transaction`、`biz.risk_score`、`biz.risk_alert` 声明了 `PARTITION BY RANGE`，原**只创建了 `*_default` 默认分区、0 个月份子分区且无扩建脚本**。一旦数据写入 `DEFAULT` 分区，后续补建月分区时 PostgreSQL 会对整个 `DEFAULT` 分区加 `ACCESS EXCLUSIVE` 排他锁扫描，且只要存在目标月份数据即报 `default partition would be violated by some row` 拒绝挂载。
2. **亿级全局幂等台账“有清理手册、无清理索引”与短期表缺 TTL 出口（P1）**：
   - `V7` 中三张全局幂等账本 `batch.idempotency_record`、`batch.job_instance_dedup_key`、`batch.outbox_event_dedup_key` 在 `created_at` 列上原 **0 个索引**，导致按 [`docs/runbook/dedup-ledger-retention.md`](../runbook/dedup-ledger-retention.md) 循环 `WHERE created_at < ... LIMIT 50000` 分批清理时，每批均触发数百 GB 堆表全表顺序扫描；且 `idempotency_record`、`replay_operation_preview_token`（一次性短期预览凭证）、`trigger_request_idempotency_alias`、`external_event_delivery`（及 `_alias`）在代码与运维手册中尚无完整清理闭环。
3. **高频续租心跳击穿 PostgreSQL HOT 更新（9 索引写放大）与全库 `SEQUENCE CACHE 1` 争用（P1）**：
   - `V7` 在拥有 9 个索引的 `batch.job_partition` 上原定义了全表索引 `idx_job_partition_lease_expire_at (lease_expire_at)`，且全库 0 张表设置 `fillfactor`。每次 Worker 续租心跳更新 `lease_expire_at` 都会阻断 PostgreSQL 页内 HOT 更新，在全部 9 个索引上产生写放大与死元组膨胀（注：`JobPartitionMapper.xml` 中 `selectExpiredLeasesGlobal` 与 `countLeaseExpired` 对状态使用 MyBatis 绑定参数 `$1, $2`，部分索引谓词必须使用 SQL 字面量匹配的 `WHERE (lease_expire_at IS NOT NULL)` 并附加 `id`，不可写参数无法匹配的 `partition_status IN (...)` 部分谓词）。
   - `V7`/`V6` 中 `outbox_event_id_seq`、`trigger_outbox_event_id_seq`、`job_instance_id_seq`、`job_partition_id_seq`、`job_task_id_seq`、`job_step_instance_id_seq`、`job_execution_log_id_seq`、`worker_report_outbox_id_seq`、`file_error_record_id_seq` 等高频序列原均为 `CACHE 1`，高并发派单时每次 `nextval` 均产生序列页锁争用与 WAL 刷写。
4. **重复 JSONB GIN 索引（纠偏“0 重复索引”）与最大冷日志表 0 二级索引（P2）**：
   - `V6__platform_files_and_pipeline.sql` 在 `batch.file_record(metadata_json)` 上原同时建有全量 GIN `idx_file_record_metadata_json_gin` 与部分 GIN `idx_file_record_metadata_json_gin_partial WHERE (metadata_json IS NOT NULL)`；因业务写入均 `coalesce(metadata_json, '{}'::jsonb)`，两索引收录键值完全重复，造成双倍 GIN 倒排索引写放大与刷盘毛刺；业务库 `batch.process_staging` 上的 `idx_process_staging_batch_key (batch_key)` 亦被 `idx_process_staging_batch_generation (batch_key, staging_generation_id)` 与主键完整左前缀覆盖。
   - `V10__platform_archive_tables.sql` 中体量最大的日志冷表 `archive.job_execution_log_archive` 除 `PRIMARY KEY (id)` 外原 **0 个二级索引**，按实例冷回查日志或按时间清理必触发全表顺序扫描。
5. **“父表分区、10～100 倍体量子表与 27 张 `archive.*` 冷表未分区”的容量阶梯边界（P2 条件项）**：
   - `batch.job_instance` 按月分区，但更大体量的子表及全部 27 张 `archive.*` 冷表为单表；若目标生产单库日均任务/日志达百万行级且冷留存 ≥ 1 年，5 张核心大冷表需升级为按月 `RANGE` 分区以支持 `DROP PARTITION` 秒级回收磁盘。

---

## 二、全量体检与拆雷项裁定矩阵

| 编号 | 类别与目标对象 | 现状与源码证据 | 裁定状态 | 归属阶段与处置口径 |
| --- | --- | --- | --- | --- |
| **1** | `shedlock` 与 `idempotency_record` 时间列对齐 | `V7` `idempotency_record.created_at` 统一 `TIMESTAMPTZ`；`V2`/`ShedLockProviderFactory`/`002-batch-shedlock.sql` 对齐列类型与 `pk_shedlock` | **✅ 已完成（PR-2a `#1732`）** | 已随 PR `#1732`（`636f4a5e1`）合入 `main` |
| **2** | 22 张 `archive.*_archive` 冷表剥离热表 Sequence 默认值 | `V10` 中 22 张冷表移除 `DEFAULT nextval('batch.*_id_seq')` 并补漏传 `id` 拒绝插入集成测试 | **✅ 已完成（PR-2a `#1732`）** | 已随 PR `#1732`（`636f4a5e1`）合入 `main` |
| **3a** | 退役存量升格审计表 `workflow_single_job_promotion_log` | 移除 `V5` 建表、`rollback-workflow-single-job-promotion.sql` 及测试/文档旧引用 | **✅ 已完成（PR-2a `#1732`）** | 已随 PR `#1732`（`636f4a5e1`）合入 `main` |
| **3b** | 退役历史渠道兼容列 `file_record.legacy_channel_fallback` | 移除 `V6`/`V10` 列、Mapper/View/Policy 回退分支、测试及 ADR/Runbook | **✅ 已完成（PR-2a `#1732`）** | 已随 PR `#1732`（`636f4a5e1`）合入 `main` |
| **6** | 分区扩建补齐 `console_usage_daily` 与业务库 3 张时序表月分区 | `03-add-future-partitions.sql` 补齐 `console_usage_daily`；`create_biz_tables.sql` 初始化 `[-6..12]` 月分区并新增 `add-future-biz-partitions.sql` | **✅ 已实施待合入（PR-2b）** | **PR-2b**：平台与业务库分区脚本均经 PG 19 双跑幂等与 `*_default` 零行验证，并刷新业务库目录清单 |
| **7** | 三大全局幂等台账清理索引与短期凭证留存收口 | `V7` 三表补 `(created_at)` 索引；更新 `dedup-ledger-retention.md`；新增 `ReplayOperationPreviewTokenCleanupScheduler`（ShedLock + `FORCE RLS` 有界清理） | **✅ 已实施待合入（PR-2b）** | **PR-2b**：三表分批删除 `EXPLAIN` 均命中 `created_at` 索引，补齐单测、PG 19 `FORCE RLS` 集成测试与控制面最小授权 |
| **8** | 租约部分索引、热表 `fillfactor=80` 与高频序列 `CACHE` 调优 | `idx_job_partition_lease_expire_at` 改为 `(lease_expire_at, id) WHERE (lease_expire_at IS NOT NULL)`；5 张高频更新表设 `fillfactor = 80`；9 条高频序列设 `CACHE 50` | **✅ 已实施待合入（PR-2b）** | **PR-2b**：PG 19 `EXPLAIN` 验证命中部分索引、`reloptions={fillfactor=80}` 与 `seqcache=50` |
| **9** | 清理 `file_record` 重复 GIN 索引与冗余左前缀索引，补齐冷日志表二级索引 | 移除 `V6` `idx_file_record_metadata_json_gin_partial` 及业务库 `idx_process_staging_batch_key`；`V10` `archive.job_execution_log_archive` 补齐实例与时间二级索引 | **✅ 已实施待合入（PR-2b）** | **PR-2b**：PG 19 `EXPLAIN` 验证冷日志实例/时间查询均走 `Index Scan` 且零额外 Sort |
| **10** | 5 张核心大体量 `archive.*` 冷表按月 `RANGE` 分区化 | `V10` 全部 27 张冷表为非分区单表，超大规模长期留存下依赖 `DELETE + pg_repack` | **条件触发（P2）** | **PR-3（按容量阈值触发）**：预期单库日均任务/日志 ≥ 百万行且库内冷留存 ≥ 1 年时在投产前实施；中小规模不提前增加分区复杂度 |
| **3c** | 剥离 `job_definition` 旧调度字段 | 后端视图/Excel 配置包/版本快照与配对前端 `batch-console`、OpenAPI 仍在消费 | **不做（剔除本轮）** | 属跨双仓与导入导出模板契约专项，禁止混入数据库基线整理 |
| **4** | 宽表拆分与 `_p_` 历史约束/索引重命名 | `uk_job_instance_p_dedup` 等名称被应用冲突识别隐性依赖 | **不做（剔除本轮）** | 保持表结构与约束名不变，避免无业务收益的契约破坏 |
| **5** | 其余 ~99 张 `batch.*` 控制面表批量开启 `FORCE RLS` | 控制面跨租户后台调度/清理线程无 `app.tenant_id` 会话上下文，强开会导致静默漏扫 | **不做（剔除本轮）** | 维持现有经验证的 43 张表 RLS 策略不变 |

---

## 三、分阶段实施方案与实际文件映射

### 3.1 第一步（PR-1，✅ 已随 `#1727` / `8b7542188` 完成）：纯等价基线收口 `V1`–`V12`

已落地的 12 个权威基线文件清单（PR-2a 与 PR-2b 在对应领域文件上原位修订，通过一次性锁定 SHA-256 清单经 `validate-flyway-schema.sh` 精确放行并刷新目录清单摘要）：

| 现行基线文件 | 承载领域范围 |
| --- | --- |
| [`V1__create_schema.sql`](../../db/migration/V1__create_schema.sql) | `batch` 基础 Schema 创建 |
| [`V2__platform_schemas_extensions_and_quartz.sql`](../../db/migration/V2__platform_schemas_extensions_and_quartz.sql) | `archive`/`quartz` Schema、扩展、`shedlock` 与 Quartz 存储表 |
| [`V3__platform_tenant_auth_and_config.sql`](../../db/migration/V3__platform_tenant_auth_and_config.sql) | 租户、RBAC、登录认证、受信设备、API Key、配置发布/审批/回执、配额运行态与系统参数 |
| [`V4__platform_calendar_and_batch_day.sql`](../../db/migration/V4__platform_calendar_and_batch_day.sql) | 业务日历、节假日、窗口、跨日历依赖与批日状态机/补跑/重放/Dry-run |
| [`V5__platform_definitions_and_workers.sql`](../../db/migration/V5__platform_definitions_and_workers.sql) | 作业定义及版本、作业依赖、Workflow 定义图及版本、资源队列、配额与 Worker 注册表 |
| [`V6__platform_files_and_pipeline.sql`](../../db/migration/V6__platform_files_and_pipeline.sql) | 文件模板/通道/记录/Bundle/投递/行错/审计、入口扫描归属、Pipeline 运行态与数据质量 |
| [`V7__platform_runtime_execution_and_partitions.sql`](../../db/migration/V7__platform_runtime_execution_and_partitions.sql) | Trigger 请求与调度账本、Workflow/Job/Partition/Task/Step 运行态、动态月分区表（`outbox_event`/`job_instance`）及全局幂等账本 |
| [`V8__platform_monitoring_alerts_and_notifications.sql`](../../db/migration/V8__platform_monitoring_alerts_and_notifications.sql) | 作业/工作流监控策略、告警事件与回执、通知通道/订阅、Webhook、死信与浏览器推送 |
| [`V9__platform_console_ai_and_audit.sql`](../../db/migration/V9__platform_console_ai_and_audit.sql) | Console AI 会话/轮次/分享/成本审计、控制台操作审计、维护状态、取证导出与 `console_usage_daily` 动态月分区 |
| [`V10__platform_archive_tables.sql`](../../db/migration/V10__platform_archive_tables.sql) | 27 张 `archive.*` 冷表结构与冷表索引 |
| [`V11__platform_seed_data.sql`](../../db/migration/V11__platform_seed_data.sql) | 平台内置租户、内置账号、归档策略、默认运行参数、模板、队列与扫描游标种子 |
| [`V12__platform_functions_triggers_rls_and_acls.sql`](../../db/migration/V12__platform_functions_triggers_rls_and_acls.sql) | 共享触发器函数、跨表外键收口、43 张平台表 `ENABLE/FORCE RLS` 策略与默认权限 |

---

### 3.2 第二步（PR-2a ✅ 已随 `#1732` 合入；PR-2b ✅ 已实施待合入）：表结构瘦身与上线前拆雷收口

因项目尚未投产上线，分两批直接修订 `V1`–`V12` 与 `create_biz_tables.sql` 权威基线，各自配置一次性锁定 SHA-256 清单（`scripts/ci/baselines/flyway-pr2-slimming-2026-12-31.txt` 与 `scripts/ci/baselines/flyway-pr2b-capacity-hardening-2026-12-31.txt`，合入 `main` 后自动永久失效），并执行 [`scripts/local/refresh-fresh-schema-manifest.sh`](../../scripts/local/refresh-fresh-schema-manifest.sh) 逐项核验目录对象 diff：

#### A. PR-2a（✅ 已随 `#1732` / `636f4a5e1` 合入 `main`）：结构一致性与过渡资产清理（`1 + 2 + 3a + 3b`）

1. **改动 1（时间戳与 `shedlock` 对齐）**：
   - [`V2__platform_schemas_extensions_and_quartz.sql`](../../db/migration/V2__platform_schemas_extensions_and_quartz.sql)（`batch.shedlock`）、[`ShedLockProviderFactory.java`](../../batch-common/src/main/java/io/github/pinpols/batch/common/config/ShedLockProviderFactory.java) 与 [`002-batch-shedlock.sql`](../../deploy/docker/postgres/init/002-batch-shedlock.sql) 三处完全对齐列类型与 `pk_shedlock` 主键名；
   - [`V7__platform_runtime_execution_and_partitions.sql`](../../db/migration/V7__platform_runtime_execution_and_partitions.sql) 中 `batch.idempotency_record.created_at` 改为 `TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP NOT NULL`。
2. **改动 2（22 张冷表剥离热表 Sequence 默认值）**：
   - [`V10__platform_archive_tables.sql`](../../db/migration/V10__platform_archive_tables.sql)：移除 22 张 `archive.*_archive` 表 `id` 列的 `DEFAULT nextval('batch.*_id_seq'::regclass)`，保持 `id BIGINT NOT NULL`，补齐漏传 `id` 拒绝插入集成测试。
3. **改动 3a（退役 `workflow_single_job_promotion_log`）**：
   - 从 [`V5__platform_definitions_and_workers.sql`](../../db/migration/V5__platform_definitions_and_workers.sql) 移除 `batch.workflow_single_job_promotion_log`；删除 `scripts/db/rollback-workflow-single-job-promotion.sql` 并同步 `scripts/db/README.md`、`wipe-*.sql`、测试与文档。
4. **改动 3b（退役 `file_record.legacy_channel_fallback`）**：
   - 从 [`V6__platform_files_and_pipeline.sql`](../../db/migration/V6__platform_files_and_pipeline.sql) 与 [`V10__platform_archive_tables.sql`](../../db/migration/V10__platform_archive_tables.sql) 移除 `legacy_channel_fallback` 列；同步清理 Mapper XML、View/Policy、关联测试及 `ADR-028` / Runbook。

#### B. PR-2b（✅ 本机实现与 PG 19 验证完成，待 PR/CI 合入）：上线前容量与运维拆雷（`6 + 7 + 8 + 9`）

5. **改动 6（分区生命周期闭环，防落入 `DEFAULT` 锁死）**：
   - [`scripts/db/partition-migration/03-add-future-partitions.sql`](../../scripts/db/partition-migration/03-add-future-partitions.sql)：将 `('console_usage_daily', 'stat_date', 'console_usage_daily_', 'YYYYMM')` 纳入月分区自动扩建列表并补充分区计数校验输出；
   - [`scripts/db/business/create_biz_tables.sql`](../../scripts/db/business/create_biz_tables.sql) 与新增 [`scripts/db/business/add-future-biz-partitions.sql`](../../scripts/db/business/add-future-biz-partitions.sql)：为 `biz.transaction`（`txn_date`）、`biz.risk_score`（`score_date`）、`biz.risk_alert`（`alert_date`）初始化基于 `CURRENT_DATE` 的 `[-6..12]` 滑窗月分区并提供幂等未来月分区扩建入口（父表启用 RLS 时同步补齐子分区 `strict` RLS 并校验 `writer_role` DML），同步扩展 `RollingMonthCatalogNormalizer` 与刷新 `fresh-business-schema-manifest.sha256`。
6. **改动 7（全局幂等台账清理索引与短期表 TTL 收口）**：
   - [`V7__platform_runtime_execution_and_partitions.sql`](../../db/migration/V7__platform_runtime_execution_and_partitions.sql)：为 `batch.idempotency_record`、`batch.job_instance_dedup_key`、`batch.outbox_event_dedup_key` 新增 `(created_at)` B-tree 索引（`idx_idempotency_record_created_at`、`idx_job_instance_dedup_key_created_at`、`idx_outbox_event_dedup_key_created_at`），确保分批按截止期删除走索引范围扫描而非数百 GB 全表扫描；
   - 更新 [`docs/runbook/dedup-ledger-retention.md`](../runbook/dedup-ledger-retention.md) 纳入 `batch.idempotency_record` 留存与分批清理模板及短期凭证/别名表 TTL 治理口径，新增 [`ReplayOperationPreviewTokenCleanupScheduler.java`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/ReplayOperationPreviewTokenCleanupScheduler.java)（每小时 ShedLock + 逐租户 `FORCE RLS` 有界清理 500 行/批）并同步控制面最小授权清单。
7. **改动 8（租约部分索引、热表 `fillfactor` 与高频序列 `CACHE` 调优）**：
   - [`V7__platform_runtime_execution_and_partitions.sql`](../../db/migration/V7__platform_runtime_execution_and_partitions.sql)：将 `idx_job_partition_lease_expire_at` 改为 `CREATE INDEX idx_job_partition_lease_expire_at ON batch.job_partition USING btree (lease_expire_at, id) WHERE (lease_expire_at IS NOT NULL)`（直接匹配 `JobPartitionMapper.xml` 中 `lease_expire_at IS NOT NULL AND lease_expire_at < current_timestamp` 字面谓词，排除 99%+ 非持锁/终态行）；
   - 为 5 张高频更新热表 `batch.quota_runtime_state`（[`V3`](../../db/migration/V3__platform_tenant_auth_and_config.sql)）、`batch.worker_registry`（[`V5`](../../db/migration/V5__platform_definitions_and_workers.sql)）、`batch.pipeline_progress`（[`V6`](../../db/migration/V6__platform_files_and_pipeline.sql)）、`batch.job_partition`（[`V7`](../../db/migration/V7__platform_runtime_execution_and_partitions.sql)）、`batch.job_task`（[`V7`](../../db/migration/V7__platform_runtime_execution_and_partitions.sql)）添加 `WITH (fillfactor = 80)`；
   - 将 9 条高频运行序列（`V7` 的 `outbox_event_id_seq`、`trigger_outbox_event_id_seq`、`job_instance_id_seq`、`job_partition_id_seq`、`job_task_id_seq`、`job_step_instance_id_seq`、`job_execution_log_id_seq`、`worker_report_outbox_id_seq` 及 `V6` 的 `file_error_record_id_seq`）由 `CACHE 1` 提升为 `CACHE 50`。
8. **改动 9（移除重复 GIN 索引与冗余左前缀索引，并补齐冷日志表查询/清理索引）**：
   - [`V6__platform_files_and_pipeline.sql`](../../db/migration/V6__platform_files_and_pipeline.sql)：删除重复的 `idx_file_record_metadata_json_gin_partial`（保留 `idx_file_record_metadata_json_gin`，消除 `file_record` 双倍 GIN 写放大）；同步在业务库 [`create_biz_tables.sql`](../../scripts/db/business/create_biz_tables.sql)、[`004-business-process-staging.sql`](../../deploy/docker/postgres/init/004-business-process-staging.sql) 与 [`migrate-process-staging-to-partitioned.sql`](../../scripts/db/business/migrate-process-staging-to-partitioned.sql) 移除被 `(batch_key, staging_generation_id)` 与主键左前缀覆盖的冗余单列索引 `idx_process_staging_batch_key`；
   - [`V10__platform_archive_tables.sql`](../../db/migration/V10__platform_archive_tables.sql)：为 `archive.job_execution_log_archive` 补齐 `idx_job_execution_log_archive_instance (tenant_id, job_instance_id, id)` 与 `idx_job_execution_log_archive_created (tenant_id, created_at DESC)` 二级索引。

---

### 3.3 第三步（PR-3，容量条件触发项）：核心大冷表按月 `RANGE` 分区化（改动 10）

- **触发条件**：投产容量定级确认单库日均 `job_task` / `job_execution_log` ≥ 100 万行，且合规要求数据库在线保留冷归档 ≥ 12 个月。
- **改造范围**：将 `archive.job_instance_archive`（按 `biz_date`）、`archive.job_partition_archive` / `archive.job_task_archive` / `archive.job_execution_log_archive` / `archive.outbox_event_archive`（按 `created_at` 或父 `biz_date`）改为月度 `RANGE` 分区表（主键带分区键），并接入 `03-add-future-partitions.sql`，使冷数据到期退网由长事务 `DELETE` 升级为毫秒级 `DETACH / DROP PARTITION`。未达该规模阈值时保持 PR-2b 索引完备的单表结构。

---

## 四、验收标准与门禁清单

| 阶段 | 验证层级 | 必跑命令 / 检查项 | 通过标准与当前状态 |
| --- | --- | --- | --- |
| **PR-1（已完成）** | 等价基线与测试解耦 | PR `#1727`（`8b7542188`）CI 与 `LocalFlywayPlatformMigrationsIntegrationTest` | **✅ 已完成并合入 `main`**：406 脚本收口为 `V1`–`V12`，门禁与测试解耦通过 |
| **PR-2a（已完成）** | 结构瘦身与 schema 限定 | PR `#1732`（`636f4a5e1`）CI、目录清单刷新与回归测试 | **✅ 已完成并合入 `main`**：改动 `1 + 2 + 3a + 3b` 与 89 处外键 `batch.` schema 限定落地通过 |
| **PR-2b（本机已验，待 PR/CI）** | 目录清单受控差异审查 | `bash scripts/local/refresh-fresh-schema-manifest.sh` + 逐类核对 `fresh-platform-schema-manifest.sha256` 与 `fresh-business-schema-manifest.sha256` | **✅ 本机通过**：平台清单 `INDEX 1835→1839`（+3 幂等 +2 冷日志 -1 重复 GIN）、`RELATION 395`（5 表 `fillfactor=80`）、`SEQUENCE 114`（9 序列 `CACHE 50`）、其余 8 类及种子零漂移；业务清单 `PARTITION 16→73`（+57）、`INDEX 108→334`（+228 子索引 -2 冗余 `batch_key` 索引） |
| **PR-2b（本机已验，待 PR/CI）** | 执行计划与分区扩建实证 | PostgreSQL 19 实库执行 `EXPLAIN` 核验 `selectExpiredLeasesGlobal`/`countLeaseExpired`、三张幂等台账按 `created_at` 分批删除、`job_execution_log_archive` 实例/时间查询；双跑 `03-add-future-partitions.sql` 与 `add-future-biz-partitions.sql` | **✅ 本机通过**：全部命中目标索引（冷日志两查询纯 `Index Scan` 零 Sort；三幂等台账 CTE 均命中 `idx_*_created_at`；租约扫描命中部分索引 `idx_job_partition_lease_expire_at` 仅排序过期小集）；平台 3 表与业务 3 表扩分区双跑幂等，`*_default` 行数均为 `0` |
| **PR-2b（本机已验，待 PR/CI）** | 业务回归与全套静态门禁 | Flyway / Archive / ReplayOperation / LeaseReclaim / RLS / TenantWipe 真实 PG 19 集成测试 + `validate-flyway-schema.sh` / `check-migration-safety.sh` / `check-script-governance.py` / `check-destructive-ops-governance.py` / `pre-commit-checks.sh` | **✅ 本机通过**（待远端 PR Gate / Full CI Gate 合入验证） |
