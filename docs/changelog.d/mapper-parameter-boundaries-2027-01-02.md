## 2027-01-02 MyBatis 集合参数与动态 SQL 边界统一兜底（MAP-0102）

- **全仓 40 个 Mapper（`K01–K40`，125 条集合 SQL）统一兜底**：新增 `batch-common` `MapperCollectionGuard` 与各 Mapper 文件内自包含 `<sql>` 守卫片段（`requireIds` / `requireStatuses` / `requireTenantIds` / `requireListObjects` / `requireRowsObjects`，`CommonFragments.xml` 保留同名可选片段），普通批量查询空集合返回零命中，写入/删除/归档/对账/准入检查发 SQL 前拒绝非法集合；补齐 40/40 Mapper `XMLMapperBuilder` 语义回归测试。
- **M01–M04 与 MAP-03 缺口修复**：`GET /api/console/queries/instances/batch-status` 补齐 `@NotEmpty List<@NotBlank String>` 标准 400 契约并同步 OpenAPI；修复租约回收 / Outbox / 重试 3 处非正数配置丢失 `LIMIT`（配置 `@Min(1)` + 入口校验 + XML `<choose>` 保底上限）；`BizTableSchemaRegistrar` 增设 `batch.worker.import.schema-registry.allow-empty-snapshot-replace`（默认 `false`）防止意外零表清空旧快照；修复 `JobMonitoringMapper` 非法 `choose` 分支及 5 处调用层空/跨租户缺口。
- **防退化门禁与三层防线对齐**：新增 `scripts/ci/check-mybatis-foreach-guard.py` 及自测，接入 `pre-commit`、`pr-gate`、`full-ci-gate` 与 `run-full-regression`，同步更新 `AGENTS.md`、`docs/changelog.md`、`sql-query-performance` 技能及门禁索引。
