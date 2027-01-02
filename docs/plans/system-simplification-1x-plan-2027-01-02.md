# 1.x 系统减法与架构收敛实施方案（2027-01-02）

- **方案编号**：`SIMP-1X-0102`
- **基线提交**：`batch-platform` `origin/main@ee9796327`（初扫 `bdc28f01a`，已对齐 `#1768`～`#1775`），配对前端 `../batch-console` `3772a770`
- **当前状态**：**只读审查与方案已落盘（未修改任何业务、测试、脚本或 SQL 代码）**；按用户后续明确授权分批次实施
- **权威审查依据**：[前后端全面深度审查报告：设计模式、数据结构、冗余逻辑与过度设计](../review/full-stack-simplification-deep-review-2027-01-02.md) · [前后端代码易读性与控制流深度审查报告](../review/code-readability-control-flow-review-2027-01-02.md)
- **协同关系（严禁重复立项）**：
  - 并发时序、缓存一致性与集合热点修复统一按 [`patterns-collections-2027-01-02.md`](../review/patterns-collections-2027-01-02.md)（`DS-0102-A`～`J`）执行；
  - 审批冗余字段、入站扫描三态就绪复用与补偿局部清理已由 [`design-boundaries-2027-01-02.md`](../review/design-boundaries-2027-01-02.md)（`DESIGN-0102` A/B/C，PR `#629`/`#1769`/`#1768`）承接；
  - 平台角色收紧、后台任务身份棘轮与 2.0 准入边界统一归口 [`backend-architecture-convergence-plan-2027-01-01.md`](backend-architecture-convergence-plan-2027-01-01.md)（`BE-ARCH-0101`）。

---

## 一、定位与总体原则

在 **2.0 Worker 去 JDBC 整体迁移暂缓** 的前提下，本方案作为 **1.x 阶段的系统减法与架构收敛路线图**，专注于消除历史迭代沉淀的**零消费死抽象、大改版遗留孤儿组件、双轨过渡残留与手写缓存抖动**，降低双仓认知负荷与维护成本。

1. **不做百分比行数指标考核**：只删经全仓引用图与调用链证实无生产价值的代码，绝不为凑行数合并核心护栏（详见审查报告第四节 `KEEP-01`～`KEEP-08`）。
2. **缺陷修复与结构减法严格分 PR**：`DS-0102-A`～`G` 等行为/并发修复独立建 PR，不与大面积删死文件混在同一提交，保证任一批次可单点干净回滚。
3. **双仓独立建分支、独立验证、配对核对**：`batch-platform` 与 `batch-console` 各自走短期分支 + Squash PR，涉及 OpenAPI 标记时严格按「后端先合 → 前端 `npm run gen:api` 对齐」顺序推进。
4. **八条核心红线零退让**：保持五层运行模型（`JobPartition` 与 `JobTask` 分离）、`invocation_id`/`claim_token`/`pipeline_instance_id` 围栏、事务 Outbox 与非幂等副作用前置确认、checkpoint 与实时进度隔离、强制 RLS 与四角色审批审计、业务日/结果版本/冻结快照、跨进程入口独立校验及真实 PG 19 集成测试门禁。

---

## 二、分阶段实施路线（Phase A ～ Phase G）

### Phase 0（前置并行线，已立项不重复建卡）：`DS-0102` 并发与缓存正确性收口

- **范围**：优先完成 `DS-0102-A`（P1，`ConsoleRealtimeEventHub.subscribe` 异常释放名额与心跳）及 `DS-0102-B/C/D/E/F/G`（P2）。
- **与本方案的边界**：Phase A/B 的死代码清理与 `DS-0102` 文件域无交集，可并行推进；涉及 `ConsoleSystemStatusService` / `SharedWorkerFallbackPolicy` 的 Phase D 等 `DS-0102` 实时/缓存相关分支稳定后实施。

---

### Phase A：后端零消费死抽象与死代码净除（预计 2 个小型后端 PR，零外部契约变更）

#### PR-A1：清理废弃 Worker 旧静态路由体系与 `batch-common` 死类（对应 `SIMP-BE-DEL-01`、`SIMP-BE-DEL-02`、`SIMP-BE-DEL-03`）

