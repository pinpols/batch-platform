### Fixed

- 收口 `BE-ARCH-0101` 阶段 1.0（对照 §3 阶段 1.0 A 与 §4.3 准入条件 #1）：
  - 将 `staging` 从 `AdminTestDataCleanupPolicy.ALLOWED_PROFILES` 移入 `DENIED_PROFILES`，确保生产、共享 Staging、未知环境及含 `prod`/`staging` 的混合 Profile 一律拒绝装配测试数据清理 Bean（HTTP 404）。
  - 移除 `.github/workflows/compose-cd.yml` 中共享 Staging 部署/回滚命令的 `BATCH_ADMIN_TEST_DATA_CLEANUP_ENABLED=true`，并在 `check-production-overlay-safety.py` 增加静态守护。
  - 同步修订后的 `docs/plans/backend-architecture-convergence-plan-2027-01-01.md`（含 §1.4 `BE-FILE-0101` 与 §4.3「2.0 正式启动前的五项准入条件」）、`docs/plans/README.md`、`docs/plans/todo-master.md` 及 `docs/verifications/be-arch-0101-p0-2027-01-01.md`。
