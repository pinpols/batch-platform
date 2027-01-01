### Changed

- CI 构建提速（保留全部门禁与断言，保留 `fast-format` 止损依赖）：
  - 在 `full-ci-gate.yml` 仅执行编译与 JaCoCo 合并的 `unit-it-a`（Summary A）任务中关闭无意义的 `cache-testcontainers`。
  - 在多模块全量构建与静态分析入口（`scripts/ci/install-upstream-modules.sh`、`pr-gate.yml` `PR_JAVA_STATIC_ANALYSIS`、`full-ci-gate.yml` `FULL_JAVA_STATIC_ANALYSIS`）启用 Maven `-T 1C` 并行构建（实测 16/17 模块零 `@threadSafe` 告警，多模块构建与静态分析墙钟分别提速 ~2.2x 与 ~2.5x）。
