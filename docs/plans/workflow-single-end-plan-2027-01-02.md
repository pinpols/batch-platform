# WF-END-0102 · 工作流单入口、单出口与显式分叉汇聚实施方案

2027-01-02 · 双仓本地实施中，已完成交叉代码复核并形成[统一优化收口方案](../review/workflow-topology-2027-01-02.md)（待按步骤 0–4 完成主干 `#1784`/`#1785` 对齐、阻断项修复与门禁复验后提交）。目标后端基线 `origin/main@dcc7363a3`，配对前端 `f4e77ccf`。责任范围为 `batch-common`、Console 工作流与配置包、Orchestrator 及 `batch-console`。进度见[待办总表](todo-master.md)。

## 1. 规则和范围

新建工作流默认预置唯一 `START`（默认编码 `'START'`）和唯一 `END`（默认编码 `'END'`）。服务端对所有工作流强制 `START` 和 `END` 各有且仅有一个，存量定义和冻结快照无豁免。**按节点类型（`nodeType`）识别起止边界，不依赖 `nodeCode` 或显示名**。起止边界节点必须 `enabled = true`，禁用多余 `END` 不能绕过数量检查。编辑中的未完稿拓扑仅保存在前端本地草稿（`useDesignerLocalDraft`），服务端所有持久化入口（`create`、`fullUpdate`、复制、配置包导入与版本恢复）一律要求完整合法拓扑，并继续要求至少包含一个启用的可执行业务节点（空白 `START -> END` 骨架禁止落库与发布）。

`START` 无入边且有效出边恒为 `1`；`END` 有效入边恒为 `1` 且无出边。先校验节点编码唯一性、边端点引用、生效子图一致性、无环和起止边界数量，再沿有效边做正向（`START` 出发）和反向（`END` 反向）双向可达性检查：每个启用节点都必须能从唯一 `START` 到达且能到达唯一 `END`。结构可达性不能替代运行期条件判定。

**定义写入、配置包预检/提交与运行准入均须执行同一图契约；运行期推进同步改为按 `nodeType` 识别起止边界，终态聚合语义保持不变。**
- **修正运行期硬编码 `nodeCode` 断链**：当前 `Orchestrator` 中 `DefaultWorkflowDagService`、`DefaultWorkflowRunLaunchService`、`TaskOutcomeDagProgressor`、`DefaultWorkflowNodeDispatchService`、`WorkflowRunResumeProgressor`、`SensorStateMachine` 与 `WorkflowRunManagementApplicationService` 共 7 个运行类存在按大写 `WorkflowNodeCode`（`"START"` / `"END"`）字面量匹配 `nodeCode` 的历史实现，会导致前端模板小写 `'start'`/`'end'` 或自定义边界编码启动 0 派发或终点漏拦截。实施时统一改为按 `nodeType == START / END`（`DagNodeResolution#nodeType` 及冻结图节点类型）识别唯一入口与出口。
- **补齐网关暂停/恢复载荷持久化**：`DefaultWorkflowNodeDispatchService#dispatchGatewayNode` 在写入 `GATEWAY` 的 `workflow_node_run` 时必须同步持久化 `sourcePayloadProtected`，防止实例在 `GATEWAY` 处发生 `PAUSE -> RESUME` 时 `WorkflowRunResumeProgressor` 丢失根参数与网关后 `CONDITION` 边求值上下文。
- **保持终态判定不变**：`END` 不派 Worker。保持 `WorkflowNodeTerminalFinalizer` 对冻结图、各启用业务节点最新 `run_seq`、失败、级联跳过和终态写入的聚合判断；先到 `END` 不得提前终结慢分支，也不将“必须激活 `END`”设为全跳过场景的终态前提。

### 1.1 统一分支与汇聚范式（已定稿，实施中）

