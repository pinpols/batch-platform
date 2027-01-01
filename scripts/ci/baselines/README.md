# CI 历史基线

本目录保存门禁消费的机器可读预算，属于工具配置，不是文档报告、运行日志或测试输入。入口及检查用法见 [CI 脚本索引](../README.md)。移动文件时同步读取器、测试、工作流、本地钩子与文档；不得为通过检查扩张预算。

| 基线 | 用途与维护方式 |
|---|---|
| [cross-module-write-grants.json](cross-module-write-grants.json) | 生产控制面与 Worker 角色的跨模块写权限精确快照（角色/表/INSERT·UPDATE·DELETE/受控列）；由 `generate-platform-worker-grants.py --write-baseline` 显式更新并经评审，任何未批准的新增或变更写权限 fail-closed 阻断 |
| [java-suppression-baseline.tsv](java-suppression-baseline.tsv) | 生产 Java/YAML 的已审查抑制次数；源码取消抑制后同步减少。新增规则或扩大次数必须先核对规约、原因和影响，不直接用全量生成覆盖评审 |
| [destructive-ops-baseline.json](destructive-ops-baseline.json) | 删除、清理、格式化和相关破坏性命令的路径/类别预算；必须先评审目标、确认机制与恢复方案，不能用 --write-baseline 吞掉未审查差异 |
| [flyway-rebaseline-2026-12-31.txt](flyway-rebaseline-2026-12-31.txt) | 上线前一次性 Flyway 平台基线等价收口（`V1`–`V406` → `V1`–`V12`）的逐文件 SHA-256 锁定清单；仅在 `BASE_REF` 仍含 `V406` 且未含新 `V2` 时由 `validate-flyway-schema.sh` 校验逐字节匹配，合入 `main` 后自动失效，不得修改或复用 |
| [flyway-pr2-slimming-2026-12-31.txt](flyway-pr2-slimming-2026-12-31.txt) | 上线前一次性 Flyway 平台基线结构瘦身（PR-2a：时间戳对齐、冷归档表去热序列默认、退役 `workflow_single_job_promotion_log` 与 `legacy_channel_fallback`、补齐 `V3`–`V9` 外键 `batch.` schema 限定）的逐文件 SHA-256 锁定清单；仅在 `BASE_REF` 为旧 `V406` 链或精确匹配 `flyway-rebaseline-2026-12-31.txt` 时由 `validate-flyway-schema.sh` 放行，合入 `main` 后永久失效，不得修改或复用 |
| [flyway-pr2b-capacity-hardening-2026-12-31.txt](flyway-pr2b-capacity-hardening-2026-12-31.txt) | 上线前一次性 Flyway 平台基线容量与索引硬化（PR-2b：三大全局幂等台账 `created_at` 清理索引、租约部分索引 `(lease_expire_at, id) WHERE lease_expire_at IS NOT NULL`、5 张热表 `fillfactor=80`、9 条高频序列 `CACHE 50`、清理 `file_record` 重复 GIN 索引及补齐 `archive.job_execution_log_archive` 二级索引）的逐文件 SHA-256 锁定清单；仅在 `BASE_REF` 为旧 `V406` 链或精确匹配 PR-1 / PR-2a 锁定清单时由 `validate-flyway-schema.sh` 放行，合入 `main` 后永久失效，不得修改或复用 |
