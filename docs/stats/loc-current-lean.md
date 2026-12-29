# 精简代码量统计 — 当前快照

> 口径：git 跟踪文件；排除 `docs/`、构建产物、生成物、依赖目录和 Flyway migration；主指标为 **Lean logical LOC**，用语句/块/配置项计数削弱格式化换行带来的膨胀。生成来源：HEAD `3dff3b1b3` + 当前工作区改动。

## 总览

| Files | Physical LOC | Lean logical LOC | Lean/Physical |
|---:|---:|---:|---:|
| 6,816 | 906,686 | 480,093 | 53.0% |

## 按用途

| Group | Files | Physical LOC | Lean logical LOC | Lean/Physical |
|---|---:|---:|---:|---:|
| test | 2,097 | 448,001 | 245,966 | 54.9% |
| prod | 3,769 | 360,797 | 173,237 | 48.0% |
| script | 770 | 78,244 | 48,063 | 61.4% |
| config | 68 | 10,663 | 7,992 | 75.0% |
| infra-config | 35 | 6,317 | 4,596 | 72.8% |
| sql | 77 | 2,664 | 239 | 9.0% |

## 按语言

| Language | Files | Physical LOC | Lean logical LOC | Lean/Physical |
|---|---:|---:|---:|---:|
| Java | 5,178 | 701,450 | 375,703 | 53.6% |
| Python | 400 | 64,364 | 35,444 | 55.1% |
| Shell | 222 | 38,450 | 30,658 | 79.7% |
| YAML | 111 | 16,117 | 12,601 | 78.2% |
| XML | 232 | 33,647 | 9,907 | 29.4% |
| TypeScript | 42 | 9,007 | 4,791 | 53.2% |
| Rust | 24 | 10,584 | 3,923 | 37.1% |
| Properties | 5 | 3,217 | 2,677 | 83.2% |
| SQL | 557 | 20,686 | 2,467 | 11.9% |
| Go | 37 | 8,822 | 1,697 | 19.2% |
| TOML | 8 | 342 | 225 | 65.8% |

## 最大文件（按 Lean logical LOC）

| File | Group | Language | Physical LOC | Lean logical LOC |
|---|---|---|---:|---:|
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/WorkflowOccurrenceCatchUpApprovalE2eIT.java` | test | Java | 7,468 | 3,278 |
| `batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/JobNodeDispatchIntegrationTest.java` | test | Java | 6,260 | 2,810 |
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/WorkerReportLostAfterBusinessCommitE2eIT.java` | test | Java | 4,851 | 2,614 |
| `batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/BatchDayMetricsMapperIntegrationTest.java` | test | Java | 3,606 | 1,775 |
| `batch-trigger/src/test/java/io/github/pinpols/batch/trigger/integration/TriggerServiceIntegrationTest.java` | test | Java | 2,692 | 1,480 |
| `load-tests/scripts/run-p2-capacity-profile.sh` | script | Shell | 1,551 | 1,423 |
| `deploy/docker/observability/prometheus-batch-rules.yml` | config | YAML | 1,689 | 1,415 |
| `helm/batch-platform/files/prometheus-batch-rules.yml` | infra-config | YAML | 1,689 | 1,415 |
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/SelfServiceJobCompensationHttpE2eIT.java` | test | Java | 2,780 | 1,389 |
| `batch-console-api/src/test/java/io/github/pinpols/batch/console/integration/ConsoleTenantConfigPackageExcelUploadIntegrationTest.java` | test | Java | 2,983 | 1,344 |
| `batch-common/src/main/resources/messages.properties` | prod | Properties | 1,598 | 1,338 |
| `batch-common/src/main/resources/messages_zh_CN.properties` | prod | Properties | 1,596 | 1,338 |
| `batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/integration/RetryExecutionClosureIntegrationTest.java` | test | Java | 2,129 | 1,170 |
| `batch-orchestrator/src/test/java/io/github/pinpols/batch/orchestrator/infrastructure/sensor/WorkflowSensorApplicationContextRestartIntegrationTest.java` | test | Java | 2,476 | 1,082 |
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/StaleWorkerReportFenceE2eIT.java` | test | Java | 2,009 | 1,014 |
| `batch-console-api/src/test/java/io/github/pinpols/batch/console/domain/audit/infrastructure/ai/DefaultConsoleAiApplicationServiceTest.java` | test | Java | 1,738 | 991 |
| `batch-e2e-tests/src/test/java/io/github/pinpols/batch/e2e/DispatchPipelineE2eIT.java` | test | Java | 1,972 | 991 |
| `scripts/deploy/compose-release.sh` | script | Shell | 1,071 | 977 |
| `batch-worker/import/src/test/java/io/github/pinpols/batch/worker/imports/runtime/ImportIngressScanPersistenceIntegrationTest.java` | test | Java | 1,486 | 953 |
| `batch-console-api/src/test/java/io/github/pinpols/batch/console/integration/TenantConfigBatchInitStrictAtomicityIntegrationTest.java` | test | Java | 1,547 | 951 |

## 复跑

```bash
python3.12 scripts/dev/lean-loc-report.py --write docs/stats/loc-current-lean.md
```

## 注意

- 这个口径不是编译器 AST 精确复杂度，只是比 `wc -l` 更接近“维护体量”的工程统计。
- Java/Go/Rust/TypeScript 按分号、声明块和注解近似计数；链式调用和多行参数列表通常只算 1 个语句。
- Python 使用 `ast` 语句节点计数；SQL 按语句计数；YAML/XML 按配置项/标签计数。
- `docs/` 和 `db/migration/` 不进入主指标，避免文档、历史迁移和机器生成文件把代码体量撑大。
