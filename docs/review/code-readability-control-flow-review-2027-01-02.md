# 前后端代码易读性与控制流深度审查报告（2027-01-02）

- **审查日期**：2027-01-02
- **代码基线**：`batch-platform` `origin/main@ee9796327`（3,363 个生产 Java 文件），配对前端 `../batch-console` `3772a770`（928 个非语言包/非生成类型生产 TS/Vue 文件）
- **审查范围与焦点**：`if / else / switch` 分支结构、长复合 `if` 条件具名提取、方法套方法（嵌套调用链）合理拍平与中间返回值承接、重复属性/Getter 获取收敛，以及**必须保留的重复重读边界（并发/异步/副作用红线）**
- **审查性质**：严格只读审查与整改方案设计，**未修改任何业务、测试、脚本或 SQL 代码**
- **关联规范与前序治理**：
  - 遵循 [`docs/coding-conventions.md`](../coding-conventions.md) §1.1（Builder 链提取）、§1.4（命令与上下文调用现场 & `PositionalArgsConventionTest` 3 层 AST 门禁）、§1.5（复合条件与命名布尔）、§1.7（控制流阶段与 `check-java-control-flow.py` 增量门禁）、§1.8（空值判断）；
  - 衔接已完成收口的 [Java 可读性阶段 9 计划](../plans/java-readability-phase-9-plan-2026-11-11.md)（`#1529`）与 [1.x 系统减法与架构收敛实施方案](../plans/system-simplification-1x-plan-2027-01-02.md)（`SIMP-1X-0102`，已被标记为 `DEL` 的死文件不再列入可读性微调，避免在待删代码上做无用功）。

---

## 一、全仓扫描整体结论：哪些已经守得很好，真正的改进点在哪里

先给客观基线数据，避免“为了改风格而全仓乱动”：

| 审查维度 | 后端 `batch-platform`（3,363 文件）实测现状 | 前端 `batch-console`（928 业务文件）实测现状 | 总体判断 |
|---|---|---|---|
| **1. `return/throw/break` 后的冗余 `else`** | 全仓仅 **2 处**（`EmailNotificationSender:102`、`ReceiveStep:278`），因 `check-java-control-flow.py` 已在 PR Gate 增量拦截 | 全仓仅 **4 处**（全部集中在 `oidcBatchCsv.ts`），其余文件基本遵循卫语句（Guard Clause） | **存量极干净**，仅需定点微调，无需全仓扫荡 |
| **2. `if-else-if` / `switch` / 嵌套三元** | 枚举穷举分支（如 `DefaultDiagnosisRuleEvaluator:76` 7 分支枚举路由）与三层嵌套三元（如 `ConsoleAiConversationService:209`、`WorkflowTerminalOutboxService:112`）存在十余处高价值升级点；词法扫描器（`SqlAtomicHandler`、`WorkflowConditionEvaluator`）的 `if-else` 属合理保留 | 状态/快捷键映射（`useKeyboardShortcuts.ts:53` 9 分支、`JobInstanceDetail.vue:1003`）可用字典表或 `switch` 收敛；HTTP 401 拦截链（`interceptors.ts:501`）属异构谓词优先级链，**必须保留 `if-else-if`** | **精确区分**：同源枚举/常量用 `switch` 穷举或字典表；异构优先级谓词保留 `if-else-if` |
| **3. 长复合 `if` 条件提取** | 大部分业务类已使用命名 `boolean`（如 `acceptedReplayIdentityDoesNotMatch`）；仍有 **6 处典型混合“两个不同校验阶段”或“两处完全重复的 5 项业务规则”** 值得提取 | `useJobBundleRecovery.ts:185/206`、`BatchDayWindow.vue:818/864` 存在 **8～9 项条件连写在一个 `if`**，混合了“权限/冻结状态 + 上下文未切走 + 业务前置”三类语义 | **重点整治**：跨两处重复的复合规则提领域谓词；单处混合多层语义的长 `if` 拆成命名 `boolean` |
| **4. 方法套方法（嵌套调用）拍平** | 因 `PositionalArgsConventionTest` 已拦截 ≥3 层实参嵌套，全仓深度 ≥4 的非 Stream/非声明式调用仅 **19 处**，其中 `TriggerCatchUpIdentity:25`、`WorkflowExecutionGraphAssembler:117`、`ReceiveStep:103` 等值得拍平为“上一步返回传入下一步” | 非数组链式操作（`.flatMap().map()`）的深层函数套函数为 **0 处**；但 **4 个导航组件重复写同一套 `new Set(visibleGroups.flatMap(...split(...)))`**，可提 1 个具名小函数 | **精准拍平**：只拍平隐藏了中间业务对象或有异常归因歧义的嵌套调用，不拆流畅的 2 层短表达式 |
| **5. 重复属性 / Getter 获取收敛** | 扫描出单方法内同一无副作用不可变访问 ≥4 次共 **398 处**，头部集中在 `request.target()`（15 次）、`context.result()`（14 次）、`command.request()`（14 次）、`ctx.connConfig()`（12 次）、`context.getAttributes()`（同方法重复取同一 key） | 头部集中在响应式异步动作前的 `opts.row.value` / `currentSession.value`；同时存在**大量跨 `await` 的 `opts.tenantId()` / `readActiveTenantIdOrNull()` / `isCurrent()` 重复读取** | **收益最大、也最需谨慎的领域**：纯不可变入参绑定一次局部变量极清爽；**跨事务锁、跨 `await`、跨租户切换的重读严禁合并！** |

