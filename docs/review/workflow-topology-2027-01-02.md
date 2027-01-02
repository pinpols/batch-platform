# WF-END-0102 双仓待提交代码联合复核与统一收口方案

2027-01-02 · 审查基线为后端 `main@189776c3e`（落后 `origin/main@dcc7363a3` 4 个提交）与配对前端 `main@f4e77ccf` 的本地未提交增量（含未跟踪文件）。对照[工作流单入口、单出口与显式分叉汇聚实施方案](../plans/workflow-single-end-plan-2027-01-02.md)整合两轮交叉审查结论。当前结论为**整体架构与内核方向正确，无需推倒重做；须完成以下阻断项修复、静态门禁清理与主干三方合并后再提交**。

## 一、联合复核问题分级清单

| 等级 | 领域 | 问题摘要 | 关键位置 | 证据状态 |
|---|---|---|---|---|
| 🔴 P1 | Orchestrator 启动/巡检 | 准入校验用“仅启用节点 + 全部边”不一致视图，且未隔离禁用节点的作业引用/快照加载 | `DefaultWorkflowRunLaunchService.java:602,786`、`WorkflowGraphValidator.java:104,286`、`WorkflowLaunchSnapshotSupport.java:54` | 编译产物实测双向反例确认 |
| 🔴 P1 | Orchestrator 恢复/跳点/补偿 | `PAUSED -> RESUME`、`skipNode`、`WORKFLOW_NODE` 单节点重放缺少冻结拓扑准入。整图重放与容量等待已在上游拒绝 v1 | `WorkflowRunManagementApplicationService.java:120,240`、`WorkflowNodeReplayTargetResolver.java:34`、`DefaultWorkflowRunLaunchService.java:634` | 源码调用链确认 |
| 🔴 P1 | Orchestrator 整图重放 | 重放源解析仍硬查 `node_code = 'START'`，导致小写 `'start'` 或自定义 `START` 编码工作流终态后无法预览/重放 | `WorkflowRunReplaySourceResolver.java:61-62` | 源码调用链确认 |
| 🔴 P1 | Console 配置写入入口 | JSON `batch-init`、跨租户复制、`config-sync/import`、配置发布回滚未接入 `WorkflowTopologyValidator`；已启用定义 `updateSchedule` 未复核完整拓扑 | `TenantWorkflowDefinitionApplySupport.java:75-136`、`TenantConfigInitApplyHandlers.java:248-279`、`DefaultWorkflowDefinitionService.java:369-371` | 源码调用链确认 |
| 🔴 P1 | 前端 TypeScript 编译 | `NodeSearchBox.vue` 仅映射 4 种节点图标，遗漏 `WAIT`、`TASK` | `batch-console` `NodeSearchBox.vue:29,54` | `npm run typecheck` 实测失败（`TS7053`） |
| 🟠 P2 | 历史 `TASK` 只读兼容边界 | 前端复制快捷键可克隆出新 `TASK`（及 `WAIT`）节点；后端保存未区分“保留存量 `TASK`”与“新建/复制新增 `TASK`”；未知 `nodeType`/`edgeType` 缺少前置枚举诊断，PG CHECK 由 Console 映射为 400 | `batch-console` `WorkflowDesigner.vue:643`；后端 `WorkflowDagValidator.java:61-75`、`DefaultWorkflowDefinitionService.java:128,308` | 源码确认 |
| 🟠 P2 | 前端网关交互与多终点诊断 | 汇聚网关删边改连为分叉网关后残留 `joinMode`/`joinThreshold` 且面板隐藏清除入口，触发死锁报错；被动选中缺省汇聚网关即污染 `dirty/undo`；`dagValidators.ts` 在多 `END` 存量图跳过死路高亮 | `batch-console` `useDesignerStore.ts:358-370`、`GatewayNodeForm.vue:77-92,207`、`workflowSaveMapper.ts:67-74`、`dagValidators.ts:343-351,403` | 源码确认 |
| 🟠 P2 | 后端静态门禁阻断 | 5 处英文说明性注释、2 处新增 java.util.List 全限定名 | `WorkflowTopologyValidatorTest.java:99,243,260,281`、`WorkflowDagValidatorTest.java:351`、`DefaultWorkflowNodeDispatchServiceAllTypesTest.java:345,356` | 临时索引包含新增与修改 Java 文件，两项实测均退出 1 |

