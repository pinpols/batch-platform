### Added
- 运维诊断中心新增两个严格只读集群诊断端点（`ADMIN_ONLY` + `@Transactional(readOnly = true)`）：`GET /api/console/ops/cluster-diagnostic/stale-pipelines`（滞留 `RUNNING` Pipeline 巡检，阈值钳制 `60s..30d`）与 `GET /api/console/ops/cluster-diagnostic/storage-retention`（超期终态实例/已发 Outbox、归档策略覆盖缺口与 `batch` schema 分区表只读摘要），同步更新 OpenAPI 与单测。

### Changed
- 清理后端全部 Sonar / PMD / IDE 抑制注解并收紧门禁：`config/quality/pmd-ruleset.xml` 对 `ExcessiveParameterList` 统一豁免 `ConstructorDeclaration` 与 `RecordDeclaration`，新增集中例外清单 `config/quality/sonar-exclusions.tsv` 并由 `scripts/dev/sonar-scan.sh` 自动注入 `sonar.issue.ignore.multicriteria`，全仓生产抑制项从 248 降至 85（生产 Java 实现 0 个 `java:S*`、0 个 `PMD.ExcessiveParameterList` 与 0 个 IDE/YAML 私有抑制）；移除 `batch-common` 与 `sdk/java/core` 的 `org.jetbrains:annotations` 直接依赖及源码引用并将 4 处 `jakarta.annotation.Nullable` 统一为 `javax.annotation.Nullable`；`scripts/ci/check-java-suppression-registry.py` 永久拦截一切 `java:S*`、已清零规则及禁止导入。
- 清账 `docs/plans/todo-master.md` 已闭环的 42 项前端复核明细至 `docs/archive/plans/todo-master-fe-42-closure-2026-12-23.md`，并在 `scripts/ci/check-docs-structure.py` 新增 `todo-master.md` 全闭环大表防积压守卫与单测。
