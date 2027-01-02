# 后端过度抽取与手写数据结构/造轮子专项审查（2027-01-02）

> 后续决策已调整 DS-WHEEL-05。以下双 END 放行结果仅记录当时的行为。所有图统一强制单 END，存量无豁免，实施与验收以[WF-END-0102](../plans/workflow-single-end-plan-2027-01-02.md)为准。

- **审查日期**：2027-01-02
- **复核基线**：已拉取远端 `origin/main@5672668cb`（#1783）。本地 `189776c3e` 落后两次合入，#1782 改模拟脚本，#1783 改上一轮 SSE、进度和 Quartz 问题，本报告下列目标源码无差异。
- **范围**：以 `git ls-tree -r --name-only 5672668cb` 统计，`src/main/java` 下 3,374 个 Java 文件，排除 batch-test-support 与 testkit 后为 3,344 个。其中 11 个示例、9 个安全扫描工具，后端业务模块及 Java SDK 合计 3,324 个。文件计数仅说明扫描范围，本轮按报告列出的调用链复核。
- **关联规范与资产**：[`AGENTS.md`](../../AGENTS.md)、[`docs/coding-conventions.md`](../coding-conventions.md)、[`docs/agent-baseline.md`](../agent-baseline.md)、[集合与并发专项审查](patterns-collections-2027-01-02.md)、[全栈简化深度审查](full-stack-simplification-deep-review-2027-01-02.md)
- **当前阶段声明**：本报告为**只读评估与代码审查结论**，未改动任何生产 Java、SQL 或测试代码；后续按授权分批实施。

---

## 一、总体结论与分级汇总

今日 `#1771`～`#1782` 收口后，后端主干的零引用死抽象已大幅减少，但全量静态结构扫描结合源码调用链核查仍识别出 **两类高价值收敛点**：

1. 优先处理高基数日志状态常驻、工作流诊断与写入不一致、审批去重顺序和诊断反馈事实缺失。JSON 解析次数可从源码推导，吞吐和内存占用仍需实测。
2. 接口数量和调用方数量只用于筛选。保留事务、租户、异常翻译和协议边界，不依据文件长度推断原作者动机。

| 编号 | 级别 | 类别 | 核心问题摘要 | 建议动作 |
|---|---|---|---|---|
| `DS-WHEEL-01` | P1 | 长期运行风险 | Worker 异常或残留清理路径按实例、批次积累键 | 先限制公共节流器状态，S3 和 SDK 分开评估 |
| `DS-WHEEL-02` | P2 | 重复解析 | 非空快照一次构造请求解析 4～7 次 | 只在单次构造内复用解析结果 |
| `DS-WHEEL-03` | P2 / P3 | 诊断事实与内存限流 | 本地满容可能导致反馈被拒，内存限流高基数时频繁扫桶 | 分开验收共享存储降级和限流等价性 |
| `DS-WHEEL-04` | P3 | 文件尾行 | 仅启用尾行过滤时产生头部搬移 | 大窗口时优先使用队列 |
| `DS-WHEEL-05` | P2 | 工作流语义冲突 | 写入接受多 END，诊断返回错误且不检查死路 | 先统一规则，再建索引 |
| `EXTR-CLS-01` | P3 | Trigger 排水 | 三份状态类型同构，适配器还承担异常翻译 | 只评估状态映射去重 |
| `EXTR-CLS-02` | P3 | 审批对象和接口 | 确认五对单实现，但收益未证明 | 保留契约，按调用变化逐对评估 |
| `EXTR-CLS-03` | P3 | 结构候选 | `batch-console-api` 与 `batch-orchestrator` 中 6 个仅单调用方的 `*Mappers` `@Component` 暴露 `public final` 字段（其中 `ConsoleOpsQueryMappers` 跨 6 个上下文打包 13 个 Mapper 掩盖巨型查询类） | 触及相关业务时复核职责 |
| `EXTR-CLS-04` | P3 | 结构候选 | `ScheduledOccurrenceCatchUpDelegator`（19 行）与 `ConsoleSqlDateSupport`（17 行）仅为规避同名类 import 冲突而单独立类；`TriggerDefinitionLoader`（5/6 方法纯直透 Mapper）与 `ManualReplayApplicationService`（2 个 3 行方法）过薄 | 触及相关业务时复核职责 |
| `EXTR-MTH-01` | P3 | 结构候选 | `ConsoleQuerySupport#resolveTenant`、`WorkflowDagValidator#isBlank`、`DefaultWorkflowDagService#isJoinSatisfied` 等 1 行单次转发壳，以及为拆括号将入参原样重赋值的冗余局部变量 | 触及相关业务时复核职责 |
| `DS-WHEEL-06..08` | P2 / P3 | 集合与标准库 | 审批过滤存在顺序依赖，其他为局部可读性候选 | 单独修复审批边界，不批量替换 |