---

## 二、统一优化落地方案（按执行顺序）

### 步骤 0：先对齐后端主干 `origin/main@dcc7363a3`（保留 `#1784` / `#1785` 成果）

经全文件 `git merge-file` 三方模拟核实，按以下精确策略快进并消解重叠文件，零回退主干优化：
1. **直接采纳 `origin/main` 最新版（严禁以本地旧未跟踪草稿覆盖）**：`docs/review/over-extraction-and-data-structures-2027-01-02.md`（`origin/main` 已含 `PR #1785` 收口章节）与 `docs/review/pr-1772-1782-2027-01-02.md`；`docs/plans/todo-master.md` 保留 `origin/main` 的 `EXTR-DS-0102` 状态行并更新 `WF-END-0102` 行。
2. **保留本轮严格超集实现**：`WorkflowDagValidator.java`、`WorkflowDefinitionDagInspector.java`（均已委托 `WorkflowTopologyValidator`，内部直接复用 `#1785` 新增的 `WorkflowGraphs.reachableFrom`）、`messages.properties`、`messages_zh_CN.properties`（`#1785` 新增的 `error.workflow.dag.node_cannot_reach_end` 已包含）。
3. **三方合并 + 旧用例清理**：`DefaultWorkflowDagService.java`（保留 `#1785` 删除 `isJoinSatisfied` 转调壳）、`DefaultWorkflowRunLaunchService.java`（保留 `#1784` 提取的 `replayAuthorizationInvalid`）、`DefaultWorkflowDefinitionService.java` 自动合并；合并 `WorkflowDagValidatorTest.java` 后**删除 `#1785` 临时引入的 `shouldAllowMultipleEndNodes()`**（已由唯一 `END` 负向断言取代）；注意 `#1785` 已移除 `TenantDefinitionConfigMappers` 并在 `TenantWorkflowDefinitionApplySupport` 改为直注 4 个 Mapper。
4. **控制流新门禁对齐**：本轮全部新增/修改生产 Java 文件须通过 `#1784` 合入的 `python3 scripts/ci/check-java-control-flow.py`（无 `return/throw/continue/break` 后冗余 `else`、业务层无新增通用 `catch (Exception|Throwable)`、`if (...)` 内联逻辑运算符 `< 3` 个）。

### 步骤 1：Orchestrator 完整定义准入与生效子图执行隔离（修复 P1-1）

1. **新增全量节点查询，不改动既有启用节点查询语义**：
   - 在 `batch-orchestrator` 的 `WorkflowNodeMapper.java` 与 `WorkflowNodeMapper.xml` 新增 `selectAllByWorkflowDefinitionId`（不含 `and enabled = true`，与 `WorkflowEdgeMapper.selectAllByWorkflowDefinitionId` 对称）；保留原 `selectByWorkflowDefinitionId` 仅返回启用节点，防止其他调用点误调度禁用节点。
2. **准入与冻结快照读取完整图，作业引用与派发仅作用于启用子图**：
   - `WorkflowGraphValidator#validate(Long)`、`DefaultWorkflowRunLaunchService#admitFromLiveDefinition` 与 `#buildExecutionSnapshot` 统一加载 `(allNodes, allEdges)` 执行 `workflowGraphValidator.validate(allNodes, allEdges)` 并写入冻结快照 `nodes` / `edges`；
   - **防止禁用业务节点误伤合法图**：`WorkflowGraphValidator` 的 `loadJobDefinitions`、`validateDependencySpecifications`、`validateDslNodeRefs`、`validateOutputContracts`、`validateCalendarTimezoneConsistency`（以及 Console `WorkflowDefinitionDagInspector#validateJobNodeReferences`）跳过 `Boolean.FALSE.equals(node.getEnabled())` 的禁用业务节点（禁用 `START`/`END` 与连向禁用节点的生效边已由 `WorkflowTopologyValidator` 阻断）；`WorkflowLaunchSnapshotSupport#buildExecutionSnapshot` 冻结 `jobDefinitions` 与校验 bundle 文件引用时同样跳过禁用 `JOB` 节点。
   - **快照读写必须同步调整**。当前 `WorkflowRunExecutionSnapshot.java:219–235,271–295` 对每个 JOB 要求 job 与 metadata。若全量保留 nodes 却只冻结启用作业，读取时禁用 JOB 也会触发 invalidSnapshot。保留节点归属与引用一致性检查，仅对启用 JOB 强制作业物化信息。补全量冻结、重新反序列化、恢复与重放回归，另断言启用 JOB 缺元数据仍拒绝。
