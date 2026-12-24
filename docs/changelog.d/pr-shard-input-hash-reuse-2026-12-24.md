### Changed
- 后端 PR Gate 全部 9 个 `Unit & IT` 分片接入同 PR 跨 commit 输入指纹复用（`compute-pr-shard-hash.py` + `actions/cache/restore|save`）：按分片完整依赖闭包与 `PR号 + base_sha` 精确匹配，重推修复局部报错时未受影响分片秒级复用已通过的覆盖率与 Surefire 报告，`main` push / `merge_group` / rebase 或任何上游改动严格 fail-closed 重跑，并同步更新 `docs/runbook/ci.md` 与 `scripts/ci/README.md`。