- **改动清单**：
  1. 删除 `batch-orchestrator` 中零注入的 `WorkerRouter.java`、`DefaultWorkerRouter.java`、`WorkerRoutingPolicy.java`、`DefaultWorkerRoutingPolicy.java` 及 `DefaultWorkerRoutingPolicyTest.java`（保留真实在用的 `WorkerSelector` / `DefaultWorkerSelector` 体系，并清理 `WorkerSelector.java` Javadoc 中对比已删接口的过时注释）；
  2. 删除 `batch-worker/core` 的 `WorkerRouteAdapter.java` 及 `import`/`export`/`process`/`dispatch`/`atomic` 5 个子模块的 `*WorkerRouteAdapter.java` 与 `AtomicWorkerRouteAdapterTest.java`（核实 `batch-common` 的 `WorkerRouteModel.java` 仍被 6 个生产类引用，予以保留，不列入删除清单）；
  3. 删除 `batch-common` 零生产引用的 `context/AuditContext.java`、`context/ExecutionContext.java`、`context/TraceContext.java` 与 `validation/PathSanitizer.java`（含 `PathSanitizerTest.java`）；
  4. 删除 `batch-common` 零标注且已 `@Deprecated` 的 `DistributedLock.java`、`DistributedLockAspect.java`、`DistributedLockAcquireException.java`、`BatchDistributedLockAutoConfiguration.java`，并从 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 及引用该自动配置的测试排除列表中同步移除。
- **回滚与风险边界**：纯删除零消费类，无 DB、HTTP、Kafka、Redis 协议变化。
- **验收命令与标准**：
  - `./mvnw -ntp test-compile` 全仓 17 模块编译 0 错误；
  - `./mvnw -ntp -pl batch-common,batch-orchestrator,batch-worker/core,batch-worker/import,batch-worker/export,batch-worker/process,batch-worker/dispatch,batch-worker/atomic test` 相关单测与 `ArchTest` 全绿；
  - `python3 scripts/ci/check-code-doc-references.py` 与 `python3 scripts/ci/report-project-structure.py --check` 通过。

#### PR-A2：`batch-console-api` 未装配内存 Excel Store 与孤儿元数据清理（对应 `SIMP-BE-DEL-04`、`SIMP-BE-DEL-05`）

- **改动清单**：
  1. 删除零引用的 `WorkflowExcelColumnMetadata.java`（核对保留 `messages*.properties` 中仍被 `ConfigPackage*` 使用的 `excel.guide.*` 键值）；
  2. 删除零引用的 `WorkflowTopologyQuery.java`，并同步移除 `QueryRecordConstructionConventionTest.java` 第 70 行硬编码白名单条目；
  3. 删除未注册为 Spring Bean、生产零引用的 `InMemoryTenantConfigExcelStore.java` 及 `InMemoryTenantConfigExcelStoreTest.java`（保留 `TenantConfigPackageExcelImportStore` 接口与生产唯一加密共享实现 `RedisTenantConfigExcelStore`）。
- **验收命令与标准**：
  - `./mvnw -ntp -pl batch-console-api test`（含 `ConfigPackageExcelValidator*Test`、`QueryRecordConstructionConventionTest`、`ConsoleTenantConfigPackageExcelPatchIntegrationTest`）全部通过。

---

### Phase B：前端改版遗留孤儿组件、死类型别名与死 API 导出清理（预计 2 个前端 PR）

#### PR-B1：清理 21 个零生产引用孤儿 Vue 组件与 1 个未路由桌面旧页（对应 `SIMP-FE-DEL-01`）