3. **定向验收**：在 PostgreSQL 19 启动集成测试中验证双向反例——① `S -> J -> E` 另含禁用 `END_2`：启动被拒且零 `workflow_run` 写入；② `S -> J -> E` 另含禁用 `JOB_X`（关联未启用作业）+ 禁用边 `J -> JOB_X`：启动通过、仅派发 `J` 并以 `SUCCESS` 终结。

### 步骤 2：恢复/跳点/补偿冻结图准入与自定义 `START` 重放修复（修复 P1-2、P1-3）

1. **统一运行态图准入方法**：
   - 在 `WorkflowGraphValidator` 新增 `requireValidRunTopology(WorkflowRunEntity run)`：若 `WorkflowLaunchSnapshotSupport.snapshotHasFrozenGraph(run.getExecutionSnapshot())` 为真，则解析 `WorkflowRunExecutionSnapshot`（解析失败直接拒绝）并校验 `(snapshot.nodes(), snapshot.edges())`；缺失原图且无法核对原版本时拒绝继续执行，禁止以当前定义替换历史图；任一报错统一抛 `BizException.of(ResultCode.BUSINESS_ERROR, "error.workflow.definition_invalid")`。
   - 接入全部继续执行入口：
     - `WorkflowRunManagementApplicationService#resume`：**在 `resumeIntoFreeSlot(run)` 占槽之前**调用（主构造 `@Autowired` 注入 `WorkflowGraphValidator`，保留原 11 参测试兼容构造重载），确保不合规 `PAUSED` 实例保持 `PAUSED`、零占槽、零派发；
     - `WorkflowRunManagementApplicationService#skipNodeInternal`：**在 `workflowNodeRunMapper.updateStatus(...)` 改状态之前**调用；
     - `WorkflowNodeReplayTargetResolver#resolve` 与 `WorkflowRunReplayPreviewService`（拦截不合规快照的 `WORKFLOW_NODE` 单节点重放与整图重放预览），以及 `DefaultWorkflowRunLaunchService#validateFrozenSnapshotTopology`（保留上游对缺图快照的拒绝，不增设兼容回退）。
2. **修复自定义/小写 `START` 编码整图重放源解析**：
   - `WorkflowRunReplaySourceResolver#resolve` 改为优先从已解析的 `executionSnapshot.nodes()` 中按 `WorkflowNodeType.START.code().equalsIgnoreCase(node.getNodeType())`（且 `!Boolean.FALSE.equals(node.getEnabled())`）提取真实入口 `nodeCode`（缺失或不唯一时拒绝），再调用 `selectLatestByWorkflowRunIdAndNodeCode` 并用 `equalsIgnoreCase` 校验 `nodeType`；
   - 顺手将 `DefaultPartitionDispatchService.java:142` 的初始节点过滤改为按 `WorkflowNodeType.START.code().equalsIgnoreCase(initialNode.nodeType())` 判定。

### 步骤 3：Console 全写入入口拓扑收口、历史 `TASK` 保留/禁增与枚举白名单（修复 P1-4、P2）