---

## 二、可用数据结构 / 成熟组件 / JDK 原语替代的“手写造轮子”详情

### 1. 系统风险项（P1）

#### `DS-WHEEL-01`（P1）高基数日志状态无界保留

- **代码位置**：
  - `batch-common` 手写节流器：`batch-common/src/main/java/io/github/pinpols/batch/common/logging/ThrottledLogger.java:19-51`
  - `batch-common` 第二套手写节流 Map：`batch-common/src/main/java/io/github/pinpols/batch/common/utils/S3BucketSupport.java:29,65-79`（`ConcurrentHashMap<String, AtomicLong> LAST_FAILURE_LOG_AT`）
  - Java SDK 第三套手写节流器：`sdk/java/core/src/main/java/io/github/pinpols/batch/sdk/internal/ThrottledLogger.java:26-85`
  - **异常或清理路径上的动态键**（正常成功任务不必然触发）：
    1. `batch-worker/export/src/main/java/io/github/pinpols/batch/worker/exports/stage/GenerateStep.java:365-366`：`fingerprintLogThrottle.evaluate(context.getTenantId() + ':' + checkpointInstanceId)`（`checkpointInstanceId` 随实例变化，指纹不匹配才调用）；
    2. `batch-worker/export/src/main/java/io/github/pinpols/batch/worker/exports/stage/GenerateStep.java:664-665`：`failureLogThrottle.evaluate(tenantId + '|' + jobCode + '|' + batchNo + '|' + errorClass)`（`batchNo` 为单次运行批次号）；
    3. `batch-worker/process/src/main/java/io/github/pinpols/batch/worker/processes/sql/SqlTransformComputePlugin.java:211-213`：`leftoverLogThrottle.evaluate(context.getTenantId() + ':' + batchKey + ':' + spec.targetSchema() + '.' + spec.targetTable())`（`batchKey` 默认按任务执行生成）。
- **根因与影响**：`ThrottledLogger` 直接使用裸 `ConcurrentHashMap<String, State>` 存储每个 key 的窗口状态，既无 `maximumSize` 淘汰，也无 `expireAfterAccess` 清理。一旦调用方把实例 ID 或批次号拼入节流键，常驻 Worker 进程的 `states` Map 条目只增不减。
- **建议数据结构与收敛方案**：
  1. `batch-common` 当前未直接声明 Caffeine。先确定容量预算、冷却期和驱逐后抑制计数可接受的损失；若引入缓存，显式声明依赖并用可控时间测试同键并发、跨窗放行和高基数后回收。4,096 仅为候选值。不要将不同批次的首个错误合并吞掉。
  2. `S3BucketSupport.java:62–69` 按组件与桶计数，确保桶成功路径会删除失败键。直接复用前保留成功后重置、再次失败立即记录的语义。
  3. SDK 目标为 Java 21，现有键主要是常量、状态码与 Kafka 分区。未证实与 Worker 等量增长，不强制新增依赖或 1,024 上限。

---

### 2. 热路径数据结构与算法替换项（P2）

#### `DS-WHEEL-02`（P2）：手写 `extractInputField` / `firstInputField` 替代单次 `Map` 反序列化，单分片最多重复解析 7 次 JSON

- **代码位置**：`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/scheduler/WaitingPartitionDispatchScheduler.java:386-451`
- **证据与复杂度**：`buildRequest(...)` 依次读取 `queueCode`（第 399 行）、`resourceProfile`（第 405 行）、`firstInputField(..., "downstreamChannelCode", "channelCode", "dispatchChannelCode", "targetChannelCode")`（第 406–407 行）和 `windowCode`（第 415 行）。快照为 null 时解析 0 次，非 null 时按通道首个非空字段位置解析 4～7 次。四个候选均缺失时为 7 次。默认固定延迟 10 秒（第 74 行与 application.yml 第 277 行），仅进入 buildRequest 的分片承担此成本。
- **建议方案**：将 `parseInputSnapshot(partition)` 改为单次解析返回 `Map<String, ?>`（空串或异常返回 `Map.of()`），后续全部通过 `O(1)` `Map.get` 与 `firstNonBlank(map, keys...)` 读取。 保留非对象 JSON 降级、非字符串值的 `String.valueOf`、四个通道别名的优先级、队列和窗口回退。

#### `DS-WHEEL-03`（P2 / P3）诊断事实的容量策略与可选内存限流