- **改动清单**：
  1. **删除未挂载路由的桌面旧页**：`src/views/log/ExecutionLog.vue`（确认移动端 `MExecutionLog.vue` 与 `ObservabilityQueryTabs` 内的 `ExecutionLogsTab.vue` 不受影响）；
  2. **删除已内联合并进父视图的旧组件**：`ShardCatalogList.vue`、`AiConversationSidebar.vue`、`TagResourceTab.vue`、`SelfServiceFailedJobsTab.vue`、`SelfServiceTriggerPauseTab.vue`、`CalendarMiniCreateDrawer.vue`、`WindowMiniCreateDrawer.vue`、`JobDefinitionTaxonomyColumns.vue`、`JobDefinitionTaxonomyFilters.vue`、`JobDefinitionTriggerModeField.vue`；
  3. **核实无在途分支挂载后删除零引用组件**：`JobInstanceStepsPanel.vue`、`WorkflowNodeInspector.vue`、`JobDetailInspector.vue`、`OpsMetricGrid.vue`、`BusinessDayOpsOverviewCard.vue`、`SnapshotKpiTab.vue`、`VirtualProTable.vue`、`AiImageAttachmentPicker.vue`、`TraceReturnBar.vue`、`FreshnessBadge.vue`、`DependencyCreateDialog.vue`；
  4. **测试与语言包同步**：将旧独立单测（如 `ShardCatalogList.test.ts`、`TagResourceTab.*.test.ts`）中尚未被新父页面测试覆盖的有效业务断言补入 `ShardManagementCenter` / `TagManagement` 测试后再移除死单测；清理父测试中无用的 `stubs: { CalendarMiniCreateDrawer: true, ShardCatalogList: ... }`；清理仅被上述已删组件独占的 `locales/*.ts` 孤儿翻译段；重跑构建刷新 `src/types/components.d.ts`。
- **验收命令与标准**：
  - `npm run lint`（0 warning）、`npm run type-check`、`npm run test:unit`、`npm run check:ui-antipatterns`、`npm run check:ui-harness`、`npm run build` 全部通过。

#### PR-B2：清理 `console-api.ts` 25 个死类型别名、无分页死 API 包装与未接线 TS 模块（对应 `SIMP-FE-DEL-02`、`SIMP-FE-DEL-03`）

- **前置微裁定（实施前确认 1 项）**：
  - 核查 `@tanstack/vue-query` 在 `batch-console` 中除零引用的 `useConsoleQuery.ts` 外是否全站零使用：若是，推荐一并移除 `useConsoleQuery.ts` 与 `@tanstack/vue-query` 依赖，消除悬空技术栈；
  - 核查 `useLivePipelineProgress.ts` + `usePipelineProgress.ts` + `useProgressEta.ts` 是否近期有明确排期挂载到文件流水线详情页：若无近期排期则清理（后端 API 与 `stream.ts` 底层能力仍在），避免维护一套从未在真实 DOM 跑过的进度状态机。
- **改动清单**：
  1. 从 `src/types/console-api.ts` 移除 25 个生产与测试均 0 引用的 schema 别名；
  2. 从 `observabilityQueries.ts` 移除已被 `*Page` 替代且 0 引用的 `queryOutboxRetries`、`queryOutboxDeliveries`、`queryRetries`、`queryExecutionLogs`；从 `workflowQueries.ts` 移除 0 引用的 `queryWorkflowNodes`、`queryWorkflowEdges`、`queryWorkflowRuns`、`queryWorkflowTopology`；从 `ops.ts` 移除 0 引用的 `listGovernanceParams`、`updateGovernanceParam`、`resetGovernanceParam`、`listArchivePolicies`、`upsertArchivePolicy`；
  3. 清理 `jobTemplates.ts`、`jobDefinitionDisplay.ts`、`useJobDefinitionTaxonomyQuery.ts`、`useRouteFilters.ts` 及 `pagination.ts` / `pipelineMeta.ts` / `configReleases.ts` / `dashboard.ts` / `schedulerSnapshotPresentation.ts` / `constants/status.ts` 中已核实 0 引用的死导出（同步处理 `patterns-collections-2027-01-02.md` §二已登记的 `workflowRunNodes.ts`）。
- **验收命令与标准**：
  - `npm run gen:api:check`、`npm run type-check`、`npm run lint`、`npm run test:unit`、`npm run preflight:changed:all` 全绿。

---

### Phase C：后端同构样板与假接口合并（预计 1～2 个后端 PR）