1. **未知节点/边类型显式校验（前置诊断）**：
   - 在 `WorkflowTopologyValidator`（或 `WorkflowDagValidator` / `WorkflowDefinitionDagInspector`）校验 `nodeType ∈ {START, END, JOB, WAIT, TASK, GATEWAY}`、`edgeType ∈ {SUCCESS, FAILURE, CONDITION, ALWAYS}`（同步将 `TenantWorkflowDefinitionApplySupport.java:305` 的历史默认边类型 `"NORMAL"` 对齐为 `"SUCCESS"`），未知枚举统一返回 `400 VALIDATION_ERROR`。
2. **后端区分存量 `TASK` 无损保留与新增/复制 `TASK` 拒绝**：
   - 在 `WorkflowDagValidator` 新增 `validateForWrite(String tenantId, WorkflowDefinitionSaveRequest request, Set<String> retainedLegacyTaskCodes)`（保留无参集合版 `validate(tenantId, request)` 供拓扑契约矩阵复用）：当请求包含 `nodeType == TASK` 且其 `nodeCode` 不在 `retainedLegacyTaskCodes` 时，抛 `VALIDATION_ERROR`（新增中英国际化键 `error.workflow.dag.task_retired`）；
   - `DefaultWorkflowDefinitionService#create` 传 `Set.of()`（新定义一律禁建 `TASK`）；`#fullUpdate` 查询该定义当前已持久化的 `TASK` 节点编码集合传入（存量 `TASK` 节点改布局/连线往返保存放行，复制出 `task_dup_*` 或改类型为 `TASK` 拒绝）；
   - 将 `WorkflowCreateVersionSnapshotIntegrationTest` 与 `ConsoleWorkflowDefinitionMutationIntegrationTest` 中仅作新建无作业占位符的 `"TASK"` 迁为 `"WAIT"`，并在 `ConsoleWorkflowDefinitionMutationIntegrationTest` 新增真实 PG 三路径集成测试（新建含 `TASK` 拒绝、存量含 `TASK` 往返更新通过、存量更新复制新增 `TASK` 拒绝）。
3. **补齐 Console 配置导入/复制/改调度入口**：
   - `TenantConfigInitApplyHandlers`（含 `dryRun` 预检）与 `TenantWorkflowDefinitionApplySupport#upsertWorkflowDefinition`：当 `spec.getNodes() != null` 时转换并调用 `workflowDagValidator.validateForWrite(..., retainedLegacyTaskCodes)`；落库后当 `(effectiveEnabled || Boolean.TRUE.equals(effectiveScheduleEnabled))` 且非待后置补壳的空图单作业时，调用 `workflowDagInspector.requireValidDag(tenantId, workflowNodes, workflowEdges)`；
   - `DefaultWorkflowDefinitionService#updateSchedule`：在 `Boolean.TRUE.equals(current.getEnabled()) || Boolean.TRUE.equals(current.getScheduleEnabled())` 时改为调用 `requireValidSavedWorkflow(resolvedTenant, id)`。

### 步骤 4：配对前端 `batch-console` 四项修复与静态门禁收尾（修复 P1-5、P2）

1. **`NodeSearchBox.vue` 图标类型闭环**：改用 `WORKFLOW_NODE_ICONS`（`Record<WorkflowNodeKind, Component>`），消除 `TS7053`，并在 `NodeSearchBox.test.ts` 补充 `WAIT`、`TASK` 节点搜索定位单测。
2. **禁止复制 `TASK` / `WAIT` 透传节点**：`WorkflowDesigner.vue` 的 `duplicateSelection` 同时跳过 `START`、`END`、`WAIT`、`TASK` 并提示只读透传/边界节点不支持复制，在 `DagCanvasBoundaryGuards.test.ts` 补齐断言。
3. **网关角色切换自动清理残留 `joinMode` 与消除被动选中脏标记**：
   - `useDesignerStore.ts` 在删边、删节点、重连边及切换边 `enabled` 后，若目标 `GATEWAY` 有效入边 `< 2`，自动清理 `attrs.joinMode` 与 `attrs.joinThreshold`；`workflowSaveMapper.ts` 在非汇聚网关（有效入边 `< 2`）或非网关节点序列化时同步剔除残留 `joinMode` / `joinThreshold`；
   - `GatewayNodeForm.vue` 避免在未发生用户编辑时通过 `watch(..., { immediate: true })` 调 `store.updateNode` 污染 `undoStack` 与 `dirty` 状态（可在 `ensureJoinGatewayDefaultMode` 或无撤销栈默认初始化中保持 `attrs.joinMode = 'ALL'`）。
