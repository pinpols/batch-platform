# GitHub Security and quality 日志注入告警处置（2026-12-28）

2026-12-28 查询 `pinpols/batch-platform` 开放告警：Code Scanning 1 条、Dependabot 0 条、Secret Scanning 0 条。唯一告警为 CodeQL `java/log-injection`（#1487，medium），扫描基线为 `main` 提交 `e22d325e8`。处置流程见[安全扫描手册](../runbook/security-scan.md)。

## 告警与修复

| 告警 | 位置 | 修改 |
|---|---|---|
| #1487 | `batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/job/application/ConsoleCompensationCommandQueryService.java` `parseSummary` | `result_summary` JSON 解析失败 WARN 中的 `commandNo` 改经 `LogSanitizer.value` 净化，移除 CR/LF 等换行；异常继续经 `SwallowedExceptionLogger.summary` 输出单行脱敏摘要 |

告警由 #1686 新增补偿/重跑命令查询接口引入：Controller 的 `commandNo` 路径参数沿调用链进入 WARN 日志模板。修复后日志模板、级别与业务降级行为（返回空摘要且响应仍可读）保持不变。

## 行为测试

- `ConsoleCompensationCommandQueryServiceTest.shouldSanitizeLogFields_whenSummaryMalformed`：`commandNo` 含换行且 `result_summary` 为损坏 JSON 时，返回 `RUNNING` 状态和空摘要；捕获的 WARN 消息包含净化后的 `CMD-BAD_forged-line` 与单行异常摘要，不含 `\n`/`\r`，且不附加原始异常。

## 本地验证

- `./mvnw -o -ntp -pl batch-console-api -Dtest='ConsoleCompensationCommandQueryServiceTest' test`：5 用例通过。

## 关闭条件

告警 #1487 待本变更进入 `main` 后的下一次 CodeQL 分析自动标记为 `fixed`；本轮不提前宣称关闭，也不手动 dismiss。