- **代码位置**：
  1. `batch-console-api/src/main/java/io/github/pinpols/batch/console/application/audit/diagnosis/ConsoleAiDiagnosisSnapshotRegistry.java:27-130`
  2. `batch-console-api/src/main/java/io/github/pinpols/batch/console/support/ratelimit/InMemoryRateLimitStore.java:25-126`
- **根因与影响**：
  - `ConsoleAiDiagnosisSnapshotRegistry.java:62–115` 先写共享存储，再尝试本地登记。满容清理后仍满才拒绝新键，容量检查与写入也非原子。共享命中时仍可读。无共享存储或 Redis 写入失败时，新事实可能无法找回，`ConsoleAiDiagnosisGovernanceService.java:102–109` 会拒绝反馈。应保留服务端校验，明确满容处理及可观测性，不能信任客户端回填。缓存逐出不保证最旧项先走，也不保证最新项常驻。远端回填须沿用原 expiresAt，禁止重置有效期。
  - `InMemoryRateLimitStore.java:32–126` 仅显式 memory 模式生效。桶数达到 1,024 后每次请求都会遍历全表，优先测量此开销。桶内可评估 TreeMap 加增量计数，保留乱序时间、同毫秒同 member 去重、窗口左边界含等号移除和并发摘桶身份检查。未证明时间有序前不直接换 FIFO。

#### `DS-WHEEL-04`（P3）：文件流式解析逐行循环用 `ArrayList.remove(0)` 手写滑动窗口

- **代码位置**：
  - `batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/stage/format/DelimitedFormatParser.java:83,102-108`
  - `batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/stage/format/FixedWidthFormatParser.java:58,71-77`
- **根因与建议方案**：两处解析器为了跳过文件末尾 `footerRows` 行，维护了固定长度的 FIFO 滑动窗口，但使用了 `List<...> footerBuffer = new ArrayList<>()` 并在每读入一行数据后执行 `footerBuffer.remove(0)`，每次都触发底层数组左移拷贝。直接改为 `Deque<...> footerBuffer = new ArrayDeque<>(footerRows + 1)`（`addLast` + `removeFirst`），可避免每次移除时搬移其余元素，入队均摊 O(1)。覆盖尾行数 0、1、大于数据行数、空行、表头与原始行号。

#### `DS-WHEEL-05`（P2）：工作流 DAG 检查器手写 `O(V²)` 顶点查表并重复造单源 BFS 轮子

- **代码位置**：
  - `batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/workflow/WorkflowDefinitionDagInspector.java:226-277`
  - `batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/workflow/validation/WorkflowDagValidator.java:295-313`
  - 既有共享原语：`batch-common/src/main/java/io/github/pinpols/batch/common/validation/WorkflowGraphs.java:28-44`
- **根因与建议方案**：
  1. `WorkflowDefinitionDagInspector#validateReachability` 在遍历 `nodeCodes` 时反复调用 `nodeTypeByCode(nodes, code)` 线性扫描 `List<WorkflowNodeEntity>`（`O(V²)`），应预先用 `Map<String, String> typeByCode` 一次建索引；
  2. `WorkflowDefinitionDagInspector.java:145–148,244–252` 先把多个 END 判成错误，再跳过反向检查。仅更换 BFS 仍会误报。按[工作流依赖指南](../architecture/workflow-dependency-guide.md)的唯一 START、至少一个 END 统一规则。用 `WorkflowGraphs.reachableFrom` 从所有 END 反向求并集，调用前处理缺失或非法编码，保留环、断边及节点定位。写入上限 200 节点，正确性优先于索引优化。

---

### 3. 集合选型与 JDK 21/25 标准原语收敛项（P3）

- **`DS-WHEEL-06`（用 `LinkedHashSet` / `Set` 替代手写 `!list.contains` 去重与循环内 `List.contains`）**：
  1. **审批项单列 P2**。`ApprovalTypeExclusions.java:23-37`（`batch-console-api`）：用 `ArrayList` 手写 `!types.contains(code)` 去重，且第 29 行 `types.size() == MAX_TYPES` 放在去重检查**之前**，导致输入含 8 个唯一值后若再跟一个合法重复值（如第 9 项重复第 1 项）会被误判抛 `INVALID_ARGUMENT`；改为 `Set<String> types = new LinkedHashSet<>()` 并在 `types.add(code) && types.size() > MAX_TYPES` 时报错，代码更短且边界正确。
  2. `BatchDayReplayService.java:871-892`（`batch-orchestrator`）：`normalizeRequestedJobCodes` 返回 `List<String>` 后在全量作业定义循环中做 `requestedCodes.contains(definition.jobCode())`，改为 `Set<String>` 避免 `O(D × R)` 线性查找。
  3. `GenericJdbcMappedImportLoadPlugin.java:254-268,451-464`（`batch-worker/import`）：`orderedInsertColumns` 用 `LinkedHashSet` 替代两段 `if (!cols.contains(...)) cols.add(...)`；`conflicts` 转 `Set<String>` 后再过滤 `insertCols`。
  4. `SelectSqlAstValidator.java:145-158`（`batch-common`）：无需把 `Set<String> discoveredTableNames` 拷贝为 `List.copyOf(...)`，`allowedSchemas` 亦宜转为大小写归一 `Set<String>` 查找。
  5. `ConsoleUserAccountService.java:309-315`（`batch-console-api`）：将 stream 谓词内每次构造的 `Set.of(ConsoleRoles.ADMIN, ConsoleRoles.AUDITOR)` 与 `Set.of(ConsoleRoles.TENANT_ADMIN, ConsoleRoles.TENANT_USER)` 提为静态常量 `Set`。