**串行直连；两条及以上路径分叉或重新汇合时，统一由显式 `GATEWAY` 承担，禁止 `END` 和业务节点隐式汇聚，禁止同一个 `GATEWAY` 同时既汇聚又分叉。** 唯一 `END` 只标识流程出口，不承担多路等待；`GATEWAY` 只负责流程放行控制，真正的数据合并、计数、对账由下游独立 `JOB` 执行；已经汇聚为单路后不再为 `END` 叠加多余网关。不强求分叉和汇聚按编号成对，一个汇聚网关可以收敛多条上游分支。

| 节点或角色 | 有效入边 | 有效出边 | 约束 |
|---|---:|---:|---|
| `START` | `0` | `1` | 必须 `enabled=true`；并行起步先接分叉 `GATEWAY` |
| `JOB` / `WAIT`（含历史存量 `TASK`） | `1` | `≥1` | 保留业务节点直接拉出 `SUCCESS` / `FAILURE` 等结果分支的能力；普通并行分发或条件路由优先使用分叉 `GATEWAY`；新图仅开放 `JOB` / `WAIT`，`TASK` 仅维持历史存量兼容 |
| `GATEWAY`（分叉角色） | `1` | `≥2` | 由出边 `edgeType` 与 `conditionExpr` 决定实际触发分支；**禁止**配置 `joinMode` / `joinThreshold` |
| `GATEWAY`（汇聚角色） | `≥2` | `1` | **必须显式配置** `joinMode`（`ALL` / `ANY` / `N_OF`）；汇聚后若需再次分叉，必须拆为“汇聚网关 → 分叉网关”两级节点（禁止 `入 ≥2 且 出 ≥2` 的混合网关，亦禁止 `入=1 且 出=1` 的空转网关） |
| `END` | `1` | `0` | 必须 `enabled=true`；只接单路，**禁止**配置 `joinMode` / `joinThreshold` |

**生效子图与边属性硬约束**：
1. `START` 与 `END` 禁止 `enabled = false`；任何 `enabled = true` 的边禁止连接 `enabled = false` 的源或目标节点（防止静默悬空断路）。
2. 表中“有效入边 / 有效出边”、`N_OF` 阈值范围（`1 ≤ joinThreshold ≤ 有效入度`）及正反向可达性，统一按 `enabled = true` 的有效节点与有效边计算；重新启用节点或边时必须重新通过完整校验。
3. 禁止多条有效入边直接接入 `JOB`、`WAIT`、`TASK` 或 `END`；禁止在非汇聚节点（含单入边分叉网关、业务节点、`START`、`END`）上配置 `joinMode` 或 `joinThreshold`。
4. 汇聚配置缺失时前端编辑器可默认预选 `ALL` 并显式写入提交载荷，后端校验器不得静默补默认值。
5. **非 `CONDITION` 边禁止携带非空 `conditionExpr`**（清理前端模板在 `SUCCESS` 边上误用 `label` 落入 `condition_expr` 的污染）。
6. 画布向已有入边的业务节点或 `END` 连入第二条边时，前端可提示自动插入汇聚 `GATEWAY`（保留原入边条件并由用户确认 `ALL` / `ANY` / `N_OF`），但不得静默改写跨节点输出引用或把依赖源节点输出的边条件移到网关之后。

### 1.2 汇聚策略与条件求值边界

| 业务要求 | 网关配置 | 运行与验证边界 |
|---|---|---|
| 所有必需分支均成功后继续或结束 | `ALL`，入边 `SUCCESS` | 任一必需分支未完成时不放行；任一分支失败或普通条件跳过则汇聚网关级联 `SKIPPED` |
| 各固定分支无论成败都跑完后执行善后清理 | `ALL`，入边 `ALWAYS` | 普通 `SKIPPED` 不命中 `ALWAYS`；不能用于可能被上游条件裁掉的可选分支 |
| 确定互斥的条件分支回到主线 | `ANY`，各路径入边 `SUCCESS` | 配合条件缺值保护验证 `<` / `=` / `>` 与缺值；`ANY` 本身不保证互斥、不取消其他分支 |
| 主作业成功或失败补偿**成功**后汇合收尾 | `ANY`，主路径与补偿路径入边均为 `SUCCESS` | **主备双败**时两条 `SUCCESS` 入边均不命中，`ANY` 网关级联 `SKIPPED` 不误触发下游；主作业 `FAILED` 且补偿 `SUCCESS` 时，整条 `WorkflowRun` 终态仍保持 `FAILED`（补偿负责善后，不洗白主作业失败记录） |
| 任一路满足即可继续 | `ANY` | 首次命中只放行一次，慢分支继续运行至终结才结束整个 `WorkflowRun` |
| 三路中至少两路成功即可汇总 | `N_OF`，`joinThreshold = 2` | 阈值为 `1` 至有效入度的整数；晚到分支不重复触发下游，下游汇总 `JOB` 须容忍部分缺失输入 |