- **改动清单**（对应 `SIMP-BE-MRG-01`、`SIMP-BE-MRG-02`、`SIMP-BE-MRG-03`）：
  1. **`ScheduleForwarder` 假接口收敛**：确认 CGLIB 代理下 `@Retryable` 行为不变后，移除全仓零调用方引用的 `ScheduleForwarder` 接口，保留 `DefaultScheduleForwarder`（或统一改为接口调用，消除“有接口却全注入具体类”的不一致）；
  2. **3 个同名 `KafkaMqMessagePublisher` 空壳子类收敛**：在 `orchestrator`、`trigger`、`worker-core` 各自的 Kafka 配置类中通过 `@Bean("...MqMessagePublisher")` 直接装配 `SpringKafkaMqMessagePublisher`，删除 3 个仅含 `super(kafkaTemplate)` 的同名子类；
  3. **两份 `RedisRateLimitCircuitBreaker` 状态机配置收敛**：在 `batch-common` 提炼纯 Resilience4j 连续失败配置辅助方法（不注册全局 Bean），`orchestrator` 与 `console-api` 保留各自专属配置绑定与完全一致的 Micrometer 指标名。
- **验收命令与标准**：
  - `OutboxPublishCircuitBreakerKafkaFailureIntegrationTest`、`MqRoutingModeSingleIntegrationTest`、两模块 `RedisRateLimitCircuitBreakerTest` 全绿；核对暴露指标名 0 变化。

---

### Phase D：运行期缓存平滑化、重复查询与客户端全拉收敛（双仓各 1 个 PR）

- **改动清单**（对应 `SIMP-SYS-01`、`SIMP-SYS-02`、`SIMP-SYS-03`）：
  1. **有界 TTL 缓存替代 `ConcurrentHashMap.clear()`**：将 `ConsoleSystemStatusService.workerCache`（容量上限由 64 调至 1,024）与 `SharedWorkerFallbackPolicy.tenantAllowCache` 改为有界逐出（Caffeine `expireAfterWrite(10s)` + `maximumSize`），消除满容时整表 `.clear()` 造成的瞬时回源抖动；
  2. **文件通道查询链路去重**：消除 `ConsoleFileQueryService#fileChannels` 内重复的二次 `resolveTenant` 调用，让 `DefaultConsoleFileChannelApplicationService#list` 与 `ConsoleFileQueryService#fileChannels` 共享同一内部查询投影逻辑，**严格保持 Controller 层两个端点的 `@PreAuthorize` 角色注解差异不变**；前端核实返回字段已是 camelCase 后精简 `system.ts#listFileChannels` 的整表 `camelizeRowKeys` 遍历；
  3. **`fetchAllPageItems` 调用点审计收窄**：对仍调用 `fetchAllPageItems` 的大表下拉选择器，优先改接后端已有的 `/codes` 轻量接口或服务端 keyword 分页接口，仅对确有全量小集合需求的场景保留 `fetchAllPageItems`。
- **验收命令与标准**：
  - 缓存过期、上限单键逐出、`evictAll()` 与四角色权限回归测试全部通过；前端相关页面 Vitest 与 `preflight:changed:all` 通过。

---

### Phase E：协议与外部消费者取证后裁定批次（对应 `SIMP-VER-01`～`SIMP-VER-05`）

本阶段**先取证、后动刀**，每项满足准入证据后才单独提 PR（`SIMP-VER-01`～`04` 首轮取证与处置记录见 [`../verifications/simp-ver-evidence-and-deprecations-2027-01-02.md`](../verifications/simp-ver-evidence-and-deprecations-2027-01-02.md)）：

1. **`SIMP-VER-01`（`JobTaskResponse`）**：**已完成**——核实 `WorkerController#claimedTasks` 返回 `ClaimedTaskSummaryResponse`、五语言 SDK 与 fixture 0 引用，同步修正 `docs/api/orchestrator-internal.openapi.yaml` 并删除 `JobTaskResponse`；
2. **`SIMP-VER-02`（`BatchRetryMessage` / `BatchDeadLetterMessage`）**：**已取证暂保留**——确认 `DeadLetterPublisher` 实际发送 6 字段 Map 信封、两 record 生产 0 引用但受 `kafka-event-schema.golden` 守护，待外部消费方确认无依赖后再经独立 schema PR 处置；
3. **`SIMP-VER-03`（`ConsoleFilePipelineObservabilityController` 旧双路由 & 旧 dirty 进度流）**：**已标弃用 + 核实 `#1763`**——确认前端与脚本 0 调用后，已为 `/api/console/file-pipeline-observability*` 标 `@Deprecated` 与 OpenAPI `deprecated: true`（不删端点）；核实 `#1763` 零订阅零 SQL 短路已在主干生效，按 `BE-ARCH-0101` 阶段 B 周期复审退役；
4. **`SIMP-VER-04`（`batch-orchestrator` 53 个 `@Scheduled` 方法）**：**已完成只读盘点**——登记 5 个纯只读 Prometheus 指标采样器与 `batch.shedlock.*` 指标，待 Staging / `BF-20261120-01` 实测后再评估，**严禁跨业务职责合并状态推进调度器**；
5. **`SIMP-VER-05`（后端先行暴露但前端未接线的端点）**：逐组与产品路线图对齐，在 OpenAPI 明确标注自动化/CLI 用途或试点开关边界，不在 1.x 盲目扩写。