- **`DS-WHEEL-07`（用 `switch` 表达式替代按次分配的 3 分支 Lambda 路由表）**：
  - `DefaultCompensationService.java:450-475`（`batch-orchestrator`）：`jobInstanceIdResolvers()` 在每次 `resolveTraceIdFromTarget` 调用时都重新执行 `Map.of("JOB", cmd -> ..., "STEP", cmd -> ..., "PARTITION", cmd -> ...)` 分配 Map 和 3 个捕获型闭包。直接改为 8 行 `switch (normalizedType)` 表达式即可零分配表达。
- **`DS-WHEEL-08`（用 JDK 21/25 标准 API 替换手写工具实现）**：
  1. **十六进制编码统一换用 `HexFormat.of().formatHex(bytes)`**：清理 `RequestSignatures.java:28,78-86`、`CaptchaCrypto.java:20,26-46`（其 `sha256Hex` 亦可直接复用 `Hashes.sha256Hex`）与 `RequestSigner.java:23,58-66`（Java SDK 基线为 JDK 21，原生支持 `HexFormat`）中的 3 份手写 `char[] HEX` 位运算方法。
  2. **上下界有序时可考虑 `Math.clamp(value, min, max)`**：核查 `ConsoleClusterDiagnosticService.java:260`、`ConsoleTrustedDeviceService.java:260,272`、`ConsoleAiConversationService.java:553`、`MaintenanceAlertWindow.java:36`、`PersistentWaitReadService.java:31`、`WaitRelationshipReadService.java:26`、`CalendarDependencyWaitGovernanceService.java:52`、`JobDependencyWaitingLaunchService.java:86`、`TaskReportBatcher.java:39`、`FileDispatchRepository.java:288`、`DispatchChannelHealthService.java:315`、`HeartbeatScheduler.java:154` 共 13 处嵌套 `Math.max(..., Math.min(...))`。 若下界超过上界，原表达式与 clamp 的异常行为不同。
  3. **高频枚举反查改用静态不可变集合/映射**：`DefaultWorkerRegistryService.java:442-449`（每次 Worker 心跳克隆并遍历 `WorkerRegistryStatus.values()`）改为枚举内置静态 `Set<String>` / `Map<String, WorkerRegistryStatus>` `O(1)` 校验；`ApprovalType.java:25-35`、`ImportLoadStrategy.java:11-28` 同步收敛。

---

## 三、过度抽取的类、接口与方法壳详情

### 1. `EXTR-CLS-01`（P3）：`batch-trigger` 进程内 Drain 拆出 4 层转发与 3 份同构 `Status` Record

- **代码位置**：
  - `batch-trigger/src/main/java/io/github/pinpols/batch/trigger/domain/TriggerDrainService.java:15-46`
  - `batch-trigger/src/main/java/io/github/pinpols/batch/trigger/domain/TriggerDrainPort.java:6-16`
  - `batch-trigger/src/main/java/io/github/pinpols/batch/trigger/infrastructure/TriggerDrainAdapter.java:14-49`
  - 对照实现：`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/OrchestratorDrainService.java:16-70`
- **证据**：已核查 `TriggerCodingConventionsArchTest.java`，`batch-trigger` 并无要求 `domain` 通过额外 `Port` 隔离 `TriggerGracefulShutdown` 的 ArchUnit 规则；且 `batch-orchestrator` 中同职责的 `OrchestratorDrainService` 即直接注入 `OrchestratorGracefulShutdown`。当前 `batch-trigger` 为 4 个简单方法拆出 `Service -> Port -> Adapter -> GracefulShutdown` 四层，并把完全相同的 `(boolean draining, Instant drainingSince, String reason, String schedulerStatus)` 复制了 **3 遍**（`TriggerGracefulShutdown.TriggerDrainStatus`、`TriggerDrainPort.Status`、`TriggerDrainService.TriggerDrainStatus`）。
- **建议动作**：优先评估三处状态映射是否需要独立演进。`TriggerDrainAdapter.java:22–48` 封装人工启停原因并将 SchedulerException 转为 SystemException，保留该职责与异常回归。