**三项运行期求值硬边界**：
1. **入边命中计数**：计数对象是命中的有效入边。普通条件未命中与级联跳过（`SKIPPED`）不命中 `SUCCESS` 或 `ALWAYS`；仅人工跳过（`OPERATOR_SKIPPED`）保留既有放行特例。全部入边上游进入终态仍未满足汇聚条件时，按 `canNeverFire` 向后级联写入 `SKIPPED`。
2. **条件表达式缺值安全（`WorkflowConditionEvaluator` 修复）**：当前 `compareComparable` 在操作数为 `null` 时退化为空串 `""` 字典序比较，导致启动参数缺 `amount` 时 `amount < 10000` 误判为 `true`。`WF-END-03` 同步修正：**有序比较运算符（`>`、`>=`、`<`、`<=`）任一侧为 `null`（或无法同时按数值/同构可比值解析）时一律返回 `false`**，仅 `=` / `==` / `!=` 允许对 `null` 做相等性判断。
3. **可选并行分支**：若业务要求“只等待实际被条件激活的全部分支”，现有 `ALL` / `ANY` / `N_OF` 不能单网关直表，须将每条可选支路建模为“执行分支 vs 互斥旁路经 `ANY` 小汇合”，再由外层 `ALL` 网关汇合各支路结果，禁止自动改写。本期不新增隐式动态 OR-Join 策略。

