## 2027-01-03 工作流边类型适用范围收口与 Full CI 夹具修复

- **边类型 × 源节点契约收口**：`WorkflowTopologyValidator` 四入口（Console 保存、已存定义诊断、Excel 配置包预检/提交、Orchestrator 启动/恢复）统一禁止从 `START` / `GATEWAY` 拉出 `FAILURE` 边（`FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE`）；Console 保存入口 `WorkflowDagValidator` 强制每个启用可执行节点（`JOB` / `WAIT` / 存量 `TASK`）至少包含 1 条非 `FAILURE` 出边（`SUCCESS` / `ALWAYS` / `CONDITION`），同步更新 `docs/design/workflow-dag-designer.md`。
- **单流程 300 作业上限与批量查询优化**：`WorkflowDagValidator` 区分作业节点上限（`MAX_JOB_NODES = 300`，不含 `START` / `END` / `GATEWAY` / `WAIT` 等控制节点）与总节点安全上限（`MAX_NODES = 650`）；Console `WorkflowDefinitionDagInspector` 与 Orchestrator `WorkflowGraphValidator` 消除逐节点 N+1 查表，改为按租户与作业编码集合一次批量查询（含 MAP-0102 集合参数守卫）。
- **Console Full CI 夹具同步**：修复 `TenantConfigBatchInitStrictAtomicityIntegrationTest`、`ConfigSyncAuditRecoveryIntegrationTest` 与 `WorkflowJobReferenceAdmissionIntegrationTest` 中残留的空白 `START -> END` 骨架与非 `CONDITION` 边 `conditionExpr`，消除 Full CI Gate 剩余 6 处断言失败。