---

## 二、逐类深度审查：问题清单、改前/改后范式与依据

以下按你指定的四个维度逐项列出**高价值可整改项（`READ-*`）**与**严禁误改的保留红线（`READ-KEEP-*`）**。

---

### 维度 A：`if / else / switch` 分支结构与嵌套三元表达式

#### A1. 可整改项清单

| ID | 仓库 / 位置 | 现状问题与阅读痛点 | 推荐改法（保持 100% 行为等价） | 验收测试 |
|---|---|---|---|---|
| `READ-BR-01` | 后端 `batch-console-api`<br>[`DefaultDiagnosisRuleEvaluator.java:76-90`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/diagnosis/rule/DefaultDiagnosisRuleEvaluator.java#L76) | 对有限枚举 `DiagnosisScenario` 用 7 分支 `if (scenario == ...) else if ... else { evaluateJobStuck(ctx); }`。最大隐患是**末尾 `else` 吞掉了枚举穷举检查**：未来 `DiagnosisScenario` 新增第 8 种场景时，编译器不报错，会静默落入 `evaluateJobStuck`。 | 改为 Java 25 **无 `default` 的穷举 `switch (scenario)`**（7 个枚举常量逐一 `case X -> evaluateX(ctx);`），由编译器强制保证新增枚举值必补分支。 | `DefaultDiagnosisRuleEvaluatorTest` 全绿 |
| `READ-BR-02` | 后端 `batch-console-api`<br>[`ConsoleAiConversationService.java:209-211`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/infrastructure/ai/ConsoleAiConversationService.java#L209) | **三层嵌套三元表达式**：`hasPrefix && hasBody && !startsWith ? prefix + " · " + body : (hasPrefix ? prefix : (hasBody ? body : cleaned))`，还把 `EmptyValues.isNotEmpty(prefix)` 与 `isNotEmpty(body)` 各算了两次。 | 提取 `hasPrefix`、`hasBody` 布尔局部变量，并用扁平的 3 行提前确定函数 `resolveConversationTitle(prefix, body, cleaned)`（依次 `if (hasPrefix && hasBody ...)`、`if (hasPrefix)`、`if (hasBody)`、兜底 `cleaned`）。 | `ConsoleAiConversationServiceTest` 标题生成用例全绿 |
| `READ-BR-03` | 后端 `batch-orchestrator`<br>[`WorkflowTerminalOutboxService.java:110-116`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/engine/WorkflowTerminalOutboxService.java#L110) | 用布尔 `succeeded` + 二层嵌套三元拼装 `operationStatus`（`succeeded ? SUCCEEDED : TERMINATED.equals(...) ? CANCELLED : FAILED`），阅读时需要来回跳看 `succeeded` 定义。 | 提取具名小辅助方法 `toReplayOperationStatus(String terminalStatus)`，用直白的多分支 `if` 或 `switch` 返回 `SUCCEEDED / CANCELLED / FAILED`，`succeeded` 直接由 `ReplayOperationStatus.SUCCEEDED.code().equals(operationStatus)` 导出，单一事实源。 | `WorkflowTerminalOutboxServiceTest` 及终态集成测试全绿 |
| `READ-BR-04` | 后端 `batch-console-api`<br>[`EmailNotificationSender.java:92-118`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/notification/service/EmailNotificationSender.java#L92) | `if (!config.containsKey(CONFIG_KEY_TO))` 分支在不抛错时本身无后续收件人需要校验，却写了 `} else {` 把 16 行收件人解析与邮箱正则循环向右多推了一层缩进。 | 在 `!config.containsKey(CONFIG_KEY_TO)` 分支检查完误用字段名后直接处理 `from`（或把 `validateRecipients(config)` 提为独立校验步骤，缺 `to` 时提前 `return`），消除 `else` 包裹。 | `EmailNotificationSenderTest` 全绿 |
| `READ-BR-05` | 后端 `batch-worker/import`<br>[`ImportIngressScanner.java:811-835`](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/runtime/ImportIngressScanner.java#L811) | `if ("MANIFEST".equals(binding.type())) ... else if ("CHANNEL".equals(binding.type())) ... else throw ...` 嵌套在 `for` 循环内部，混合了对象构造与合法性校验。 | 对 `binding.type()` 使用 `switch (binding.type()) { case "MANIFEST" -> ...; case "CHANNEL" -> ...; default -> throw ...; }`，并将 `toManifestBinding(binding, tenant, directory)` 拆为平级私有转换函数，主循环一眼看清分派结构。 | `ImportIngressScannerTest` 全绿 |
| `READ-BR-06` | 前端 `batch-console`<br>`batch-console/src/views/system/components/oidcBatchCsv.ts:58-114` | 单函数内有引号字段与无引号字段走大段 `if (...) { ... } else { ... }`，且两分支末尾第 86–94 行与第 105–113 行**完全重复了同一段 9 行“吞分隔符并处理行尾空列”的 `if / else break` 逻辑**。 | 将有引号读取抽为 `readQuotedField(line, i, delimiter)`（返回 `{ value, nextIndex } | { error }`），主循环合并唯一一份分隔符推进逻辑，4 处冗余 `else` 自然清零。 | `oidcBatchCsv.test.ts` 全绿 |
| `READ-BR-07` | 前端 `batch-console`<br>`batch-console/src/composables/useKeyboardShortcuts.ts:53-73` | 9 分支 `if (part === 'mod') ... else if (part === 'alt') ...` 做纯键值到展示符号的映射。 | 将 8 个固定修饰键收敛为顶层只读字典 `KEY_LABELS: Record<string, { mac: string; other: string }>`，循环内查表命中即返回，未命中再走 `part.length === 1 ? part.toUpperCase() : part`，从 22 行梯子缩为 4 行直白查表。 | `useKeyboardShortcuts.test.ts` 全绿 |

#### A2. 分支结构【必须保留原样】的反例（禁止机械改成 `switch` 或 Map）

- **`READ-KEEP-BR-01`（异构优先级谓词链）**：前端 `batch-console/src/api/interceptors.ts:501-590` 的 401 处理链（`isTokenExchangeRequest` → `isSessionAuthRequest` → `isStepUpAuthError` → `isAuthFactorMutationRequest` → `!cfg._refreshAttempted`）与后端 [`WorkflowRunObjectContextProvider.java:105-115`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/application/audit/context/WorkflowRunObjectContextProvider.java#L105) 的节点归类链（先判失败、再判 `isResultUnconfirmed`、再判等待、最后判未启动）。它们的分支条件**不是互斥枚举值，而是有严格业务优先级的布尔谓词**，保留 `if / else if` 或卫语句 `return` 最能体现“谁优先抢占”，绝不能硬凑策略表或 `switch`。
- **`READ-KEEP-BR-02`（字符级状态机词法扫描器）**：[`SqlAtomicHandler.java:296-320`](../../sdk/java/core/src/main/java/io/github/pinpols/batch/sdk/handler/atomic/SqlAtomicHandler.java#L296)、[`SqlStatementSplitter.java:134`](../../batch-worker/atomic/src/main/java/io/github/pinpols/batch/worker/atomic/sql/SqlStatementSplitter.java#L134)、[`WorkflowConditionEvaluator.java:242-255`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/WorkflowConditionEvaluator.java#L242) 需要同时判断双字符组合（`previous == '/' && current == '*'`）与单字符分支，现有 `if / else if` 紧凑清晰，强改 `switch` 反而要把双字符判断塞进 `default` 破坏对称性。

---

### 维度 B：长复合 `if` 条件提取（符合 `coding-conventions.md` §1.5）

**提取准则**：当 `if (...)` 同时混杂了 **≥3 项业务含义** 或 **把“结构空校验”与“业务身份比对”揉在一团** 时，提取具名局部 `boolean`（只用一次）或共享谓词方法（多处重复）；纯 `null` 防御与两项简单判断保持 inline，**严禁改变短路求值顺序**。

| ID | 仓库 / 位置 | 现状长 `if` 代码片段 | 推荐提取方式（保留短路顺序） |
|---|---|---|---|
| `READ-IF-01` | 后端 `batch-console-api`（**两处重复的 5 项复合条件**）<br>1. [`TenantConfigPackageExcelApplyService.java:1184-1190`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantConfigPackageExcelApplyService.java#L1184)<br>2. [`TenantWorkflowDefinitionApplySupport.java:165-171`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantWorkflowDefinitionApplySupport.java#L165) | 两处几乎逐字重复：<br>`if (workflowDefinitionId != null && (scheduleEnabled \|\| !"MANUAL".equalsIgnoreCase(scheduleType) \|\| !"MANUAL".equalsIgnoreCase(triggerMode) \|\| EmptyValues.hasText(scheduleExpr) \|\| EmptyValues.hasText(dependsOnJobCode)))` | 抽一个同域共享静态纯谓词（如 `SingleJobScheduleOwnershipPolicy.declaresJobLevelScheduleOrDependency(scheduleEnabled, scheduleType, triggerMode, scheduleExpr, dependsOnJobCode)`），调用现场变成：<br>`if (workflowDefinitionId != null && declaresJobLevelScheduleOrDependency(...))`——既消除双处规则漂移风险，又一眼读懂“已挂单作业壳的工作流禁止在作业侧重复声明调度或依赖”。 |
| `READ-IF-02` | 后端 `batch-console-api`<br>[`BatchDayCatchUpReconciliation.java:227-248`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/job/infrastructure/BatchDayCatchUpReconciliation.java#L227) | 前半段已很好提取了 `boolean approvalIdentityIsInvalid = ...`，但紧接着第 234–247 行把 `approvalIdentityIsInvalid` 与另外 6 项 `payload.path(...).asText().equals(...)` JSON 载荷字段核对又串成了一个 14 行的巨型 `if`！ | 保持前半段不变，先判 `if (approvalIdentityIsInvalid \|\| payload == null \|\| !payload.isObject()) throw conflict();`，再把后 4 项载荷比对命名为 `boolean payloadMatchesFrozenSnapshot = operation.tenantId().equals(...) && ...; if (!payloadMatchesFrozenSnapshot) throw conflict();`。短路安全性更高（确保 `payload` 为 Object 后再读 `.path()`），且“审批单头身份”与“冻结载荷内容”两层校验一目了然。 |
| `READ-IF-03` | 后端 `batch-trigger`<br>[`TriggerCatchUpIdentity.java:26-33`](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/service/TriggerCatchUpIdentity.java#L26) | `if (!(stored instanceof ObjectNode storedObject) \|\| !(candidate instanceof ObjectNode candidateObject) \|\| !Objects.equals(existing.getTenantId(), ...) \|\| ... 4 项数据库列核对)` 把 **JSON 节点类型模式匹配** 与 **业务主键四元组一致性** 混在一个 `if` 里。 | 拆为两步紧邻的卫语句：<br>1) 先校验核心四元组 `boolean sameCatchUpTarget = Objects.equals(...) && ...; if (!sameCatchUpTarget) throw conflict();`（甚至无需先做 JSON 反序列化即可快速失败，但为严格保持原异常转换语义，放在 `try` 内紧接反序列化后）；<br>2) `if (!(stored instanceof ObjectNode storedObject) \|\| !(candidate instanceof ObjectNode candidateObject)) throw conflict();`。 |
| `READ-IF-04` | 后端 `batch-worker/import`<br>[`ImportIngressScanner.java:803-809`](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/runtime/ImportIngressScanner.java#L803) | `if (!binding.enabled() \|\| !EmptyValues.hasText(tenant) \|\| !EmptyValues.hasText(directory) \|\| !directory.matches(".+/") \|\| !directory.startsWith(prefix) \|\| !seen.add(List.of(binding.type(), tenant, directory)))` —— **注意这里最后一个条件 `seen.add(...)` 带有修改 `Set` 的副作用！** | 先提取无副作用的纯校验布尔：`boolean invalidScopeDirectory = !binding.enabled() \|\| !EmptyValues.hasText(tenant) \|\| !EmptyValues.hasText(directory) \|\| !directory.matches(".+/") \|\| !directory.startsWith(prefix);`，然后 `if (invalidScopeDirectory \|\| !seen.add(List.of(binding.type(), tenant, directory)))`，既读清了“目录绑定格式合法”与“无重复声明”两件事，又**严格保持 `invalidScopeDirectory` 为 `true` 时不向 `seen` 写入脏键的原短路行为**。 |
| `READ-IF-05` | 前端 `batch-console`<br>`batch-console/src/views/job/useJobBundleRecovery.ts:185-196 & 206-215` | `stopTrackingRecovery` 与 `acknowledgeRecovery` 各自写了一个 **8～10 项 `\|\|` 的大 `if` 块**，其中 6 项（`canManageSystem`、`header !== null`、`header === tenant.tenantId`、`canReadConfigBatchRecovery`、`isSharedAuthRevisionCurrent`）在两个函数里完全重复。 | 提取局部具名辅助函数 `canMutateRecoveryInCurrentTenant(command, expectedHeader)` 封装这 6 项共性权限与租户会话校验；调用处仅保留各自特有的状态条件（`!recoveryScope.isCurrent(scope) \|\| !canStopRecovery(command)` vs `isCompletedCurrentRecovery`），阅读负担立减一半。 |
| `READ-IF-06` | 前端 `batch-console`<br>`batch-console/src/views/scheduler/BatchDayWindow.vue:818-828 & 864-875` | `continueCatchUp` 与 `abandonUnpreparedCatchUp` 各自在入口连写 8～10 个布尔拒绝条件（冻结态 + 4 个按钮并发 loading 互斥 + 上下文非空 + 恢复状态）。 | 提取 `const anyCatchUpActionBusy = computed(() => recoveryLoading.value \|\| reconcileLoading.value \|\| continueLoading.value \|\| abandonLoading.value)`，两处入口简化为 `if (writesFrozen.value \|\| anyCatchUpActionBusy.value \|\| ...)`，避免以后新增一种操作 loading 时漏改其中一处。 |

---

### 维度 C：方法套方法（嵌套调用）合理拍平，用上一步返回值传入下一步

**拍平准则（`coding-conventions.md` §1.4）**：当内层调用执行了**序列化/反序列化、状态查询、集合变换或可能抛异常的 I/O** 时，拍平为具名局部变量，把上一步的返回值显式传给下一步，便于断点调试与异常行号定位；像 `LogSanitizer.value(x)`、`List.of(a)`、`String.valueOf(id)` 这类零业务分支的单层轻量包装保持 inline，不拆出无意义的 `temp`。

| ID | 仓库 / 位置 | 现状“套娃式”写法 | 拍平后的线性写法（传入上一步返回） | 收益 |
|---|---|---|---|---|
| `READ-FLAT-01` | 后端 `batch-trigger`<br>[`TriggerCatchUpIdentity.java:24-25`](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/service/TriggerCatchUpIdentity.java#L24) | `JsonNode candidate = JsonUtils.fromJsonStrict(JsonUtils.toJson(incoming), JsonNode.class);`（先把对象序列化成 JSON 字符串又立刻严格解析回 `JsonNode`，两步叠在一行） | `String incomingJson = JsonUtils.toJson(incoming);`<br>`JsonNode candidate = JsonUtils.fromJsonStrict(incomingJson, JsonNode.class);` | 明确展示“按线上 JSON 序列化口径做规范化树比对”的两个步骤，异常堆栈行号不再混淆序列化失败与反序列化失败。 |
| `READ-FLAT-02` | 后端 `batch-console-api`<br>[`WorkflowExecutionGraphAssembler.java:116-120`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/workflow/application/WorkflowExecutionGraphAssembler.java#L116) | `nodes.add(node.nodeStatus(WorkflowRunStatus.terminalCodes().contains(run.getRunStatus()) ? "NOT_EXECUTED" : "PENDING").activeSteps(List.of()).build());`（在 `nodes.add(...)` 实参内部同时做终态集合查询、三元状态推导、builder 链与 `.build()`） | `boolean runReachedTerminal = WorkflowRunStatus.terminalCodes().contains(run.getRunStatus());`<br>`String unscheduledStatus = runReachedTerminal ? "NOT_EXECUTED" : "PENDING";`<br>`NodeProgress builtNode = node.nodeStatus(unscheduledStatus).activeSteps(List.of()).build();`<br>`nodes.add(builtNode);` | 完全对齐 §1.4，把“为什么未产生运行记录的节点有时标 `NOT_EXECUTED`、有时标 `PENDING`”直接写成了自解释代码。 |
| `READ-FLAT-03` | 后端 `batch-console-api`<br>[`ConsoleUserBatchWorkbookParser.java:65-67`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/service/ConsoleUserBatchWorkbookParser.java#L65) | `if (!HEADERS.get(i).equals(text(header.getCell(i), formatter))) throw invalid("Invalid header");`（4 层连续调用塞在 `if (!...)` 条件内） | `String expectedHeader = HEADERS.get(i);`<br>`String actualHeader = text(header.getCell(i), formatter);`<br>`if (!expectedHeader.equals(actualHeader)) { throw invalid("Invalid header"); }` | 调试表头不匹配时一眼能看到 `expectedHeader` 与 `actualHeader` 的值。 |
| `READ-FLAT-04` | 后端 `batch-orchestrator`<br>[`DefaultWorkflowRunLaunchService.java:649-655`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/DefaultWorkflowRunLaunchService.java#L649) | `created.setExecutionSnapshot(preferLaunchSnapshot(capacitySnapshot, replaySnapshot, ..., () -> buildExecutionSnapshot(request, definitionForSnapshot, nodesForSnapshot, admission.liveGraph())));`（3 处 `preferLaunchSnapshot` 全部直接塞在 `created.setXxx(...)` 实参里，单次调用跨 6～7 行） | 先分别求值具名局部变量 `Long singleJobDefId = preferLaunchSnapshot(...);`、`Integer workflowVersion = preferLaunchSnapshot(...);`、`String executionSnapshotJson = preferLaunchSnapshot(...);`，再集中赋值给 `created`。**注意：保留第 4 个参数的 `() -> buildExecutionSnapshot(...)` 惰性 `Supplier` 不提前求值**，避免命中 `capacitySnapshot` 时白跑一次大图序列化！ | 既拍平了嵌套 `setter(prefer(...))` 的阅读压迫感，又 100% 保留了 `Supplier` 短路惰性求值性能。 |
| `READ-FLAT-05` | 前端 `batch-console`（**4 处重复的 4 层集合嵌套转换**）<br>`LayoutSidebar.vue:343`、`MobileTabBar.vue:99`、`MOpsSummary.vue:234`、`CommandPalette.vue:155` | 4 个组件各自手写：`new Set(permission.visibleGroups.flatMap((group) => group.children.map((item) => item.path.split('?')[0])))`（且 `LayoutSidebar` 用 `/[?#]/` 切掉 hash，其余 3 处只用 `'?'` 切，存在细微不一致！） | 在 `useRouteAccess.ts`（或 `stores/permission.ts`）统一导出一个拍平辅助函数 `collectCanonicalMenuPaths(groups)`（先提取 `pathOnly(item.path)` 统一剥离 `?` 与 `#`，再入 `Set`），4 个组件直接调用该函数。 | 不仅拍平了 4 处 4 层嵌套，还顺手消除了移动端菜单路径带 `#hash` 时匹配不一致的潜在边角问题。 |

---

### 维度 D：重复属性 / Getter 获取收敛（以及必须保留重读的安全边界！）

这是本次审查中最需要**区分“纯数据载体重复拆包”与“有状态/跨边界保护性重读”**的部分。

#### D1. 适合改为“获取一次、局部复用”的高收益点（纯不可变 Record / 只读配置 / 同方法重复 Map 查找）

| ID | 仓库 / 位置 | 当前重复获取统计与现场证据 | 改为获取一次的具体做法与安全性证明 |
|---|---|---|---|
| `READ-PROP-01` | 后端 `batch-orchestrator`<br>[`DefaultCompensationService.java:960-1029`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultCompensationService.java#L960) `launchCompensation` | **单方法 70 行内连续调用 `request.target()` 达 15 次**（其中 `request.target().tenantId()` 7 次、`request.target().bizDate()` 3 次、`request.target().jobCode()` 2 次、`request.target().triggerType()` 2 次）。 | `CompensationLaunchRequest` 与 `CompensationTarget` 均为**不可变 Java `record`**。在方法开头提取：`CompensationTarget target = request.target(); String tenantId = target.tenantId();`——零副作用、零并发可见性变化，消除 15 处链式噪音。 |
| `READ-PROP-02` | 后端 `batch-trigger`<br>[`DefaultTriggerService.java:125-183`](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/service/DefaultTriggerService.java#L125) `validateRequest` | 在第 130 行已判空 `if (command.request() == null) throw ...` 之后，第 133–180 行仍**重复调用 `command.request()` 达 13 次**（含 `workflowDefinitionId()` 3 次、`triggerType()` 3 次）。 | `TriggerLaunchCommand` 与 `LaunchRequest` 均为**不可变 `record`**。在第 132 行判空通过后立即绑定 `LaunchRequest request = command.request();`（及 `Long workflowDefinitionId = request.workflowDefinitionId(); TriggerType triggerType = request.triggerType();`），后续校验清晰紧凑且天然享受非空静态分析。 |
| `READ-PROP-03` | 后端 `batch-console-api`<br>[`DefaultConsoleAiApplicationService.java:1011-1059`](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/audit/infrastructure/ai/DefaultConsoleAiApplicationService.java#L1011) `buildAuditCommand` | 48 行纯组装方法内调用 **`context.result()` 14 次**、**`context.request()` 5 次**；甚至第 1025 行已提取 `AiPromptCategory promptCategory = context.result().promptCategory();`，第 1028 行三元分支却又写回 `context.result().promptCategory().code()`！ | `AuditContext(AuditRequest request, AuditResult result)` 是文件内私有不可变 `record`。入口直接解构 `AuditRequest req = context.request(); AuditResult res = context.result();`，并将第 1028 行修正为直接复用已判非空的 `promptCategory.code()`。 |
| `READ-PROP-04` | 后端 `batch-worker/dispatch`<br>[`SftpDispatchChannelAdapter.java:340-395`](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/channel/SftpDispatchChannelAdapter.java#L340) `openSftpConnection` | 55 行内调用 **`ctx.connConfig()` 12 次**（其中 `ctx.connConfig().host()` 在日志、DNS 校验、hostKeyAlias、返回值和 `catch` 清理里重复调用了 **7 次**，`ctx.connConfig().port()` 3 次）。 | 在 `try` 之前绑定不可变配置：`SftpConnectionConfig connConfig = ctx.connConfig(); String originalHost = connConfig.host(); int port = connConfig.port();`，不仅 `try` 与 `catch` 共用 `originalHost`，还能让“原始主机名 `originalHost`（用于 `known_hosts` 别名校验） vs DNS 解析后直连 IP `connectHost`（防 DNS rebinding）”这一关键安全区分更加醒目！ |
| `READ-PROP-05` | 后端 `batch-worker/export`<br>[`RegisterStep.java:271-318`](../../batch-worker/export/src/main/java/io/github/pinpols/batch/worker/exports/stage/RegisterStep.java#L271) `reuseExistingFileRecord` | 单方法 47 行内调用 **`context.getAttributes()` 8 次**：第 291 行刚取过一次 `String traceId = String.valueOf(context.getAttributes().get(PipelineRuntimeKeys.TRACE_ID));`，第 302–303 行又重新从 `context.getAttributes().get(PipelineRuntimeKeys.TRACE_ID)` 取一遍赋给 `auditTraceIdText`；第 301 行与第 304 行也连续两次 `get(KEY_OBJECT_NAME)`。 | 入口提取 `Map<String, Object> attrs = context.getAttributes();`（注意：`invokeRegistrationCallback` 只读 `attrs` 不替换 `attributes` Map 引用），复用已取出的 `traceId` 和 `objectName`（确认插件回调 `onRegistered` 不篡改 `TRACE_ID` 与 `KEY_OBJECT_NAME`），并把临时名 `exportPayload2` 正名为 `exportPayload`。 |
| `READ-PROP-06` | 后端 `batch-orchestrator`<br>[`WorkflowRunReplaySnapshotResolver.java:273-316`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/replay/WorkflowRunReplaySnapshotResolver.java#L273) & [`DefaultLaunchService.java:574-644`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/service/DefaultLaunchService.java#L574) | 前者在 `for (Map.Entry<String, Object> entry : ...)` 循环体内连写 **9 次 `entry.getKey()`**（且对同一 Map 先 `containsKey(entry.getKey())` 再 `get(entry.getKey())` 双次哈希查找）；后者在纯实体组装方法内连写 **9 次 `loaded.jobDefinition()`**。 | 前者循环首行绑定 `String jobCode = entry.getKey();`（直接赋予业务含义“键就是 `jobCode`”）；后者入口绑定不可变视图 `JobDefinitionView jobDef = loaded.jobDefinition();`。 |
| `READ-PROP-07` | 前端 `batch-console`<br>`batch-console/src/views/monitor/composables/useWorkflowRunActions.ts:205-255` & `batch-console/src/views/monitor/composables/useJobInstanceActions.ts:91-155` | 模块级固定回调 `const { t, router } = opts` 未在 composable 顶部解构，导致文件内写满 **38 处 `opts.t(...)` / 33 处 `opts.t(...)`** 噪音。 | 在 composable 顶层**仅解构静态不变的函数引用** `const { t, router } = opts`（**严禁在顶层解构非 `Ref` 的普通值属性**；`opts.run`、`opts.row`、`opts.runId` 本身是 `Ref`，保留 `.value` 访问以维持响应式语义）。 |

---

#### D2. 【绝对禁止合并为获取一次】的合理重复获取（谨慎红线清单）

审查中专门核对了所有看似“同一个方法里读了两次同一属性/状态”，实则一旦合并为顶部单次变量就会**制造并发 Bug、跨租户串单或安全漏洞**的场景，必须在规范与 Code Review 中明令保护：

1. **`READ-KEEP-PROP-01`（前端跨 `await` / 弹窗确认前后的租户、会话与对象状态重读）**：
   - **典型现场**：`batch-console/src/views/monitor/composables/useWorkflowRunActions.ts:187-196` 在 `confirmDanger` 前读取 `const requestedTenantId = opts.tenantId(); const requestedRunId = opts.runId.value;`，在 `await confirmDanger(...)` 返回后**再次调用 `opts.tenantId()`、`opts.runId.value`、`opts.run.value?.runStatus`** 与 `requested*` 比对；`await terminateWorkflowRun(...)` 返回后**第三次调用 `opts.tenantId()`**；同理 `batch-console/src/views/job/useJobBundleRecovery.ts:184` 的 `readActiveTenantIdOrNull()` 与 `currentAuthSession()`。
   - **为什么绝不能合并**：用户在确认弹窗停留的几秒内，可能通过顶栏切换了租户、多标签页切换了登录账号，或后台 SSE 已把运行状态刷新为终态。**这里的“前取快照、后重读当前值做相等断言”正是防跨租户误杀与迟到响应污染的核心护栏**，改成顶部获取一次会让防护瞬间归零！
2. **`READ-KEEP-PROP-02`（后端事务内加锁/CAS/写入后的数据库与实体重读）**：
   - **典型现场**：[`TriggerExternalEventService.java:84,91,127`](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/service/TriggerExternalEventService.java#L84) 先查 `selectByIdentityForUpdate`，在并发 `insert == 0` 后**再次调用相同的 `selectByIdentityForUpdate`**；[`DefaultCompensationService.java:1003`](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultCompensationService.java#L1003) 刚 `insertIfAbsent(triggerRequest)` 后立刻用 `selectByTenantAndRequestId` 重读 `accepted` 并反序列化核对 `frozen` 载荷。
   - **为什么绝不能合并**：在 `ON CONFLICT DO NOTHING` / 并发幂等抢占下，内存里刚 `new` 出来的 `triggerRequest` / `delivery` **未必是数据库里真正胜出的那一行**！必须重读数据库胜出行才能校验幂等载荷冲突并拿到真实主键 `accepted.getId()`。
3. **`READ-KEEP-PROP-03`（时间推进、随机数/ID 生成与可变状态轮询）**：
   - **典型现场**：`BatchDateTimeSupport.utcNow()` / `clock.millis()` 在耗时 I/O 前后分别采样、`IdGenerator.newBusinessNo("req")` 在循环内每次生成新单号（如 `TriggerExternalEventService.java:137`）、`ImportIngressScanner` 在重扫验证阶段重读对象存储 `findExactObject(key)`。
   - **为什么绝不能合并**：每次调用代表不同时刻或不同实体的独立采样，合并会导致耗时计算恒为 0 或多目标共用同一单号触发唯一键冲突。
4. **`READ-KEEP-PROP-04`（保留短路求值下的受保护属性读取）**：
   - **典型现场**：`if (existing != null && existing.getId() != null)` 或可能抛异常/触发懒加载的供应器 `() -> capacitySnapshot.executionSnapshotJson()`。
   - **为什么绝不能提前到守卫前获取一次**：在判空或前置条件成立前提前调用 `existing.getId()` 会直接触发 `NullPointerException` 或无谓执行昂贵计算。**黄金法则：只能在“非空守卫已通过”且“接收者为无副作用的不可变数据载体（`record` / DTO / 只读配置）”时，才在守卫下方提取一次局部变量。**

---

## 三、落地文档与分批整改方案（并入 1.x 收敛路线，不改代码）

为避免另起炉灶产生多份碎片计划，建议将本轮可读性与控制流审查结果直接作为 **`SIMP-1X-0102` 的专项子阶段（Phase G：控制流与局部可读性精修）** 落入权威文档：

1. **文档归档位置**：
   - 独立日期化审查报告：`docs/review/code-readability-control-flow-review-2027-01-02.md`（即本文，记录全量扫描分母、四类具体位置、改前/改后范式与 4 条禁止误改红线）；
   - 同步增补 `docs/plans/system-simplification-1x-plan-2027-01-02.md`（新增 **Phase G** 实施批次与验收命令）、`docs/review/README.md` 与 `docs/plans/todo-master.md`。
2. **实施批次与顺序建议（待授权后实施）**：
   - **先做完 Phase A / Phase B（删死代码与孤儿组件）**，再做 **Phase G（控制流与可读性精修）**——避免在即将删除的文件或周边旧调用上浪费重构精力；
   - **PR-G1（后端控制流与重复 getter 收敛，涉及 19 个生产文件，对应 `#1779`）**：覆盖 `READ-BR-01..05`、`READ-IF-01..04`、`READ-FLAT-01..04`、`READ-PROP-01..06`；每个改动仅限方法内局部等价重构，不改任何 public 签名、SQL、JSON 字段、事务注解或锁顺序；跑通 Spotless、PMD、`check-java-control-flow.py`、`check-java-readability.py`、`PositionalArgsConventionTest` 及对应模块单测；
   - **PR-G2（前端分支、复合守卫与导航路径提取，涉及 8 个文件，对应 `#632`）**：覆盖 `READ-BR-06..07`、`READ-IF-05..06`、`READ-FLAT-05`、`READ-PROP-07`；严格保留所有跨 `await` 的租户/会话重读断言；跑通 `npm run lint`、`npm run type-check`、`npm run test:unit` 与 `npm run preflight:changed:all`。
3. **是否需要新增 CI 硬门禁？**
   - **结论：不需要新增新的静态阻断脚本**。后端已有 `check-java-control-flow.py`（拦冗余 `else` 与通用 `catch`）、`PositionalArgsConventionTest`（AST 拦 ≥3 层嵌套调用）与 `check-java-readability.py`；“重复 getter 是否属于可合并的不可变读取还是跨并发边界重读”属于典型的**强语义上下文判断**，若写成机械次数门禁会迫使开发者错误合并跨锁/跨 `await` 重读而制造真 Bug，应保持由代码审查与编码规约把关。