**依据与参考**：主干 `DefaultWorkflowDagService` 第 316–336、603–625 行按入边匹配计数；参考 [Camunda 并行网关](https://docs.camunda.io/docs/components/modeler/bpmn/parallel-gateways/)、[Camunda 排他网关](https://docs.camunda.io/docs/components/modeler/bpmn/exclusive-gateways/)、[AWS Step Functions Parallel](https://docs.aws.amazon.com/step-functions/latest/dg/state-parallel.html) 与 [Apache Airflow Trigger Rules](https://airflow.apache.org/docs/apache-airflow/stable/core-concepts/dags.html)，强制显式汇聚网关为本平台提升画布可读性与静态可验证性的统一工程规范。

## 2. 现状差异与统一准入规则

当前后端存在 **4 套** 独立图校验实现且口径不一：
1. `Console` 保存校验 `WorkflowDagValidator`：要求 1 个 `START`、`≥1` 个 `END`、`≥1` 个可执行节点，未限制多 `END`、业务节点多入边和混合网关；
2. `Console` 已存定义诊断 `WorkflowDefinitionDagInspector`：报 `MULTIPLE_END`，但在 `endNodes.size() > 1` 时跳过反向终点可达性检查；
3. `Console` Excel 配置包预检 `WorkflowGraphTopologyValidator`：允许 `endCodes ≥ 1`，未限制非网关多入边、混合网关及非汇聚节点 `joinMode`；
4. `Orchestrator` 启动准入与后台巡检 `WorkflowGraphValidator`：以全部 `END` 做反向可达性，**当前甚至未校验 `START/END` 缺失或多余数量及可执行节点数 > 0**（`startCodes` 或 `endCodes` 为空时直接跳过 `V2`/`V3`）。

[前轮复核](../review/over-extraction-and-data-structures-2027-01-02.md)中记录的双 `END` 放行现象属于上述旧口径，自本方案起废止。**所有入口统一采用同一图拓扑契约，不得按创建日期、版本号、启用状态或客户端标记放行不合规拓扑。**

| 场景 | 统一准入处理 |
|---|---|
| 创建、全量保存、复制、配置包预检/提交、版本恢复 | 预检与落库前必须通过同一套拓扑与度数校验；失败不得部分写入或发布缓存刷新事件 |
| 存量不合规定义（多 `END`、隐式汇聚、混合网关等） | 诊断明确列出冲突节点与边；允许只读查看、停用和人工编辑修正，修正合规后才允许保存、启用或开启调度 |
| 已启用定义、排队请求、延迟触发 | 切换后在 `Orchestrator` 执行准入前强制复核实际图，禁止启动不合规定义，不得因已启用或已入队跳过校验 |
| 冻结快照、恢复、补偿和重跑 | 不合规历史冻结快照禁止继续派发或重跑；保留原快照供审计查询，不改写历史记录，也不静默切换到新版本重跑 |
| 切换时仍有旧拓扑在途实例 | 切换前暂停相关新触发并排空在途实例；仍有未终结实例时暂缓切换并输出清单，不自动终止或删除运行态数据 |

## 3. 实施拆分

### WF-END-01 · 存量盘点与仓内种子/覆盖包整改清单

1. **目标库只读盘点 SQL**（按授权租户执行，覆盖起止边界、有效入出度、混合/空转网关、非网关隐式汇聚、缺失或越界 `joinMode`、非条件边残留 `condition_expr`；尚未在生产库执行）：

```sql
WITH active_nodes AS (
    SELECT d.tenant_id, d.id AS workflow_definition_id, d.workflow_code, d.version,
           d.enabled AS wf_enabled, d.schedule_enabled,
           n.node_code, upper(n.node_type) AS node_type, n.enabled AS node_enabled, n.node_params
    FROM batch.workflow_definition d
    LEFT JOIN batch.workflow_node n
      ON n.tenant_id = d.tenant_id AND n.workflow_definition_id = d.id
    WHERE d.tenant_id = :'tenant_id'
),
active_edges AS (
    SELECT e.tenant_id, e.workflow_definition_id, e.from_node_code, e.to_node_code,
           upper(e.edge_type) AS edge_type, e.condition_expr
    FROM batch.workflow_edge e
    WHERE e.tenant_id = :'tenant_id' AND e.enabled IS TRUE
),
node_degrees AS (
    SELECT n.*,
           (SELECT count(*) FROM active_edges e
             WHERE e.workflow_definition_id = n.workflow_definition_id AND e.to_node_code = n.node_code) AS in_deg,
           (SELECT count(*) FROM active_edges e
             WHERE e.workflow_definition_id = n.workflow_definition_id AND e.from_node_code = n.node_code) AS out_deg
    FROM active_nodes n
    WHERE n.node_code IS NOT NULL
)
SELECT workflow_code, version, wf_enabled, schedule_enabled, node_code, node_type, node_enabled, in_deg, out_deg
FROM node_degrees
WHERE (node_type IN ('START', 'END') AND node_enabled IS NOT TRUE)
   OR (node_enabled IS TRUE AND (
         (node_type = 'START' AND (in_deg <> 0 OR out_deg <> 1))
      OR (node_type = 'END' AND (in_deg <> 1 OR out_deg <> 0))
      OR (node_type IN ('JOB', 'WAIT', 'TASK') AND (in_deg <> 1 OR out_deg < 1))
      OR (node_type = 'GATEWAY' AND NOT ((in_deg = 1 AND out_deg >= 2) OR (in_deg >= 2 AND out_deg = 1)))
   ))
ORDER BY workflow_code, version, node_code;
```

同时结合起止节点计数查询（`starts <> 1 OR ends <> 1 OR executable_nodes < 1`）输出按租户、版本和调度状态区分的盘点清单。

2. **已核实的仓内必改验收资产与种子清单**（实施 `WF-END-03` 时必须同步迁移，否则 CI 与每日严格模拟必挂）：
   - **三租户严格验收覆盖包**：`test-data/tenant-config-packages/coverage-examples/generate.py` 第 135–137 行（`TA/TB/TC_WF_BRANCH_{ALL,ANY,N_OF}` 中 `FALLBACK -> END` 与 `MERGE -> END` 双边直连 `END`）须改为经显式 `ANY` 收尾汇聚网关后单边进 `END`，并重生成 `ta/tb/tc-coverage-example.xlsx`（注意主路径 `MERGE` 与异常备路径 `FALLBACK` 入边改为 `SUCCESS`）；
   - **共享多租户测试种子**：`batch-test-support/src/main/resources/db/testdata/multi-tenant-seed.sql` 第 435–484 行（`TA_WF_SETTLEMENT`、`TB_WF_RECONCILE`、`TC_WF_RISK_PIPELINE` 的 `START -> END` 空骨架补齐合法业务节点或调整启用状态）及 `scripts/db/test-seed/platform_edge_cases.sql` 第 49–69 行（补齐 `2102`/`2103` 合规起止与度数拓扑）；
   - **存量单测/集成测试套件**：全仓 31 个直接构造工作流拓扑的后端测试类与配对前端设计器测试同步迁移至新范式，并将双 `END`、隐式汇聚、混合网关转为负向拒绝断言。

### WF-END-02 · 前端编辑器、`WAIT`/`TASK` 透传兼容与六模板先行

1. **校验与交互收口（`batch-console`）**：
   - 在 `src/views/workflow/designer/validators/dagValidators.ts` 同步实施：唯一 `START`（入 0 出 1）、唯一 `END`（入 1 出 0）、业务节点（入 1 出 ≥1）、`GATEWAY` 二选一角色（分叉 `入 1 出 ≥2` 且禁配 `joinMode`；汇聚 `入 ≥2 出 1` 且必填 `joinMode`）、反向到达唯一 `END` 检查，以及非 `CONDITION` 边禁填条件表达式。
   - 新画布默认预置大写 `'START'` 与 `'END'` 节点；已有 `START`/`END` 时禁止再次拖入或粘贴同类边界，删除唯一边界时拦截提示。
   - `workflowSaveMapper.ts` 仅当 `edgeType === 'CONDITION'` 时将表达式映射至 `conditionExpr`，避免普通边 `label` 污染后端 `condition_expr`；汇聚网关默认预选 `ALL` 并显式写入 `nodeParams.joinMode`。
   - **存量 `WAIT` / `TASK` 节点画布无损透传与禁复制**：扩展 `types.ts`、`definitionToGraph.ts` 与 `NodeSearchBox.vue`（统一复用 `WORKFLOW_NODE_ICONS`）接纳 `'WAIT'` 与历史 `'TASK'`，在画布上以**只读配置透传节点**展示并参与连线度数校验（消除打开含 `WAIT` 定义抛 `Unsupported Workflow node type: WAIT` 的崩溃），保存时通过 `workflowSaveMapper.ts` 原样保真回传 `nodeParams` / `timeoutSeconds` 等全部持久化字段；左侧新建节点面板仍只开放 `JOB` 与 `GATEWAY`，画布复制快捷键禁止克隆 `START`/`END`/`WAIT`/`TASK`；当 `GATEWAY` 删边改连为分叉角色（有效入边 `< 2`）时自动清理残留 `joinMode`/`joinThreshold`，且被动选中节点不污染 `dirty/undo` 状态。
2. **六个内置模板（`src/views/workflow/designer/templates/templates.ts`）整改矩阵**（统一使用大写 `START` / `END` 节点编码，清理非条件边 `label`）：

| 模板 | 整改目标 |
|---|---|
| `linear3` | 保留 `START → JOB A → JOB B → JOB C → END` 串行直连，起止 `nodeCode` 统一改为大写 `'START'` / `'END'` |
| `fanOut` | 删去三个独立 `END` 与 `SUCCESS` 边上的 `branch_*` 伪标签，改为 `START → FORK(GATEWAY) → 3 路 JOB → JOIN(GATEWAY, joinMode='ALL') → END` |
| `fanIn` | 删去 `SUCCESS` 边伪标签，增加显式 `JOIN(GATEWAY, joinMode='ALL')`，两路 `JOB` 经 `ALL` 网关汇聚后单边接 `END`（仅需合并业务数据时才在网关后加汇总 `JOB`） |
| `conditionalBranch` | `START → ROUTER(GATEWAY)` 按 `amount >= 10000` 与 `amount < 10000` 两条 `CONDITION` 边路由至两路 `JOB`，再经 `JOIN(GATEWAY, joinMode='ANY')`（两条 `SUCCESS` 入边）单边接 `END`；覆盖 `<`、`=`、`>` 与 `amount` 缺值（缺值两路均不命中、级联 `SKIPPED`） |
| `failureCompensation` | `START → MAIN_JOB`；`MAIN_JOB --(SUCCESS)--> JOIN(GATEWAY, joinMode='ANY')`，`MAIN_JOB --(FAILURE)--> FALLBACK_JOB --(SUCCESS)--> JOIN(ANY) --> END`。确保主备双败时 `JOIN(ANY)` 级联 `SKIPPED` 不误放行，并在模板描述中注明“主作业失败且补偿成功时，工作流终态仍记为 `FAILED`” |
| `nOfJoin` | 保留 `FORK → 3 路 JOB → JOIN(GATEWAY, joinMode='N_OF', joinThreshold=2) → SUMMARY_JOB → END`，起止编码统一大写，验证慢分支未完不提前终结实例与汇总作业容忍部分输入 |

### WF-END-03 · 后端四入口统一拓扑校验内核与运行边界修复

1. **提炼单一共享拓扑校验内核，收口全部 4 套校验入口**：
   - 在 `batch-common`（扩展 `WorkflowGraphs` 或同包纯函数校验器）收敛统一的无 I/O 拓扑与度数规则（唯一启用 `START/END`、至少 1 个启用可执行节点、生效子图无悬空禁用端点、无环、正反向双向可达、各节点类型入出度表、禁止混合/空转网关、仅汇聚网关必填且只允许汇聚网关配置 `joinMode`/`joinThreshold`、非 `CONDITION` 边禁带 `conditionExpr`）；
   - 统一接入 **4 个** 权威入口，消除规则漂移：
     1. `WorkflowDagValidator`（`Console` 创建、全量修改、复制、配置批量初始化/同步/发布回滚与版本恢复，联动 `DefaultWorkflowDefinitionService`、`TenantWorkflowDefinitionApplySupport` 与 `TenantConfigInitApplyHandlers`；校验节点/边枚举白名单，并按持久化状态区分“保留存量 `TASK` 节点”与“禁止新建/复制新增 `TASK` 节点”）；
     2. `WorkflowDefinitionDagInspector`（`Console` 已存图诊断及启用/开启调度/`updateSchedule` 准入，沿用并补齐 `MISSING_START`、`MULTIPLE_START`、`MISSING_END`、`MULTIPLE_END`、`UNREACHABLE_FROM_START`、`CANNOT_REACH_END` 及度数/混合网关诊断码，多 `END` 存量图同样执行死路诊断并仅对启用节点核查关联 `JobDefinition`）；
     3. `WorkflowGraphTopologyValidator`（`Console` Excel 配置包导入预检与提交，确保 `preview` 与 `apply` 零口径差）；
     4. `WorkflowGraphValidator`（`Orchestrator` 全部启动准入、`PAUSED -> RESUME` 占槽前准入、`skipNode` 推进准入、`WORKFLOW_NODE`/整图重放快照准入与后台 `WorkflowValidatorReconciler` 巡检：通过 `selectAllByWorkflowDefinitionId` 按**完整定义全量节点与全量边**校验拓扑并固化至快照，同时仅对启用子图校验作业引用/冻结作业快照与派发执行，快照读取同步区分禁用 JOB 与启用 JOB 的元数据要求。整图重放及容量等待保留对无冻结图 v1 的拒绝，无法核实原版本时禁止使用当前定义替代）。
2. **三项运行期配套修复**：
   - `Orchestrator` 运行推进与重放源解析（含 `WorkflowRunReplaySourceResolver` 按快照 `nodeType == START` 解析真实入口编码、`DefaultPartitionDispatchService` 按 `nodeType` 过滤）统一按 `nodeType`（而非 `WorkflowNodeCode` 字符串常量）定位 `START` 与 `END`；
   - `DefaultWorkflowNodeDispatchService#dispatchGatewayNode` 写入 `sourcePayloadProtected`；
   - `WorkflowConditionEvaluator` 有序比较（`>`、`>=`、`<`、`<=`）遇到 `null`（或非同构不可比值）统一返回 `false`。
   - 无需新增数据库表、运行状态枚举或唯一索引。

### WF-END-04 · 双仓分层验收与切换

1. **五入口同图契约一致性测试**：对同一组正反例图集，逐一断言前端 `dagValidators.ts`、直调 Console 保存 API、Excel 配置包 `preview/apply`、已存图诊断 API、启用/调度开启及 Orchestrator 启动准入结论完全一致。必须覆盖：`0/1/2` 个 `START` 或 `END`、小写/自定义编码 `start`/`end`、禁用边界、有效边连禁用节点、`START` 多出边、单 `END` 多入边、业务节点多入边隐式汇聚、混合网关（`入≥2, 出≥2`）、空转网关（`入=1, 出=1`）、非汇聚节点带 `joinMode`、汇聚网关缺 `joinMode`、`N_OF` 阈值越界、非 `CONDITION` 边带 `conditionExpr`、含 `WAIT`/`TASK` 节点画布打开与无损回存、合法串行直连与合法显式汇聚图。
2. **持久化事务与并发隔离（真实 PostgreSQL 19）**：验证不合规图在 API 保存与配置包导入时原子拒绝（不落半张图、不写脏版本快照、不发缓存刷新事件），跨租户隔离与 `expectedVersion` 乐观锁行为不退化。
3. **运行期全场景回归**：
   - 并行快慢分支（`ANY` / `N_OF` 提前放行下游，慢分支未终结前 `WorkflowRun` 保持 `RUNNING`，终态与终态 Outbox 事件只提交一次）；
   - `conditionalBranch` 传入 `< 10000`、`= 10000`、`> 10000` 及**未传 `amount`（缺值两分支均跳过，不误走 `< 10000`）**；
   - `failureCompensation` 主成功、主败备成（终态保持 `FAILED`）、**主备双败（`ANY` 网关级联 `SKIPPED` 不越过网关）**；
   - `GATEWAY` 推进前后执行 `PAUSE -> RESUME`，验证 `sourcePayload` 与下游 `CONDITION` 求值不丢失；
   - 小写 `'start'`/`'end'` 或自定义 `nodeCode` 的合法单起止图完整跑通；不合规历史多 `END` 冻结快照重跑被拒且零新增派发/零业务写入；
   - 三租户覆盖包重生成后跑通配置包覆盖校验与 SIM 严格验证链路。
4. **切换与回退纪律**：切换前先完成模板、仓内种子/覆盖包与存量可调度定义整改；无法当场整改的存量定义先停用隔离并确认零在途实例；切换窗口暂停相关触发，待 Console 与 Orchestrator 全部副本升级至统一规则并校验排队请求后恢复。若升级后发现合法单 `END` 流程误拒或异常终结，先暂停受影响触发定位根因；**严禁通过放开多 `END` 调度或批量篡改历史冻结快照回退**。
5. **提交前联合复核待办收口**：两轮代码审核合并去重后的 **10 项必改待办（`TODO-00..09`）** 统一维护于[双仓待提交代码联合复核与统一收口方案](../review/workflow-topology-2027-01-02.md#三提交前统一整改待办清单两轮审核合并去重共-10-项)，逐项勾选并通过双仓门禁后再提交 PR。