4. **对齐 `dagValidators.ts` 多终点存量诊断口径**：反向可达性改为从全部启用 `END` 反向遍历（存量多 `END` 图同样标出死路节点）；业务节点在 `nIn === 0` 且未命中正向 `unreachable` 时补充入度错误。
5. **后端测试代码卫生清零**。修正上表列出的 5 处注释和 2 处 java.util.List。`WorkflowSingleEndRuntimeRegressionTest.java:358,359,674` 的项目包名可改为 import，当前 FQN 规则不匹配这些包名。

---

## 三、提交前统一整改待办清单（两轮审核合并去重，共 10 项）

- [x] **TODO-00 · 主干三方合并与冲突消解（前置）**：后端本地 `main@189776c3e` 快进对齐 `origin/main@dcc7363a3`（4 个提交）；`over-extraction-and-data-structures-2027-01-02.md`、`pr-1772-1782-2027-01-02.md` 与 `todo-master.md` 中的 `EXTR-DS-0102` 采纳 `origin/main` 最新 `#1785` 收口版；保留 `WorkflowDagValidator`、`WorkflowDefinitionDagInspector`（复用 `#1785` `WorkflowGraphs.reachableFrom`）及 `messages*.properties` 新版；三方合并 `DefaultWorkflowDagService`、`DefaultWorkflowRunLaunchService`、`DefaultWorkflowDefinitionService`，并删除 `WorkflowDagValidatorTest` 中 `#1785` 临时引入的 `shouldAllowMultipleEndNodes()`。
- [x] **TODO-01 [P1] · Orchestrator 完整定义准入与快照读写一致性**。新增 `WorkflowNodeMapper.selectAllByWorkflowDefinitionId`，保留原查询的启用过滤。巡检和启动按全部节点与边校验，冻结完整拓扑。Console 与 Orchestrator 仅对启用业务节点校验执行依赖。同步调整 `WorkflowLaunchSnapshotSupport` 与 `WorkflowRunExecutionSnapshot`，仅强制启用 JOB 具备作业元数据，保留归属和引用检查。用 PostgreSQL 19 验证禁用第二个 END 仍拒绝且零写入，禁用 JOB 配禁用边可启动、反序列化、恢复和重放且不派发该 JOB，启用 JOB 缺元数据仍拒绝。
- [x] **TODO-02 [P1] · 恢复/跳点/单节点补偿与旧 v1 快照拓扑准入闭环**：`WorkflowGraphValidator` 新增 `requireValidRunTopology(WorkflowRunEntity)`（有冻结图验冻结图，无原图且版本无法核实时拒绝，整图重放与容量等待保留现有拒绝逻辑）；接入 `WorkflowRunManagementApplicationService#resume`（占槽前拦截，保持 `PAUSED`、零占槽、零派发）、`#skipNodeInternal`（改节点状态前拦截）、`WorkflowNodeReplayTargetResolver#resolve`、`WorkflowRunReplayPreviewService` 与 `DefaultWorkflowRunLaunchService#validateFrozenSnapshotTopology`；补 `PAUSED` 多 `END` 恢复拒绝与 `FAILED` 多 `END` 跳点/单节点重放拒绝测试。
- [x] **TODO-03 [P1] · 自定义/小写 `START` 编码整图重放断链修复**：`WorkflowRunReplaySourceResolver#resolve` 改为优先从 `executionSnapshot.nodes()` 按 `nodeType == START`（且启用）提取真实入口 `nodeCode`（无唯一启用入口时拒绝）再查 `workflow_node_run`；同步将 `DefaultPartitionDispatchService.java:142` 的初始节点过滤改为按 `nodeType` 判定；补小写 `'start'`/`'end'` 完结后整图重放源解析单测。
- [x] **TODO-04 [P1] · Console 配置初始化/复制/同步/发布回滚与改调度入口收口**：`TenantConfigInitApplyHandlers`（含 `dryRun` 预检）与 `TenantWorkflowDefinitionApplySupport#upsertWorkflowDefinition`（适配 `#1785` 去除 `TenantDefinitionConfigMappers` 后的 4 Mapper 签名）在提交图结构时统一接入 `WorkflowDagValidator`，并在启用或开启调度时调用 `workflowDagInspector.requireValidDag`；`DefaultWorkflowDefinitionService#updateSchedule` 在 `enabled || scheduleEnabled` 时由 `requireSavedJobReferences` 升级为 `requireValidSavedWorkflow`。
- [x] **TODO-05 [P1] · 前端 `NodeSearchBox.vue` 六节点类型图标映射修复**：`batch-console` `src/views/workflow/designer/toolbar/NodeSearchBox.vue` 改用共享 `WORKFLOW_NODE_ICONS`（补齐 `WAIT`、`TASK` 强类型映射），修复 `npm run typecheck` 的 `TS7053` 编译错误，并在 `NodeSearchBox.test.ts` 增加 `WAIT`/`TASK` 搜索定位用例。
- [x] **TODO-06 [P2] · 历史 `TASK` 节点“存量只读保留、禁止新建与复制”双端闭环 + 枚举白名单**：前端 `WorkflowDesigner.vue#duplicateSelection` 禁止复制 `START`/`END`/`WAIT`/`TASK`；后端 `WorkflowDagValidator` 新增 `validateForWrite(..., retainedLegacyTaskCodes)`（`create` 传空集禁建任何 `TASK`，`fullUpdate` 与配置导入更新仅放行该定义已存 `TASK` 编码，拒绝复制新增 `task_dup_*`），同时显式校验 `nodeType` / `edgeType` 合法枚举（将 `TenantWorkflowDefinitionApplySupport` 旧默认边类型 `"NORMAL"` 对齐为 `"SUCCESS"`，在持久化前提供准确的节点或边错误）；更新两处新建占位夹具为 `"WAIT"` 并补齐 PG“新建拒、存量往返通、复制新增拒”三路径集成测试。
- [x] **TODO-07 [P2] · 前端网关角色改连残留 `joinMode` 清理与选中无脏副作用**：`useDesignerStore.ts` 在删边、删节点、重连边及禁用边切换使 `GATEWAY` 有效入边 `< 2` 时自动清除 `attrs.joinMode` 与 `attrs.joinThreshold`，`workflowSaveMapper.ts` 序列化非汇聚节点时同步剔除残留汇聚字段；`GatewayNodeForm.vue` 消除被动选中缺省汇聚网关时 `watch(..., { immediate: true })` 触发 `store.updateNode` 污染 `undoStack` 与 `dirty` 的副作用。
- [x] **TODO-08 [P2] · 前端 `dagValidators.ts` 多起止存量图诊断对齐**：反向可达性（`cannotReachEnd`）改为从全部启用 `END` 反向遍历（使多 `END` 存量图打开修复时同步高亮死路分支），并对多/缺 `START` 图上 `inDegree === 0` 的孤立业务节点补齐入度报错，对齐后端 `WorkflowTopologyValidator` 结论。
- [x] **TODO-09 [P2] · 静态门禁整改与双仓提交验收**。修正 `WorkflowTopologyValidatorTest.java:99,243,260,281` 和 `WorkflowDagValidatorTest.java:351` 的 5 处英文注释，以及 `DefaultWorkflowNodeDispatchServiceAllTypesTest.java:345,356` 的 2 处 `java.util.List`。按第四节覆盖新增文件并复跑双仓门禁，记录整合后的结果。切换验收另见[实施方案 WF-END-04](../plans/workflow-single-end-plan-2027-01-02.md)。