### 2. `EXTR-CLS-02`（P3）审批值对象与单实现接口

- **代码位置**：
  - 套娃值对象：`batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/ApprovalWorkflowService.java:28-208`
  - 同包单外部调用方 1:1 接口候选（均满足 `same_pkg=True`、外部生产调用方仅 1 个 Controller/Service、无多实现且非外部 I/O 端口）：
    1. `ApprovalWorkflowService` → `DefaultApprovalWorkflowService`（唯一调用方 `ApprovalController`）
    2. `DryRunPlanService` → `DefaultDryRunPlanService`（唯一调用方 `DryRunController`）
    3. `WorkerRegistryServerService` → `DefaultWorkerRegistryService`（唯一调用方 `WorkerController`）
    4. `ConsoleReportExcelExportApplicationService` → `DefaultConsoleReportExcelExportApplicationService`（同处 `application.reporting` 包，唯一调用方 `ConsoleReportExcelController`）
    5. `ConsoleOpsQueryPort` → `ConsoleOpsQueryService`（同处 `application.ops` 包，唯一调用方 `DefaultConsoleQueryApplicationService`）
- **证据**：`ApprovalWorkflowService.java:28–207` 包含多个并列对象。最长示例为 ApprovalRecord → ApprovalIdentity → ApprovalContext → tenantId。命令和响应均有字段转发，不能由类型个数推断嵌套深度。
- **建议动作**：暂缓批量合并。若改动审批表示，应对比 JSON 字段、空值、租户与来源幂等键。保留 `DefaultApprovalWorkflowService` 的事务与 `ConsoleOpsQueryService.java:105` 的只读路由，实际验证注入和代理边界。

### 3. `EXTR-CLS-03`（P3）：仅服务于单一类的 `*Mappers` 注入袋子 `@Component`

- **代码位置**：
  - `batch-console-api/src/main/java/io/github/pinpols/batch/console/application/ops/ConsoleOpsQueryMappers.java:21-95`（13 个 `public final` Mapper，横跨 `audit`/`governance`/`job`/`notification`/`ops` 等多个领域，仅 `ConsoleOpsQueryService` 1 个调用方）
  - `batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/file/support/ConsoleFileQueryMappers.java:15-28`（8 个 Mapper，仅 `ConsoleFileQueryService` 1 个调用方）
  - `batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/job/support/ConsoleJobQueryMappers.java:15-22`（5 个 Mapper，仅 `ConsoleJobQueryService` 1 个调用方）
  - `batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/workflow/support/ConsoleWorkflowQueryMappers.java:15-22`（5 个 Mapper，仅 `ConsoleWorkflowQueryService` 1 个调用方）
  - `batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantDefinitionConfigMappers.java:15-21`（仅 **4 个** Mapper，仅 `TenantWorkflowDefinitionApplySupport` 1 个调用方）
  - `batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/redis/OrchestratorConfigMappers.java:17-22`（仅 **5 个** Mapper，仅 `OrchestratorConfigCacheService` 1 个调用方）
- **区分判定**：聚合器若隐藏跨域依赖，先按查询职责拆解调用方。单调用方本身不足以证明应内联，也不能推断规避门禁的动机。

### 4. `EXTR-CLS-04` & `EXTR-MTH-01`（P3）：同名类型相关的微型包装类与 1 行无语义方法壳

- **微型单用途包装类**：
  1. `ScheduledOccurrenceCatchUpDelegator.java:8-19`（`batch-console-api`，仅 `DefaultConsoleWorkflowTriggerService:109` 调用 1 次）：如其注释所述，建类唯一原因是 `common.dto` 与 `console` 存在两个同名 `ScheduledOccurrenceCatchUpResponse` 且门禁禁止内联 FQN。将 Console 侧响应或内部 DTO 具名区分（如 `ConsoleScheduledOccurrenceCatchUpResponse`）即可直接删除该类与中转 `DelegatedCatchUp` record。
  2. `ConsoleSqlDateSupport.java:6-17`（`batch-console-api`，仅 `ConsoleQuerySupport` 调用）：仅为避开与 `java.util.Date` 同名 import 而把 `value instanceof java.sql.Date` 和 `((java.sql.Date) value).toLocalDate()` 拆成一个独立类。
  3. `ManualReplayApplicationService.java:13-28`（`batch-orchestrator`）：仅两个 3 行方法拼装 `OutboxEventKeyGenerator.forManualReplay` 后转调 `RetryGovernanceService`，无独立事务或权限边界，可直接收口进 `RetryGovernanceService`。
  4. `TriggerDefinitionLoader.java:23–53` 包含按 tenantId 是否为空切换全局与租户查询的逻辑，保留集中入口。
