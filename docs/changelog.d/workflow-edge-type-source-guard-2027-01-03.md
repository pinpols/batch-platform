## 2027-01-03 工作流边类型适用范围收口与 Full CI 夹具修复

- **边类型 × 源节点契约收口**：`WorkflowTopologyValidator` 四入口（Console 保存、已存定义诊断、Excel 配置包预检/提交、Orchestrator 启动/恢复）统一禁止从 `START` / `GATEWAY` 拉出 `FAILURE` 边（`FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE`）；Console 保存入口 `WorkflowDagValidator` 强制每个启用可执行节点（`JOB` / `WAIT` / 存量 `TASK`）至少包含 1 条非 `FAILURE` 出边（`SUCCESS` / `ALWAYS` / `CONDITION`），同步更新 `docs/design/workflow-dag-designer.md`。
- **Console Full CI 夹具同步**：修复 `TenantConfigBatchInitStrictAtomicityIntegrationTest`、`ConfigSyncAuditRecoveryIntegrationTest` 与 `WorkflowJobReferenceAdmissionIntegrationTest` 中残留的空白 `START -> END` 骨架与非 `CONDITION` 边 `conditionExpr`，消除 Full CI Gate 剩余 6 处断言失败。