---

## 四、当前已验证基线与提交前必过门禁

- **当前已验证事实**：
  - 后端隔离副本定向测试 21 类 419 项（含 PostgreSQL 19.0 容器集成测试）及当前工作区 7 个核心单测套件通过；
  - 三租户覆盖包 `ta/tb/tc-coverage-example.xlsx` 实表校验全部工作流均为唯一 `START` + 唯一 `END`；
  - 配对前端 `vitest` 设计器单测 26 个文件 187 项通过，`gen:api:check` OpenAPI 对齐通过；
  - 当前增量使用独立 Git 索引和临时对象目录模拟所有 Java 文件暂存。`check-comment-language.py --paths` 对变更文件报 5 处，`check-java-fqn-diff.py --staged` 报 2 处。前端 typecheck 的 TS7053 为前轮实测。
  - 静态复核补充。整图重放源 `WorkflowRunReplaySourceResolver.java:57–62`、重放还原 `WorkflowRunReplaySnapshotResolver.java:148–156`、容量等待 `WorkflowLaunchWaitSnapshot.java:82–84` 均拒绝空解析结果，v1 在 `WorkflowRunExecutionSnapshot.java:69–75` 返回 null。不能从下游提前返回推断 v1 可以整图重放。
  - Console 的 `ConsoleApiExceptionHandler.java:377–401,414,470` 把 PostgreSQL 23514 映射到 VALIDATION_ERROR（400），未实测非法请求的 HTTP 响应。