- **1 行无增值方法壳与机械变量重赋值**：
  - `ConsoleQuerySupport.java:90-92`：`public static String resolveTenant(TenantIdResolver r, String id) { return r.resolveTenant(id); }`（比调用方直接写 `tenantResolver.resolveTenant(id)` 更啰嗦）；
  - `WorkflowDagValidator.java:315-317`：`private static boolean isBlank(String s) { return EmptyValues.isBlank(s); }`；
  - `DefaultWorkflowDagService.java:534-537`：`#1764` 抽离 `WorkflowNodeJoinAndDispatchDecisionPolicy` 后残留的 1 行单次调用转发壳 `isJoinSatisfied(...)`；
  - 把入参或单次 getter 原样赋给同义局部变量的机械膨胀（如 `S3BucketSupport.java:70-71` `String loggedComponentName = componentName; String loggedBucket = bucket;`、`GenerateStep.java:352-353` 连续两次 `ex.getMessage()` 赋不同局部变量、`DefaultConsoleWorkflowTriggerService.java:145-149` 4 行拆解单次 `UUID.nameUUIDFromBytes`）。

---

## 四、防误拆红线：看似“薄类/单实现接口”但严禁盲目合并的有效边界

后续实施上述减法时，**以下 4 类结构经过 ArchUnit 与运行时事务/代理源码核实，严禁当作“过度抽取”误删或强行拍平**：

1. **`batch-console-api` 跨层（`web -> application -> infrastructure`）与跨有界上下文接口**：
   - `LayerBoundaryArchTest`（第 44–53 行）强制禁止 `..web..` 直接依赖 `..infrastructure..`；`BoundedContextDependencyArchTest`（第 25–35 行）强制禁止 10 个 `domain.<ctx>` 互相直接 import。因此位于 `application`/`shared` 的接口配 `infrastructure` 下的 `Default*` 单实现（如 `ConsoleFilesystemPresignDownloadService`、`ConsoleCapabilityProvider`、`ConsoleLiveAuthorityResolver`、`ConsoleUsageRecorder`、`TenantScopeResolver`）是真实架构隔离边界，拍平会直接击穿 ArchUnit 门禁。
2. **Controller 与 Mapper 之间的查询/应用门面（如 `ResultVersionQueryService`、`OrchestratorDrainService`）**：
   - `ControllerPersistenceBoundaryArchTest` 与 `LayerBoundaryArchTest` 禁止 Controller 直连 Mapper；且 `ResultVersionQueryService` 封装了 `job:<jobCode>:<bizDate>` 业务键拼装与 ADR-017“最新 attempt 非 EFFECTIVE 时阻断旧 EFFECTIVE 被误消费”的核心领域不变量。
3. **RLS 会话上下文绑定 + Spring `@Transactional` / `@Scheduled` AOP 代理分离组件**：
   - 典型如 `ProcessStagingBusinessCleanupService` → `ProcessStagingBusinessCleanupTransaction`（外层先在无事务态绑定 `RlsTenantContextHolder.runWithTenant(...)`，再跨 Bean 调用触发 `processBusinessTransactionManager` 事务代理执行 `SET LOCAL`），以及 `WorkflowMonitoringCandidateService`、`TriggerCodingConventionsArchTest` 守护的 `@Scheduled`/`@EventListener` 独立事务协作者。合并到同一类自调用会导致 Spring AOP 事务代理失效与连接池租户上下文串租风险。
4. **外部存储/中间件六边形端口适配器与 Record 比较器投影方法**：
   - `Redis*Store`、`Kafka*Publisher`、`S3DryRunObjectStorageProbe`、`Jdbc*Probe`、`NamespacedObjectStore`、`BatchRedisNamespaceSerializer` 隔离了真实外部 I/O 与键命名空间；`WaitingPartitionDispatchScheduler.WaitingDispatchCandidate`（第 453–474 行）上的 4 个单行方法服务于 `Comparator.comparingLong(WaitingDispatchCandidate::fairnessScore)` 排序链并统一空值默认优先级，均属于健康封装。

---

## 五、远端复核、派工与验收

### 第一批 · 按行为独立交付

