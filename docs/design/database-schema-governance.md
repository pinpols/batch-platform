# 数据库表结构治理

本文定义平台库表、索引、分区和归档的治理边界。它不是一次性审计报告；新增表、索引、分区或归档链路时，应按这里的规则补齐说明与验证。

## V1–V12 平台库基线等价收口（2026-12-31）

项目尚未正式投产上线，已在上线前空库窗口完成一次纯结构与种子 100% 等价的 Flyway 平台库基线重整：将原 `V1`–`V406`（406 个历史增量脚本）按依赖拓扑与业务域收口为 12 个自包含基线脚本，彻底移除历史先增后删的废弃表与分区改名搬迁过程：

| 版本文件 | 领域范围 |
|---|---|
| `V1__create_schema.sql` | 保留原内容不变，维持 `baseline-version: 1` 契约，创建 `batch` 与 `quartz` 模式 |
| `V2__platform_schemas_extensions_and_quartz.sql` | `archive` 模式、`pg_trgm` 扩展、`batch.shedlock`（兼容预建）与 Quartz 2.5.2 调度表 |
| `V3__platform_tenant_auth_and_config.sql` | 租户、认证与 RBAC、配额/参数/步骤注册、密钥与配置变更审计 |
| `V4__platform_calendar_and_batch_day.sql` | 业务日历、调度窗口、批量日状态机与重放治理 |
| `V5__platform_definitions_and_workers.sql` | 作业/工作流定义与版本快照、依赖图、Worker 注册与目录 |
| `V6__platform_files_and_pipeline.sql` | 文件到达、模板/渠道、Bundle、投递/行错/审计与 Pipeline 运行表 |
| `V7__platform_runtime_execution_and_partitions.sql` | 工作流/作业/步骤/分片/任务运行态、`worker_report_outbox`、`outbox_event`/`job_instance` 动态月分区 |
| `V8__platform_monitoring_alerts_and_notifications.sql` | 告警事件与路由、通知渠道与回执、Webhook、SLA/监控策略、`console_usage_daily` 动态月分区与推送 |
| `V9__platform_console_ai_and_audit.sql` | Console AI 控制面、运维审计、维护态与取证导出 |
| `V10__platform_archive_tables.sql` | 全部 `archive.*` 冷归档镜像表 |
| `V11__platform_seed_data.sql` | 平台内置租户、账号、默认配置与归档策略等幂等种子数据 |
| `V12__platform_functions_triggers_rls_and_acls.sql` | 数据库函数、触发器、43 张平台表 `RLS`（使用 `TO CURRENT_USER` 避免固定角色耦合）与基础 ACL |

基线约束与运维边界：

- **等价验证**：基于 PostgreSQL 19.0 实库由 `LocalFlywayPlatformMigrationsIntegrationTest` 校验目录对象摘要、迁移种子清单与测试种子清单与收口前基线等价；所有 `PRIMARY KEY`、`UNIQUE`、`CHECK` 内联至 `CREATE TABLE`，表与关键列 `COMMENT ON` 与建表语句同置。
- **增量推进与防篡改**：后续所有结构变更严格从 `V13+` 顺序新增；`scripts/ci/validate-flyway-schema.sh` 仅对本次上线前重整校验逐字节锁定清单 `scripts/ci/baselines/flyway-rebaseline-2026-12-31.txt`，合入 `main` 后该条件自动失效，继续禁止改写已提交迁移。
- **本地/测试库切换**：已执行过旧 `V1`–`V406` 的开发/测试库不可无动作原位启动新基线，应按空库重建流程初始化（`batch.flyway_schema_history` 记录 `V1`–`V12`）。

## V347 表生命周期收尾（历史背景，已并入 V1–V12 基线）

以下 `V347` 退役收尾结论已作为最终态直接并入上述 `V1`–`V12` 平台基线，保留本节说明各退役对象的业务边界与归档原则；当前应用不承诺旧数据库/旧接口兼容，不对运行库执行自动 repair。

- 退役旧时间轮运行态、未接通的补偿checkpoint、平台库PROCESS旧副本及两张租户Pipeline定义表，同时清理依赖；业务库PROCESS暂存/代际围栏与Pipeline运行事实继续保留。
- 退役原子配置、SDK类型目录、DQ规则和Workflow版本的4张无独立生命周期冷镜像；对应热表仍是在线配置/版本历史来源，不新增热清理或隐式丢弃历史。
- DQ执行结果冷表保留；同Job运行树事务搬运、完整行校验后才能删热行，冲突则回滚，按精确租户/Job可冷热回查。冷证据不自动TTL删除。
- 各表设计初衷、明确退役理由和验收证据见[本轮记录](../audit/database-table-necessity-review-2026-10-24.md)；运维回查见[恢复手册](../runbook/forensic-replay-howto.md)。

## 当前结论

当前数据库需要做结构治理，而不是本地容量治理。本地实库数据量很小，但 Flyway 已演进到较高版本，`batch` schema 中表和索引数量较多，后续如果继续按功能堆表、补索引而不定期复盘，会产生职责不清、重复索引和归档策略漂移。

治理原则：

- 不凭本地 `idx_scan=0` 删除索引。本地流量不足以代表生产查询模式。
- 不压缩历史 Flyway migration，除非已定义发布基线、备份、恢复和跨版本升级策略。
- 不把物理分区数量当成业务实体表数量。分区是容量与生命周期手段，不是领域模型扩张。
- 新增表必须能归入一个业务域，并说明热/冷属性、保留策略、租户键和主要查询入口。

## 表域分类