- **整改后提交前必跑验收命令**：
  1. 后端静态门禁。在完整暂存或临时索引中用 `python3 scripts/ci/check-java-fqn-diff.py --staged`，对所有变更 Java 路径执行 `python3 scripts/ci/check-comment-language.py --paths ...`，运行 `python3 scripts/ci/check-java-readability.py`、主干 #1784 的 `python3 scripts/ci/check-java-control-flow.py` 和文档门禁。提交后再使用 FQN 的 `--base-ref origin/main` 与控制流的 `--base origin/main` 检查提交差异。FQN 的 base-ref 比较 base...HEAD，不能覆盖未提交文件。
  2. 后端单元与 PostgreSQL 19 集成回归：覆盖全部受改/新增测试类（新增：全量节点/边双反例 PG 启动测试、`PAUSED` 多 `END` 恢复拒绝、小写 `'start'` 重放源解析、`TASK` 存量保留 vs 新建/复制拒绝 PG 集成测试、`batch-init` 拓扑拒绝测试）；
  3. 前端门禁：`npm run typecheck`、`npx vitest run src/views/workflow/designer`、`npm run gen:api:check`。
- **二轮收口复核结果（2027-01-02，`TODO-00..TODO-09` 全部闭环）**：
  - 后端主干已快进对齐 `origin/main@dcc7363a3`，临时索引全量静态门禁（`check-java-fqn-diff.py --staged`、`check-comment-language.py`、`check-java-readability.py`、`check-java-control-flow.py`）与文档门禁（`check-docs-structure.py`、`check-code-doc-references.py`、`check-doc-timestamp-policy.py`）全部 0 告警通过；
  - 后端测试：`batch-common` 全量通过；`batch-console-api` 定向 15 类单元测试与 PostgreSQL 19 集成测试（含 TODO-04 `batch-init`/同步/改调度、TODO-06 枚举白名单与 PG 三路径 `TASK` 保留/禁增、四入口契约矩阵、三租户覆盖包及 Excel 上传拷贝回归）全部通过；`batch-orchestrator` 全量 2547 项单测与 15 类 PG 19 集成测试（含 TODO-01 全量准入双向反例与快照反序列化/恢复/重放、TODO-02 `PAUSED`/`FAILED` 多终点拒绝、TODO-03 小写 `'start'` 重放源解析、`JobNodeDispatchIntegrationTest` 104/104）全部通过；
  - 配对前端 `batch-console`：`npm run typecheck`（0 错误）、`npx vitest run src/views/workflow/designer`（26 文件 / 192 用例全绿）、`npm run gen:api:check`、`npm run check:i18n`（9294 键对齐）、`npm run check:ui-antipatterns`、`npm run check:css-tokens`、`npm run lint:check` 全部通过。