| 负责人及编号 | 在 5672668cb 上的复现 | 交付与验收 |
|---|---|---|
| Worker / Common · DS-WHEEL-01 | 固定时钟向同一节流器输入 50,000 个不同租户内实例键，状态表保留 50,000 项。未测线上增长速率。 | 限制公共节流器状态，验证冷却内同键并发只放行一次、跨窗计数与高基数后的回收，保留异常定位字段。 |
| Console 工作流 · DS-WHEEL-05 | START → WAIT，WAIT 分别指向两个 END。写入校验通过，诊断报 MULTIPLE_END。增添从 WAIT 指向无出边 WAIT 的分支，两侧结果不变，未定位死路。 | 合法双终点不报错，死路分支必须被识别，回归单终点、缺终点、断边与环。对存量图先核对兼容性再收紧写入。 |
| Console 审批 · DS-WHEEL-06 | A,A,B,C,D,E,F,G,H 返回八项；A,B,C,D,E,F,G,H,A 报错。同一集合因顺序不同产生不同结果。 | 保序去重后最多八项，重复放在首、中、尾一致，非法代码或第九个不同值仍拒绝。保留输入长度限制。 |
| Console 诊断 · DS-WHEEL-03 | 容量设为 1，同租户依次记录 a、b。仅本地时只能读 a；使用内存实现的共享端口时两项均可读。 | 明确无共享存储时的保留策略和满容告警，验证并发、共享写失败、到期、跨租户与伪造引用。不得信任客户端反馈中的模型调用标志。 |

工作流调用范围见 `DefaultWorkflowDefinitionService.java:128,308,460,481,516–521`。创建和全量修改用写入校验器，已保存图诊断把 ERROR 映射为 valid=false。发布相关路径及 `TenantWorkflowDefinitionApplySupport.java:121` 调用的 requireExecutableJobReferences 只检查作业引用。此次直接验证了两个校验器，未证明所有发布、导入入口都会失败。

### 第二批 · 独立优化

Orchestrator 优先做 DS-WHEEL-02，以空快照 0 次、非空至多 1 次解析及调度请求等价为验收。Import 的尾行队列与 Console 的内存限流独立评估，用实际窗口和桶数比较耗时、分配及输出。单项有回归即撤回该项，保留原业务规则和失败用例。

### 暂缓项

EXTR 系列、S3 / SDK 节流统一、JDK 原语批量替换暂缓。待明确重复维护成本、热点或契约变化再单项评估。保留第四节分层边界。

### 验证记录

使用 JDK 25，在 `git archive 5672668cb` 独立快照运行下列命令。16 个测试类共 111 项通过，失败、错误和跳过均为 0。表中额外反例由仓外临时 Java 程序调用同一快照编译产物，不计入套件。未跑全量 CI、生产压测、真实 Redis 诊断故障或双端页面验收。

```sh
./mvnw -pl batch-console-api,batch-orchestrator,batch-trigger,batch-worker/import,batch-common -am -Dtest=ThrottledLoggerTest,TriggerDrainServiceTest,TriggerDrainAdapterTest,WorkflowDagValidatorTest,WorkflowDefinitionValidationTest,ApprovalTypeExclusionsTest,ConsoleAiDiagnosisGovernanceServiceTest,InMemoryRateLimitStoreTest,FixedWidthFormatParserTest,DelimitedFormatParserTest,WaitingPartitionDispatchSchedulerRequestTest,WaitingPartitionDispatchSchedulerTenantIsolationTest,ConsoleOpsSummaryRealtimeStreamTest,PipelineStageProgressCacheTest,QuartzMisfireRecoveryListenerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## 六、整改工作树复核与 PR `#1785` 收口（2027-01-02）

基准为 `origin/main@5672668cb`，对应分支 `refactor/simp-wheels-cleanup`（已提交并创建 PR `#1785`）。在复核发现并修复以下问题后完成推送，仍需等待远端 PR Gate 全绿并合入后再关闭主干待办。

### 已修复的复核发现（已合入 `#1785`）

