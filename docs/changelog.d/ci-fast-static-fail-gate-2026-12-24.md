### Changed
- 在后端 PR 门禁（`.github/workflows/pr-gate.yml`）新增独立极速静态前置 job `Checks / 00b Fast Format & Hygiene`（零 Maven 空白/冲突标记与 UTF-8 检查 + Java/Maven 变更时 `spotless:check`），前置拦截绕过本地钩子（`--no-verify`）推送的格式/卫生问题并阻断后续重型 Maven 分片空耗；同步更新 `docs/runbook/ci.md`、`.github/workflows/README.md` 与 `.githooks/README.md`（Ruleset 必需检查名保持不变）。