| 域 | 典型表 | 治理重点 |
|---|---|---|
| 定义配置 | `job_definition`、`workflow_definition`、`file_template_config`、`resource_queue` | 软删除唯一性、配置发布审计、租户隔离 |
| 运行态 | `job_instance`、`job_task`、`job_partition`、`workflow_run`、`pipeline_instance`、`pipeline_step_run` | 分区、终态一致性、热查询索引、归档 |
| 调度与触发 | `trigger_request`、`trigger_runtime_state`、`trigger_outbox_event`、Quartz 表 | 幂等、misfire、重试、调度窗口 |
| 运维控制 | `batch_day_replay_session`、`batch_day_replay_entry`、`batch_day_replay_preview_token` | 租户约束、一次性预览消费/提交结果恢复、短期过期清理与状态一致性 |
| 文件与对象 | `file_record`、`file_dispatch_record`、`file_error_record`、`file_audit_log` | 对象存储引用、校验和、来源定位、保留策略 |
| 观测与审计 | `console_operation_audit`、`alert_event`、`event_delivery_log`、`dead_letter_task` | TraceId 检索、告警闭环、冷热分层 |
| 控制台与权限 | `console_user_account`、`tenant`、`api_key`、`console_push_subscription` | 密码/密钥生命周期、四角色边界、审计 |
| AI 控制面 | `console_ai_*` | 附件隔离、供应商审计、成本统计和留存 |
| 归档 | `archive.*` | 与热表 schema 漂移检测、保留期和恢复路径 |

新增表若无法归入上述域，先补 ADR 或设计说明，再落 Flyway。

## 新增表 checklist

- 表名表达领域实体或运行态事实，避免以页面、按钮或临时需求命名。
- 多租户表必须有 `tenant_id`，并明确是否进入唯一约束或查询前缀。
- 运行态表必须有时间列用于保留策略和清理窗口。
- 写路径必须说明幂等键、唯一约束或重复写处理。
- 需要归档的热表必须说明归档表、归档触发条件和恢复口径。
- 需要分区的表必须说明分区键、预建窗口、默认分区告警和清理策略。
- JSONB 字段必须说明索引需求；禁止因为“不确定查询方式”先加宽泛 GIN 索引。
- Console 查询表必须说明分页排序字段，避免依赖数据库隐式顺序。

## 索引治理

索引治理分两步：先保留证据，再做 DDL。`scripts/db/inspect-schema-governance.sh` 会输出以下只读证据：

- 代码迁移文件最高版本与当前库 Flyway 最高成功版本；
- schema 表/索引数量；
- 大表、大索引和 dead tuple 概况；
- 默认分区是否落数据；
- `idx_scan=0` 的非唯一非主键索引；
- 同表重复定义索引；
- B-tree 左前缀覆盖候选；
- archive 表与热表的对应关系。

删除索引必须同时满足：

- staging 或生产 `pg_stat_user_indexes` 覆盖足够观察窗口；
- 候选索引 `idx_scan=0` 或已被更宽索引稳定覆盖；
- 关键查询 `EXPLAIN (ANALYZE, BUFFERS)` 不退化；
- 有单独 Flyway migration 和回滚说明；
- 不影响唯一性、外键、`ON CONFLICT` 目标和排序稳定性。

本地报告只能用于发现候选，不得作为 DROP 的唯一依据。

## 分区治理

分区表需要维护三个边界：

- 预建窗口：至少覆盖当前月和后续运行窗口，避免写入默认分区。
- 默认分区：只能作为兜底，默认分区有业务行时应进入告警和补建流程。
- 清理/归档：热分区清理前必须确认归档策略、审计留存和恢复入口。

新增分区表时，必须同步：

- 建分区脚本或迁移逻辑；
- 默认分区检查；
- 归档或保留期说明；
- 监控指标或巡检脚本入口。

## 归档治理

归档表不是简单的历史副本。每张归档表都应说明：

- 源热表；
- 归档触发条件；
- 保留期限；
- 查询入口；
- schema 漂移检查；
- 恢复或导出路径。

如果热表需要长期审计或合规留存，应优先纳入 `archive` schema 或对象存储导出治理，而不是依赖热表永久保留。

## 操作入口

本地或 staging 可执行：

```bash
bash scripts/db/inspect-schema-governance.sh
```

生成报告文件：

```bash
BATCH_SCHEMA_GOVERNANCE_REPORT=reports/schema-governance.txt \
  bash scripts/db/inspect-schema-governance.sh
```

默认读取 `.env.local` 中的 PostgreSQL 配置，也可通过 `PGHOST`、`PGPORT`、`PGDATABASE`、`PGUSER`、`PGPASSWORD` 覆盖。

## 验收口径

一次数据库治理改动完成前，至少说明：

- 影响哪些表、索引、分区和归档链路；
- 是否需要迁移、回填或锁表；
- 是否影响租户隔离、幂等、排序、分页、审计或恢复；
- 本地、staging 或生产使用了哪类证据；
- 未覆盖的生产规模风险是什么。

## 索引合并的证据与恢复定义

候选观察窗口应覆盖完整业务周期，通常至少连续 7 天，并记录统计重置时间、读副本使用及低频月末/批末查询。`idx_scan=0` 只用于筛选；还须核对约束、外键支持、排序、部分索引谓词和真实查询计划。

变更前保存 catalog 中的完整索引定义、大小、查询计划与统计快照，明确适用环境和恢复方法。并发索引操作不能混入普通事务步骤；迁移与回退按当前 Flyway/数据库变更流程制定，不复制旧手册中的候选表名、版本号或 DROP 模板。当前事项见[索引专项整改](../plans/database-index-review-remediation-2026-10-18.md)。