- **`DS-WHEEL-08` · Java SDK 非严格短周期收到调频提示后停止心跳（已修复）**：`HeartbeatScheduler.java` 恢复下限优先表达式 `Math.max(MIN_HINT_MS, Math.min(maxMs, hintMs))`，并补充 `HeartbeatSchedulerDynamicIntervalTest` 覆盖 50/99/100 ms 边界与调频提示后持续心跳回归。
- **`shard-critical-tests.json` 关键测试清单同步（已修复）**：删除 `ConsoleOpsQueryServiceTest` 后，已同步将 `scripts/ci/shard-critical-tests.json:58` 更新为拆分后的 `ConsoleGovernanceQueryServiceSharedFallbackTest`（3/3 通过并生成 Surefire XML），避免 `unit-it-b2` 门禁因报告缺失失败。
- **Java SDK `ThrottledLogger` 并发淘汰加固（已修复）**：将 `lastEmittedEpochMillis` / `lastAccessEpochMillis` 改为 `volatile long`，`trimStates` 锁内补二次容量检查，过期回收与超限淘汰全部走原子 `computeIfPresent` 与 `states.compute` 串行并按水位线（768）优先淘汰最冷键，补充“离窗键优先回收”与“高并发裁剪下热键不重复放行” 2 项回归单测（`ThrottledLoggerTest` 10/10 通过）。
- **`InMemoryRateLimitStore` 高基数清理节流（已修复）**：增加 1s 清理间隔与 `lastCleanupAt.compareAndSet` 防跨秒惊群（`InMemoryRateLimitStoreTest` 5/5 通过）。
- **其余规约收口（已修复）**：修正 `ApprovalWorkflowService` §1.1 长 Builder 局部承接与类 Javadoc、`WaitingPartitionDispatchScheduler` 空白快照守卫、`SelectSqlAstValidator` 空 schema 过滤、`batch-common` `ThrottledLoggerTest` 线程池 `try/finally` 释放与 `TriggerDrainService` 类注释。

### 已验证及保留边界

| 项目 | 本次证据 | 仍需关注 |
|---|---|---|
| DS-WHEEL-01 | 50,000 个键清理后保留 4,096 项。S3 成功后重置冷却。 | SDK 改为独立容量清理，未做高并发长稳压测。 |
| DS-WHEEL-02、04 | 调度请求复用一次快照解析，两种解析器改用队列，相关测试通过。 | 未测吞吐，避免宣称性能提升比例。 |
| DS-WHEEL-03 | 诊断容量、共享回填、过期、故障降级与并发测试通过。限流桶内改为有序映射和增量计数，并已补 1s CAS 清理节流。 | 仅影响显式 memory 模式，按高基数负载继续观察。 |
| DS-WHEEL-05 | 双 END 诊断不再误报，`WorkflowDagValidator` 与诊断已统一死路校验并返回 `CANNOT_REACH_END`。 | 写入收紧的存量兼容影响由 `WF-END-0102` 持续跟踪。 |
| DS-WHEEL-06 | 重复项放在开头、结尾都返回相同八项，第九个不同值被拒绝。 | 保留格式和请求长度约束。 |
| EXTR | 排水异常翻译、查询只读事务、手动重放新事务入口、审批响应字段与 `shard-critical-tests.json` 关键测试清单均已对齐。 | 待 `#1785` 远端全量 CI 验证。 |

### 验证范围

从 `git diff --name-only --diff-filter=AMR HEAD` 和 `git ls-files -o --exclude-standard` 选取所有新增、修改或重命名的 Test.java 类，再追加 WorkflowDagValidatorTest、TriggerDrainServiceTest、LayerBoundaryArchTest、BoundedContextDependencyArchTest、ControllerPersistenceBoundaryArchTest，组成逗号分隔的 tests。运行 `./mvnw -T 2 -Dtest="$tests" -Dsurefire.failIfNoSpecifiedTests=false test`，58 类 474 项通过，零跳过。独立 SDK 反例没有纳入原有测试。

`python3 scripts/ci/check-console-openapi-paths.py` 核对 504 条路由。对包含新增文件的临时索引运行 `git diff --cached --check`、Java 全限定名与 Lombok 注入检查，并对改动文件检查日志、契约、可读性、文本块、结构化拼接和 Map.of 空值，均通过。未改原工作树索引。未做全量 CI、生产环境验证或其他分支合并后的联合验收。

补跑命令如下。按 Surefire XML 汇总两轮共 66 类 596 项通过，零跳过。其中四个改动过的 E2eIT 共 54 项，就绪交接 3 项、缓存同步 5 项、认证补偿重跑 10 项、补调审批及恢复 36 项。第二轮另外实际执行 HeartbeatSchedulerTest、RequestSignaturesTest、DefaultCompensationServiceTest、BatchDayReplayServiceTest。没有对应测试报告的选择器不计入结果。

```sh
./mvnw -T 2 -Dtest=ReadinessHandoverE2eIT,RuntimeConfigImportCacheE2eIT,SelfServiceJobCompensationHttpE2eIT,WorkflowOccurrenceCatchUpApprovalE2eIT,HeartbeatSchedulerTest,SelectSqlAstValidatorTest,RequestSignaturesTest,RequestSignerTest,DefaultCompensationServiceTest,BatchDayReplayServiceTest -Dsurefire.failIfNoSpecifiedTests=false test
```