---

### Phase F：轻量防退化巡检收口（对应 `GOV-0102-02`、`GOV-0102-03`，排在 Phase A/B 完成后）

1. **规约白名单自洁（`GOV-0102-02`）**：在各减法 PR 中同步清理测试硬编码路径白名单，确保规约测试对不存在的路径直接报错而非静默跳过；
2. **前端跨文件死导出报告评估（`GOV-0102-03`）**：在 Phase B 存量孤儿组件清理完毕后，在 `batch-console` 试点评估 `knip`（仅作为本地/周期巡检 `report` 工具，确认对动态路由、`components.d.ts` 与测试工具误报可控，不贸然加入 PR 硬阻断门禁）。

---

### Phase G：控制流、长条件、方法套方法与重复属性读取精修（排在 Phase A/B 删完死代码后执行）

逐处源码行号、改前/改后写法及**严禁误改的四类重读边界**见 [`../review/code-readability-control-flow-review-2027-01-02.md`](../review/code-readability-control-flow-review-2027-01-02.md)。本阶段全部为方法内纯等价结构优化，不新增机械次数型 CI 门禁。

#### PR-G1：后端控制流、复合条件拍平与不可变属性单次获取（涉及 19 个生产文件，对应 `#1779`）

- **改动清单**：
  1. **分支与嵌套三元（`READ-BR-01..05`）**：`DefaultDiagnosisRuleEvaluator.java:76` 7 分支枚举 `if-else` 改为无 `default` 的编译器穷举 `switch`；`ConsoleAiConversationService.java:209` 与 `WorkflowTerminalOutboxService.java:112` 多层嵌套三元拆为平铺具名辅助方法；`EmailNotificationSender.java:92` 消除冗余 `else` 缩进；`ImportIngressScanner.java:811` 绑定类型分支改为 `switch` + 私有转换方法；
  2. **长复合 `if` 提取（`READ-IF-01..04`）**：将 `TenantConfigPackageExcelApplyService.java:1184` 与 `TenantWorkflowDefinitionApplySupport.java:165` 两处逐字重复的 5 项单作业壳调度归属判断提为同域共享纯谓词；将 `BatchDayCatchUpReconciliation.java:234`、`TriggerCatchUpIdentity.java:26`、`ImportIngressScanner.java:803` 混合多层含义的长 `if` 拆为分层命名 `boolean`（**严格保持 `seen.add(...)` 等有副作用表达式在最后的原短路求值顺序**）；
  3. **嵌套调用拍平（`READ-FLAT-01..04`）**：拍平 `TriggerCatchUpIdentity.java:25`（先 `toJson` 再 `fromJsonStrict`）、`WorkflowExecutionGraphAssembler.java:117`、`ConsoleUserBatchWorkbookParser.java:66` 与 `DefaultWorkflowRunLaunchService.java:649`（保留第 4 参数 `Supplier` 惰性求值不提前触发）；
  4. **纯不可变 Record / 只读配置单次提取（`READ-PROP-01..06`）**：在非空守卫通过后提取一次局部变量，收敛 `DefaultCompensationService#launchCompensation`（`request.target()` 15 次）、`DefaultTriggerService#validateRequest`（`command.request()` 13 次）、`DefaultConsoleAiApplicationService#buildAuditCommand`（`context.result()` 14 次）、`SftpDispatchChannelAdapter#openSftpConnection`（`ctx.connConfig()` 12 次，显式区分 `originalHost` 与防 DNS rebinding 的 `connectHost`）、`RegisterStep#reuseExistingFileRecord`（同方法重复读 `TRACE_ID` / `KEY_OBJECT_NAME`）与 `WorkflowRunReplaySnapshotResolver#freezeSelectedDefinitions`（`entry.getKey()` 9 次绑定为 `jobCode`）。**严禁合并任何 `insert/CAS` 后的数据库胜出行重读与时钟/单号采样（`READ-KEEP-PROP-02/03/04`）**。
- **验收命令与标准**：
  - `make spotless`、`python3 scripts/ci/check-java-control-flow.py --base origin/main`、`python3 scripts/ci/check-java-readability.py` 通过；
  - 受影响模块单测、`PositionalArgsConventionTest` 与 `pmd:check` 全绿。

#### PR-G2：前端分支表驱动、复合守卫收敛与导航路径拍平（涉及 8 个文件，对应 `#632`）

- **改动清单**：
  1. **分支与重复尾块（`READ-BR-06..07`）**：`oidcBatchCsv.ts:58-114` 抽出有引号字段读取并合并两分支重复的分隔符推进尾块（清零 4 处冗余 `else`）；`useKeyboardShortcuts.ts:53-73` 9 分支按键文案映射改为静态字典查表（**保留 `interceptors.ts` 异构优先级 `if-else-if` 链不动**）；
  2. **复合守卫提取（`READ-IF-05..06`）**：`useJobBundleRecovery.ts` 提取共性的 6 项权限/租户/会话校验谓词；`BatchDayWindow.vue` 提取 `anyCatchUpActionBusy` 收敛 4 个并发按钮互斥判断；
  3. **嵌套集合转换与静态回调解构（`READ-FLAT-05`、`READ-PROP-07`）**：统一 `LayoutSidebar.vue`、`MobileTabBar.vue`、`MOpsSummary.vue`、`CommandPalette.vue` 4 处重复的 4 层 `new Set(visibleGroups.flatMap(...split(...)))` 为单一路径归一函数（统一剥离 `?` 与 `#`）；在 `useWorkflowRunActions.ts` 与 `useJobInstanceActions.ts` 顶层仅解构静态 `t`/`router` 函数引用，**100% 保留所有跨 `await` / 弹窗确认前后的 `opts.tenantId()`、`readActiveTenantIdOrNull()`、`isCurrent()` 与 `Ref.value` 重读断言（`READ-KEEP-PROP-01`）**。
- **验收命令与标准**：
  - `npm run lint`、`npm run type-check`、`npm run test:unit`、`npm run preflight:changed:all` 全绿。

---

## 三、明确不纳入 1.x 减法的事项（防过度重构速查）

| 类别 | 明确不做的动作 | 原因 |
|---|---|---|
| 跨模块读/写 Mapper 合并 | 不把 `batch-orchestrator` 与 `batch-console-api` 的同名 Mapper/Entity 抽入 `batch-common` | 会破坏控制面热事务与 BFF 只读从库路由边界，并导致数据库角色最小权限扩散（`KEEP-01`） |
| Worker SPI 与消费骨架折叠 | 不删除 `XxxTaskExecutor` SPI 包装，不把 5 个 `*TaskConsumer` / `*WorkerLoop` 合成单一大类 | 会破坏第三方 JAR `ServiceLoader` 插件能力、多合一进程装配及手动 ACK 背压隔离（`KEEP-02`、`KEEP-03`） |
| 基础设施 Port 一刀切去接口 | 不批量删除 Redis/Kafka/S3/HTTP 探针等单生产实现 Port 接口 | 会丧失无容器故障时序单测能力与云托管切换边界（`KEEP-04`） |
| 纯决策策略回退内联 | 不把 `#1749`/`#1764`/`#1765` 刚抽出的无 I/O `*DecisionPolicy` 塞回千行 Service，也不继续硬拆已按 17 类分好的 `replay` 包 | 纯策略是复杂状态组合单测的核心支点；`replay` 包已在 `#1766` 裁定不再续拆（`KEEP-05`） |
| 数据库盲目合表或拆表 | 不在 1.x 新建 `batch.file_group_arrival`，不强行合并五层执行表或步骤表 | `V1`–`V12` 刚完成 406 脚本收口与结构瘦身，无实测热点支撑的表结构折腾风险远大于收益 |
