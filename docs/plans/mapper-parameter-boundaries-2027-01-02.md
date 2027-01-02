# MAP-0102 · MyBatis 集合参数与动态 SQL 边界整改方案

2027-01-02 · 仓内代码与快速单测 / `XMLMapperBuilder` 语义 / ArchTest / 静态治理已全部验证通过（待合入与 CI PG 19 集成复核）。审查基线为后端 `dcc7363a3` 与本地工作流改动，含新增的完整节点查询。负责人按下表划分。证据见[逐句复核台账](../review/mapper-parameter-boundaries-2027-01-02.md)，进度见[当前待办](todo-master.md)。

## 1. 统一 Mapper 层兜底

**40 个 Mapper 全部修改生产映射并补回归测试，覆盖 125 条语句（127 处 `MapperCollectionGuard` 独立参数守卫，含 F075/F076 双集合独立校验）。** 调用方已有判空可以避免数据库往返，不能替代直接调用 Mapper 时的保护。保留原有业务短路。以下目标行为已全部落地并完成离线 MyBatis `XMLMapperBuilder` 语义与快速单测验收。

| 处置 | Mapper 改法 | 直接调用验收 |
|---|---|---|
| 零命中 | 在 XML 用 `<choose>` 包住完整正向范围谓词。非空时才拼列名、`IN` 和 `<foreach>`，否则在相同逻辑位置使用恒假条件，例如 `AND FALSE`。多处引用逐处覆盖，检查 OR 分组和子查询。 | null、空集合均生成合法 SQL，列表为空，单对象无匹配，分组无记录。不得省略必选范围。 |
| 拒绝 | 在映射语句入口、任何分支和写入 CTE 前校验必选集合。建议先用语句首部 `<bind>` 调用固定的 Java 校验方法，传入实际绑定参数，校验失败抛出可定位语句与参数名的异常。 | null、空集合在发 SQL 前失败。禁止用零计数伪装准入通过、对账成功或写入成功。 |
| 分句处理 | 同一文件按 F 编号分别采用上述两种行为。写操作按实际副作用分类，覆盖以 `select` 映射的续租、发布和回执认领。 | 各参数独立置空，再同时置空。不得只拦截最终返回行。 |

两类均拒绝集合内的 null 元素及非法空白标识，不静默剔除部分写入目标。保持原参数名、对象和生成键回填路径。先用 K34、K01、K18 验证实际 MyBatis 配置下的查询、写入和状态校验，确认异常根因、参数解析及合法批次行为后再推广。同文件重复校验可复用 SQL 片段，每条映射均需独立生效。若改用 Java 参数类型约束，直接调用底层映射也必须受保护。

| 任务 | 优先级与负责模块 | 交付和完成条件 |
|---|---|---|
| MAP-01 | P1 · Console API，配对 batch-console | 按 M01 修复实例批量状态查询，补 MVC、Mapper、OpenAPI 和调用方验证。 |
| MAP-02 | P1 · Orchestrator 调度与配置 | 按 M02 固定租约回收、Outbox、重试的有界读取，核对默认值与部署配置。 |
| MAP-03 | P1 · Orchestrator 归档、清理、状态推进及 Worker | 在 Mapper 拒绝非法写入批次，用 PG 19 验证合法空批短路、过期身份零修改。禁止去掉 CAS、租户与代际条件。 |
| MAP-04 | P2 · Import、Orchestrator | 按 K36 保护查询、归档与删除，保留 F138 回退，另核对快照替换、监控分支与分片接口。 |
| MAP-05 | P2 · Console、Orchestrator、Trigger、Worker 各模块 | 对照 F001–F148 完成剩余 Mapper 兜底与关联筛选回归。保留安全短路和既有筛选语义，补缺失的边界用例。 |
| MAP-06 | P2 · 平台工程与测试 | 核对 D 表及共享 SQL，建立针对高风险调用的回归集。静态检查先试运行，确认漏报与误报后另议阻断。 |

MAP-01、02 可独立交付。MAP-03 先于对写语句的任何通用化改造。MAP-04 的快照业务语义需由 Import 负责人明确。MAP-05 沿用前四批已验收证据，MAP-06 汇总结果。任务编号与报告的证据编号 M、F、D 分开使用。

## 2. 40 个 Mapper 逐项派工

按后端 `20d3137b0` 的 XML 完整路径计数。Console API 14 个、Orchestrator 22 个、Trigger 2 个、Dispatch 2 个。每个 K 编号均需实现并验证。对照[逐句台账](../review/mapper-parameter-boundaries-2027-01-02.md)中的方法、参数和调用方执行，148 条集合语句中其余 23 条保留原语义并做关联回归。K24、K27 还要修扫描上限，M02 的 RetryScheduleMapper 单列，不计入 40 个。

### batch-console-api

| 编号 | Mapper | F 编号 | 处置 | 任务 | 修改边界与验收 |
|---|---|---|---|---|---|
| K01 | [CalendarHolidayMapper](../../batch-console-api/src/main/resources/mapper/CalendarHolidayMapper.xml#L45) | F003–F004 | 拒绝 | MAP-05 | 插入和冲突更新均拒绝空 list。导入请求已有非空约束，配置和 Excel 入口已有短路。分别验证空请求拒绝、空日历零插入及有效节假日批次行数。 |
| K02 | [ConsoleAiConversationMapper](../../batch-console-api/src/main/resources/mapper/ConsoleAiConversationMapper.xml#L88) | F005 | 拒绝 | MAP-05 | 轮次查询拒绝空 turnStatuses。完成态来自单值或固定集合。两条路径均断言状态非空，未完成轮次不得进入结果。 |
| K03 | [ConsoleClusterDiagnosticMapper](../../batch-console-api/src/main/resources/mapper/ConsoleClusterDiagnosticMapper.xml#L137) | F006–F009 | 拒绝 | MAP-05 | 两项计数拒绝空 statuses，终态统计和归档覆盖分别拒绝空 terminalStatuses、targetTables。四项诊断使用内部状态或归档表常量。逐项断言绑定非空，混合状态样本的计数与归档覆盖正确。 |
| K04 | [ConsoleUserAccountMapper](../../batch-console-api/src/main/resources/mapper/ConsoleUserAccountMapper.xml#L27) | F012 | 拒绝 | MAP-05 | 启动核查拒绝空 usernames，避免漏检内置账号。启动检查传内置账号清单。断言清单非空且只查指定账号，普通用户不能出现在核查结果中。 |
| K05 | [ConsoleWebhookDeliveryLogMapper](../../batch-console-api/src/main/resources/mapper/ConsoleWebhookDeliveryLogMapper.xml#L77) | F013–F014 | 拒绝 | MAP-03 | 候选查询与认领均拒绝空 eligibleStatuses。默认方法提供可重试状态。用相同样本验证候选和认领一致，已完成或并发已认领记录更新零行。 |
| K06 | [FilePipelineMapper](../../batch-console-api/src/main/resources/mapper/FilePipelineMapper.xml#L104) | F015 | 拒绝 | MAP-05 | 停用检查拒绝空 statuses，禁止误报零活跃。租户操作传固定活跃状态。混合终态与活跃流水线，验证计数及停用判定。 |
| K07 | [FilePipelineStepRunMapper](../../batch-console-api/src/main/resources/mapper/FilePipelineStepRunMapper.xml#L54) | F016–F018 | 零命中 | MAP-05 | 三条查询对空 pipelineInstanceIds 均返回空列表。授权查询统一拦空。空 ID 时三次查询均不发生，非空时执行记录、进度、文件按同一租户和实例对齐。 |
| K08 | [JobDefinitionMapper](../../batch-console-api/src/main/resources/mapper/JobDefinitionMapper.xml#L398) | F019–F020 | 拒绝 | MAP-03 | 依赖插入拒绝空 rules，启停更新拒绝空 ids。三处依赖写入均判非空，批量启停入口已有校验。验证清空旧依赖时不插空批，空启停请求拒绝且跨租户零修改。 |
| K09 | [JobInstanceMapper](../../batch-console-api/src/main/resources/mapper/JobInstanceMapper.xml#L326) | F023–F026 | 分句处理 | MAP-01 | F023–025 拒绝空 statuses 或 activeStatuses，F026 空 instanceNos 返回空列表，另修 M01。HTTP 缺失、空白及混合空项拒绝，验证合法批查和单值补偿，F021–022 保留可选筛选。 |
| K10 | [OutboxRetryLogMapper](../../batch-console-api/src/main/resources/mapper/OutboxRetryLogMapper.xml#L97) | F031 | 拒绝 | MAP-05 | 概览计数拒绝空 statuses，保留 F029–030 可选筛选。概览固定重试状态。验证统计不包含无关状态，列表与总数维持可选状态过滤。 |
| K11 | [TenantMapper](../../batch-console-api/src/main/resources/mapper/TenantMapper.xml#L72) | F034 | 拒绝 | MAP-05 | 批建前后查询均拒绝空 tenantIds，保留 F032–033 排除规则。批建入口已限制 1–50 项。验证空请求不进批查，合法请求在创建前后查同一组 ID，隐藏租户规则保持。 |
| K12 | [WorkflowEdgeMapper](../../batch-console-api/src/main/resources/mapper/WorkflowEdgeMapper.xml#L49) | F035 | 零命中 | MAP-05 | 边查询对空 workflowDefinitionIds 返回空列表。按定义 ID 分段。用 0、1、200、201 个定义验证零调用、分段次数和边归属。 |
| K13 | [WorkflowNodeMapper](../../batch-console-api/src/main/resources/mapper/WorkflowNodeMapper.xml#L55) | F036 | 零命中 | MAP-05 | 节点查询对空 workflowDefinitionIds 返回空列表。同批验证节点分段，末段非空，跨租户同码定义不混入，节点与边使用相同定义集合。 |
| K14 | [WorkflowRunMapper](../../batch-console-api/src/main/resources/mapper/WorkflowRunMapper.xml#L152) | F039 | 拒绝 | MAP-05 | 停用计数拒绝空 statuses，保留 F037–038 可选筛选。活跃状态由调用方提供。验证租户停用计数排除终态，列表可选筛选与总数一致。 |

### batch-orchestrator

| 编号 | Mapper | F 编号 | 处置 | 任务 | 修改边界与验收 |
|---|---|---|---|---|---|
| K15 | [AdminTestDataCleanupMapper](../../batch-orchestrator/src/main/resources/mapper/AdminTestDataCleanupMapper.xml#L341) | F044 | 拒绝 | MAP-03 | 精确清理在选择目标表前拒绝空 tenantIds，覆盖全部 46 处展开。精确租户清理先拒空。参数化覆盖 45 个目标分支，验证空目标不发写入、合法目标不碰对照租户。另测前缀清理中空关联集合仍保留前缀语义。 |
| K16 | [BatchDayInstanceMapper](../../batch-orchestrator/src/main/resources/mapper/BatchDayInstanceMapper.xml#L143) | F045 | 拒绝 | MAP-05 | 两个调度入口共用的查询拒绝空 dayStatuses。截止与结算使用不同固定状态。验证两个调度器各自候选范围，空结果不推进。 |
| K17 | [BatchDayReplayEntryMapper](../../batch-orchestrator/src/main/resources/mapper/BatchDayReplayEntryMapper.xml#L41) | F046–F049 | 分句处理 | MAP-03 | 插入和收尾分别拒绝空 records、rejectedStatuses，空 businessKeys、sourceInstanceIds 返回空结果，F049 两处同步保护。会话空条目拒绝，影响集合空时短路。验证无候选零插入、拒绝收尾仅处理预期状态以及资产和分发两个空影响路径。 |
| K18 | [BatchDayReplaySessionMapper](../../batch-orchestrator/src/main/resources/mapper/BatchDayReplaySessionMapper.xml#L81) | F050 | 拒绝 | MAP-03 | 状态转换拒绝空 expectedStatuses，保留原状态比较。审批、取消、输出重放、终态对账均传转换前状态。逐路径核对绑定集合非空，并发旧状态更新零行。 |
| K19 | [DeadLetterTaskMapper](../../batch-orchestrator/src/main/resources/mapper/DeadLetterTaskMapper.xml#L96) | F051–F052 | 拒绝 | MAP-05 | 积压统计拒绝空 statuses，自动重试拒绝空 replayStatuses。积压统计与重试使用独立状态清单。断言均非空，已完成任务不再入选。 |
| K20 | [DispatchSecretBindingMapper](../../batch-orchestrator/src/main/resources/mapper/DispatchSecretBindingMapper.xml#L14) | F053 | 零命中 | MAP-05 | 绑定查询对空 channelCodes 返回空列表。渠道集合由解析器判空。覆盖单渠道与文件束，零渠道不查绑定，有效渠道仅返回同租户结果。 |
| K21 | [DownstreamAdmissionMapper](../../batch-orchestrator/src/main/resources/mapper/DownstreamAdmissionMapper.xml#L9) | F054 | 拒绝 | MAP-05 | 阻断检查拒绝空 channelCodes，禁止默认放行。无渠道已提前返回。验证不发 SQL、多个渠道中任一阻断生效，空白渠道不扩大查询。 |
| K22 | [FileGovernanceMapper](../../batch-orchestrator/src/main/resources/mapper/FileGovernanceMapper.xml#L599) | F055–F056 | 拒绝 | MAP-03 | 元数据更新拒绝空 allowedStates，失败收尾拒绝空 pipelineInstanceIds。人工处理、认领和释放已有状态约束，失败步骤批次拦空。验证迟到释放零更新、空流水线集不写、合法批次只修改目标。 |
| K23 | [JobInstanceMapper](../../batch-orchestrator/src/main/resources/mapper/JobInstanceMapper.xml#L165) | F057–F059、F062 | 分句处理 | MAP-03 | F057–059 空 ids、fairShareGroups、queueCodes 各自零命中，F062 拒绝空 terminalStatusCodes。实例、分组、队列 ID 已短路，终态来自策略。回归空集不查询、终态步骤收尾以及子集重放空作业码拒绝，保留取证可选过滤。 |
| K24 | [JobPartitionMapper](../../batch-orchestrator/src/main/resources/mapper/JobPartitionMapper.xml#L475) | F063–F065 | 分句处理 | MAP-02 | 插入拒绝空 list，续租前拒绝空 items，空 queueCodes 零命中，另修 D0931 上限。验证分片切批、主键回填、续租归属及队列分组。D0915、D0927 按 M05 核对。 |
| K25 | [JobStepInstanceMapper](../../batch-orchestrator/src/main/resources/mapper/JobStepInstanceMapper.xml#L71) | F066 | 拒绝 | MAP-03 | 步骤插入拒绝空 list。任务创建与分块工具已有保护。空步骤零写入，跨块尾批数量和步骤归属正确。 |
| K26 | [JobTaskMapper](../../batch-orchestrator/src/main/resources/mapper/JobTaskMapper.xml#L106) | F067–F068 | 分句处理 | MAP-03 | 任务插入拒绝空 list，空 jobPartitionIds 返回空列表。分块插入与等待分片读取已有保护。验证空批零 SQL、剔除无效 ID 后零查询及跨块主键回填顺序。 |
| K27 | [OutboxEventMapper](../../batch-orchestrator/src/main/resources/mapper/OutboxEventMapper.xml#L62) | F071–F083 | 拒绝 | MAP-02 | F071–074 拒绝空 ids，F075–076 分别校验 ids 和 fromStatuses，任一空即拒绝，F077 拒绝空 statuses，F078–083 拒绝空 ids 或 outboxIds，另修 D0999 上限。验证旧认领零回写、重投计数与更新范围一致、复制失败不删除热表。 |
| K28 | [PipelineProgressClaimMapper](../../batch-orchestrator/src/main/resources/mapper/PipelineProgressClaimMapper.xml#L48) | F084–F085 | 零命中 | MAP-05 | 认领和运行阶段两次读取对空 pipelineIds 均零命中。输入去重、过滤并拦空，认领结果由同一 IN 约束。验证全无效 ID、无认领、部分命中三种路径，第二次查询仅绑定交集。 |
| K29 | [ResultVersionMapper](../../batch-orchestrator/src/main/resources/mapper/ResultVersionMapper.xml#L222) | F086 | 零命中 | MAP-05 | 版本查询对空 ids 返回空列表。输出重放和业务键加载均拦空。验证两条空版本路径的各自返回或拒绝语义，合法版本归属不变。 |
| K30 | [SuccessInstanceArchiveMapper](../../batch-orchestrator/src/main/resources/mapper/SuccessInstanceArchiveMapper.xml#L158) | F087–F125 | 拒绝 | MAP-03 | 39 条语句分别拒绝空集合，F089–092 校验 pipelineIds，F120 校验 parentIds，其余校验 instanceIds。父候选和流水线子集分别判空。以归档批次覆盖全部锁定、复制、对账、删除路径，父空零写入、子空不影响父归档、对账失败全回滚。 |
| K31 | [TenantSchedulerSnapshotMapper](../../batch-orchestrator/src/main/resources/mapper/TenantSchedulerSnapshotMapper.xml#L80) | F126 | 拒绝 | MAP-03 | 快照插入拒绝空 rows。无租户和无快照行均已短路。验证空集合零写入，多个租户的在线数和快照行一一对应。 |
| K32 | [TriggerRequestMapper](../../batch-orchestrator/src/main/resources/mapper/TriggerRequestMapper.xml#L171) | F127–F129 | 拒绝 | MAP-03 | 依次拒绝空 pendingStatuses、protectedStatuses、expectedStatuses，保留 NOT IN 保护。待启动、保护状态和对账状态由不同路径构造。断言集合非空且无 null，NOT IN 不得把已保护终态重新接纳。 |
| K33 | [WorkerRegistryMapper](../../batch-orchestrator/src/main/resources/mapper/WorkerRegistryMapper.xml#L18) | F130–F133 | 分句处理 | MAP-03 | F130–132 分别拒绝空 preservedStatuses、expectedStatuses、statuses，F133 空 tenantIds 零命中。心跳保留状态、过期状态、重放能力为专属清单，租户统计先判空。覆盖排空状态保留、旧心跳、能力过滤和空租户查询。 |
| K34 | [WorkflowNodeMapper](../../batch-orchestrator/src/main/resources/mapper/WorkflowNodeMapper.xml#L52) | F134 | 零命中 | MAP-05 | 空 nodeCodes 零命中，保留定义 ID 和 enabled 条件，同步接口注释。原提问的节点批查已有唯一调用方判空。验证没有匹配边时 Mapper 零调用，有匹配边时按定义一次批查并排除禁用节点。 |
| K35 | [WorkflowNodeRunMapper](../../batch-orchestrator/src/main/resources/mapper/WorkflowNodeRunMapper.xml#L199) | F135 | 零命中 | MAP-05 | 空 nodeCodes 零命中，保留运行 ID 和每个前驱的最新记录选择。前驱查询四处均拦空。覆盖实时与冻结图的就绪、级联跳过和原因判定，空前驱不得发 IN 查询。 |
| K36 | [WorkflowRunMapper](../../batch-orchestrator/src/main/resources/mapper/WorkflowRunMapper.xml#L166) | F136–F137、F139–F143 | 分句处理 | MAP-04 | F136 空 activeStatuses 不命中，F137 空 ids 零命中，F139–143 归档、删除和对账拒绝空 ids。验证 F136 原排序与限制、F137 仅返回指定实例租户、F143 两处引用均受保护。F138 保留状态回退并测试迟到写入。 |

### batch-trigger

| 编号 | Mapper | F 编号 | 处置 | 任务 | 修改边界与验收 |
|---|---|---|---|---|---|
| K37 | [ScheduledOccurrenceMapper](../../batch-trigger/src/main/resources/mapper/ScheduledOccurrenceMapper.xml#L142) | F144 | 拒绝 | MAP-05 | 计划写入拒绝空 fires。计划器仅提交满批和非空尾批。验证零触发、整批和末批，不重复插入。 |
| K38 | [TriggerOutboxEventMapper](../../batch-trigger/src/main/resources/mapper/TriggerOutboxEventMapper.xml#L69) | F145–F146 | 拒绝 | MAP-03 | 发布回写拒绝空 ids，计数拒绝空 statuses。发布成功 ID 已判非空，计数状态固定。验证无 ACK 零回写、部分 ACK 精确更新、过期 token 零更新。 |

### batch-worker/dispatch

| 编号 | Mapper | F 编号 | 处置 | 任务 | 修改边界与验收 |
|---|---|---|---|---|---|
| K39 | [DispatchChannelHealthMapper](../../batch-worker/dispatch/src/main/resources/mapper/DispatchChannelHealthMapper.xml#L46) | F147 | 零命中 | MAP-05 | 空 types 零命中，禁止退化为探测全部渠道。仓储已拦截空探针类型。验证空配置不查库，非空配置仅返回启用且到期的目标。 |
| K40 | [FileDispatchMapper](../../batch-worker/dispatch/src/main/resources/mapper/FileDispatchMapper.xml#L368) | F148 | 拒绝 | MAP-03 | 回执认领在写入前拒绝空 ids，保留竞争条件和返回行。轮询器先过滤候选再认领。验证空批零认领、竞争时单次成功、旧实例结果不覆盖新实例。 |

## 3. 已定位的问题与反例

### M01 · 显式空参数进入实例批量查询

[ConsoleQueryController 第 333 行](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/observability/web/ConsoleQueryController.java#L333) → [DefaultConsoleQueryApplicationService 第 681 行](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/application/observability/DefaultConsoleQueryApplicationService.java#L681) → [ConsoleJobQueryService 第 236 行](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/query/ConsoleJobQueryService.java#L236) → [JobInstanceMapper.xml](../../batch-console-api/src/main/resources/mapper/JobInstanceMapper.xml#L350)。[OpenAPI](../api/console-api.openapi.yaml#L3420) 只标 required，未声明最小项数。配对仓 `src/api/instance.ts` 接受字符串数组。

- 证据。用项目 Spring 类路径、相同的 `@RequestParam List<String>` 声明、默认格式化转换器和模拟 Servlet 请求验证。缺参报缺失，显式 `instanceNos=` 得到空列表，空格和逗号可留下空白元素。另用真实 MyBatis XMLMapperBuilder 加载 CommonFragments 和 Console JobInstanceMapper。空列表生成 `instance_no in order by id desc`，两个值生成 `in (?,?)`。未通过真实网关发送请求，也未断言 HTTP 500。
- 建议契约。HTTP 请求至少一个有效实例号，缺参、显式空、全空白、空元素均返回项目标准 400，非法请求不查库。同步设置 OpenAPI 的 minItems、元素约束并重生成前端类型，页面无目标时不发请求。若既有消费者已约定空集合返回空数组，需先核实兼容要求。内部必选集合查询空时返回空结果，不得扩大为全租户查询。
- 验收。覆盖空串、空格、逗号、混合空项、重复值、单值和多个参数，核对租户隔离、排序和重复值语义。合法输入必须保留原有查询结果，不能只检查返回码。补自助补偿单值路径。按请求大小和业务批次确定上限，不凭经验写死。

### M02 · 批次配置失效会去掉 LIMIT

| 调用链 | XML | 缺省值 |
|---|---|---:|
| [PartitionLeaseReclaimScheduler 第 90 行](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/lease/PartitionLeaseReclaimScheduler.java#L90) → selectExpiredLeasesGlobal | [JobPartitionMapper](../../batch-orchestrator/src/main/resources/mapper/JobPartitionMapper.xml#L482) | 500 |
| [DefaultScheduleForwarder 第 201 行](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/engine/DefaultScheduleForwarder.java#L201) → selectPending | [OutboxEventMapper](../../batch-orchestrator/src/main/resources/mapper/OutboxEventMapper.xml#L82) | 100 |
| [DefaultRetryGovernanceService 第 231 行](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultRetryGovernanceService.java#L231) → selectDueNotPaused | [RetryScheduleMapper](../../batch-orchestrator/src/main/resources/mapper/RetryScheduleMapper.xml#L118) | 100 |

三条调用都把配置值送入查询。对应属性为 `batch.partition-lease.reclaim-batch-size`、`batch.outbox.batch-size`、`batch.retry.batch-size`。XML 仅在正数时拼上限。实测 0、−1 去掉 LIMIT，17 保留。SQL 仍有候选条件，风险是把全部符合条件的行读入单轮。未发现默认值触发问题，未验证现场覆盖配置。D1093 同形但未发现业务调用。

先查配置绑定、运行时覆盖和部署模板是否约定 0 表示暂停。若无此约定，非正值应在配置生效前明确拒绝；若约定暂停，则直接停止本轮读取。后台必选上限在最终查询仍应有界，不能用无 LIMIT 表示停用。PG 19 写入超过上限的候选，验证单轮读取不超 N、连续多轮不漏处理，保持原租户、分片、排序、状态和认领条件。验证默认值、负数、零、1 和显式正数。

### M03–M05 · 需要确认的非集合边界

- **M03** · [BizTableSchemaRegistrar 第 64 行](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/infrastructure/BizTableSchemaRegistrar.java#L64) 先读取元数据，后在事务中清空重建。读取异常保留旧快照，但成功返回零表仍会执行 deleteAll。区分合法空库和元数据不可见，核实启动态权限与空库契约。不能直接禁止合法清空，也不能把不可见等价为空库。测试正常替换、零表、权限缺失、读取异常和中途写入失败回滚。与业务表数据删除区分。
- **M04** · [JobMonitoringMapper](../../batch-orchestrator/src/main/resources/mapper/JobMonitoringMapper.xml#L550) 的内层 choose 缺省没有 SELECT，非法组合生成以 AND 开头的 SQL。[JobMonitoringAlertEmissionService 第 116 行](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/JobMonitoringAlertEmissionService.java#L116) 当前由枚举、ID 与取锁结果保护。四类合法告警和两种 NOT_STARTED 来源均应保持；新增入口或扩枚举时应明确拒绝非法组合，不要兜底查询全部告警。
- **M05** · [分片锁查询](../../batch-orchestrator/src/main/resources/mapper/JobPartitionMapper.xml#L121) 若只传 tenantId，会锁定该租户全部分片。另有 [updateInputSnapshot](../../batch-orchestrator/src/main/resources/mapper/JobPartitionMapper.xml#L382) 可缺执行标识，两处先确认消费者和用途，本批不删除。F136 无已知生产调用方，查询参数对象允许活动状态集缺失，无法依赖调用方短路。按 K36 在 Mapper 对完整 IN 谓词加分支，空集合或 null 时使用不命中条件，禁止省略状态过滤。用同租户、同业务日的活跃和终态样本验证空值零命中、合法状态只命中目标。

## 4. 集合语义和优先验证对象

| 用途 | 处置原则 | 验收样本 |
|---|---|---|
| 必选查询范围 | 按 §2 区分零命中与拒绝。禁止仅把 IN 包在 if 里。 | F026、F034–036、F084–085、F134–135、F137。无匹配、禁用节点与原有排序均不变。 |
| 权限和租户范围 | “无权访问”与“管理员全局查询”必须分开。权限集合为空应拒绝或返回零行，不能复用可选过滤。 | D0326–327、D0368–369、D0486–487、D0585/587、D0598/600。普通用户空租户、跨租户、管理员全局、列表与总数一起测。 |
| 可选过滤、NOT IN、OR 扩展 | 保留移除筛选或保留主条件的契约。排除列表的 null 元素会改变 SQL 三值逻辑。不得统一改成 false。 | F001–002、F010–011、F021–022、F027–030、F032–033、F037–038、F060–061、F069–070。独立验证重放模式和血缘主条件。 |
| 写入目标、状态与归属 | 必选目标空时 Mapper 拒绝，合法目标已失效时允许影响零行。预期状态、持有者、代际属于业务前置，不能随空值消失。CASE、NOT IN 和状态回退逐个确认。 | F014、F020、F055–056、F071–076、F128–131、F138、F145、F148。D0429、D0926、D1238、D1363、D1429/1431–1434 回归并发接管后旧写入。 |
| 清理与归档 | 按业务批次保护，空候选不进入复制和删除。保留独立的子集短路、对账及事务回滚。 | F040–044、F078–083、F087–125、F139–143。覆盖空父集、有父无子、对账失败、两租户同码，核对热表、归档表和关联记录。 |
| 批量 VALUES 与逐行参数 | 空批次由调用层返回或拒绝，直调 Mapper 拒绝。逐项校验 null、空白和非法 ID，按实际绑定参数数与生成键回填顺序验证分批。 | F003–004、F019、F046、F063–067、F126、F144。覆盖空、单行、整批与尾批，禁止空 VALUES 或伪造占位记录。 |

**双层回归**。F134 的 [DefaultWorkflowDagService 第 197 行](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/DefaultWorkflowDagService.java#L197) 在空集合时不发 SQL，F147 的 [DispatchChannelHealthRepository 第 28 行](../../batch-worker/dispatch/src/main/java/io/github/pinpols/batch/worker/dispatchs/infrastructure/channel/DispatchChannelHealthRepository.java#L28) 已提前返回。F044 由 [AdminTestDataCleanupRepository 第 165 行](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/admin/AdminTestDataCleanupRepository.java#L165) 拒绝空租户集。F138 空状态触发的是已有状态回退分支。F134、F147 仍需直调零命中，F044 仍需直调拒绝。F138 不纳入强制拒空。`nullable=true` 只能影响迭代处理，不能修复悬空的 IN。全量换成数组 ANY、全局 SQL 拦截器和统一替换空集合均不在本方案内。

## 5. 验证、交付和回退

1. 按台账的模块、接口、XML 语句 ID 找到当前实现，记录基线与现有测试。先用实际 Mapper 配置或 Mapper 接口重现目标行为，再做局部变更。复核时区分直接调用误用与生产链可达。
2. 对 XML 动态分支组合测试缺失值、空字符串、空集合、含 null、重复项、合法单值/多值。对双集合逐一置空。用 Mapper 接口和 PG 19 验证读取行集合、影响行数、租户、锁和事务。每条 F 记录直调结果，确认拒绝与调用方短路路径没有 SQL，用同批次合法任务证明没有过度拦截。禁用生产清理操作。
3. 先跑受影响模块定向测试，再按仓库门禁验证。Console 改契约时跑 OpenAPI 同步及配对前端类型和单测。每批把修复提交、实际命令、失败反例、通过结果和未验证项回填当前待办。不得把本次离线解析标成真实集成通过。
4. 建议把可复现的参数矩阵加入现有 Mapper 测试。仅在能分清合法可选筛选和必选目标、证明误报范围后，再考虑新增静态阻断。若新增，按仓库要求同步规则、技能、本地钩子、CI 与门禁文档。
5. 按任务分批回退。扫描上限异常先恢复已验证的正值或暂停对应任务；写入范围或代际异常先停相关批次并核对受影响行，保留事务和对账证据，再撤回对应改动。禁止用放宽范围、移除状态条件或跳过验收恢复运行。

## 6. 本轮执行与验证记录（2027-01-02）

### 6.1 已落地改动摘要

- **统一守卫底座（`batch-common`）**：新增 `io.github.pinpols.batch.common.mybatis.MapperCollectionGuard`（`requireNonEmpty`、`requireNonEmptyObjects`、`hasNonEmpty`）与 `MapperCollectionGuardTest`（3/3），并在各 Mapper 文件内放置自包含 `<sql>` 集合守卫片段（`requireIds`、`requireStatuses`、`requireTenantIds`、`requireListObjects`、`requireRowsObjects`，`CommonFragments.xml` 保留同名可选片段，避免单文件 XMLMapperBuilder 加载顺序依赖），同文件重复参数继续使用局部 `<sql>` 片段复用（含 `SuccessInstanceArchiveMapper` 34× `requireInstanceIds` / 4× `requirePipelineIds`）。
- **40 个 Mapper / 125 条集合语句全覆盖（`K01–K40`，127 处守卫）**：
  - `batch-console-api`（`K01–K14`，14 个 Mapper / 25 条语句）：19 条拒绝、6 条零命中（`ConsoleK01ToK14CollectionBoundaryXmlTest` 26/26）。
  - `batch-orchestrator`（`K15–K36`，22 个 Mapper / 95 条语句）：`K15–K27` 37 条含 F044 全部 46 处展开与 F075/F076 双集合校验（`OrchestratorK15ToK27CollectionGuardXmlTest` 13/13）；`K28–K36` 58 条含 `SuccessInstanceArchiveMapper` 39 条、保留 F138 回退并完成 K36 F136 零命中（`OrchestratorK28ToK36CollectionGuardMapperXmlTest` 60/60）。
  - `batch-trigger`（`K37–K38`，2 个 Mapper / 3 条语句 F144–F146）：`TriggerMapperCollectionBoundaryXmlTest`（3/3）。
  - `batch-worker/dispatch`（`K39–K40`，2 个 Mapper / 2 条语句 F147–F148）：`DispatchMapperCollectionBoundaryXmlTest`（2/2）。
- **M01–M05 与 MAP-03/06 专项**：
  - **M01**：`ConsoleQueryController` 拦截缺失/空串/空白/逗号/混合空项返回标准 400（零查库），`ConsoleJobQueryService` 规范化去重并空集合短路，同步更新 `docs/api/console-api.openapi.yaml` 与 `docs/api/console-api-protocol.md`。
  - **M02**：`PartitionLeaseProperties`、`OutboxProperties`、`RetryGovernanceProperties` 增 `@Min(1)`，三处调度入口显式拒绝 `<= 0`，三处 XML（含 D1093）固定有界 `LIMIT` 兜底；保留 M05 `selectByQueryForUpdate` 与 `updateInputSnapshot`。
  - **M03**：`BizTableSchemaRegistrar` + `BizTableSchemaRegistryProperties`（`batch.worker.import.schema-registry.allow-empty-snapshot-replace`，默认 `false`，已同步 `docs/runbook/config-governance-registry.yml`）区分 schema 不可见与显式允许空替换，默认零表保留旧快照并打告警（`BizTableSchemaRegistrarTest` 7/7）。
  - **M04**：`JobMonitoringMapper.xml` 收口 6 组有效组合并兜底无表零行查询，`JobMonitoringAlertEmissionService` 入口拒绝非法组合（`JobMonitoringAlertEmissionServiceTest` 11/11 + `JobMonitoringMapperXmlTest` 7/7）。
  - **MAP-03 实证缺口**：修复 `ConsoleUserAccountService` 空租户越权放大（D0326–327）、`BatchEnabledPatchRequest`/`DefaultConsoleJobDefinitionApplicationService` 空/含 null 启停（F020）、`AdminTestDataCleanupRepository` 空/空白租户项（F044）、`PipelineProgressReadService` 空交集短路（F084–085）与 `FileDispatchRepository` 空认领短路（F148）。
  - **MAP-06 回归守卫与静态门禁**：新增 `DynamicSqlParameterBoundaryRegressionTest`（8/8）与 `ConsoleDynamicSqlParameterBoundaryRegressionTest`（3/3）；新增零误报静态门禁 `scripts/ci/check-mybatis-foreach-guard.py`（扫描全仓 202 份生产 Mapper XML 0 违规）与单测 `scripts/ci/tests/test_check_mybatis_foreach_guard.py`（4/4），接入 `pre-commit-checks.sh`、`run-full-regression.sh`、`pr-gate.yml`（`PR_MYBATIS_FOREACH_GUARD`）与 `full-ci-gate.yml`（`FULL_MYBATIS_FOREACH_GUARD`），并同步三层防线文档与 Skill。

### 6.2 实际执行命令与通过结果

1. **全受影响模块编译、Spotless、快速单测、全量 `*MapperXmlTest` / `XMLMapperBuilder` 语义与全部 ArchTest（497/497 通过，0 失败 / 0 错误 / 0 跳过）**：
   - `batch-common`: 3/3 · `batch-test-support`: 3/3 · `batch-trigger`: 10/10 · `batch-orchestrator`: 262/262 · `batch-worker-core`: 17/17 · `batch-worker-import`: 12/12 · `batch-worker-dispatch`: 5/5 · `batch-worker-atomic`: 3/3 · `batch-console-api`: 182/182（含 `ConsoleQueryController` 声明式 `@Validated` 薄控制层收敛与 `ConsoleClusterDiagnosticMapperXmlTest` 补加载 `CommonFragments.xml`）。
2. **CI 静态治理脚本（15/15 全部通过）**：`check-mybatis-foreach-guard.py`（202 Mapper XML 0 违规）+ `test_check_mybatis_foreach_guard.py`（4/4）、`check-config-governance.py`、`check-console-openapi-paths.py`（504 routes）、`check-empty-checks.py`、`check-test-conventions.py`（0 缺口）、`check-java-readability.py`、`check-java-control-flow.py`、`check-java-logging-governance.py`、`check-java-lombok-injection.py`、`check-mybatis-generated-key-columns.py`、`check-no-positional-insert-select-star.py`、`check-sql-config-boundaries.py`、`check-mapof-null-values.py`、`check-java-text-block-style.py`、`check-java-structured-string-concat.py`。

### 6.3 剩余待验证项（不以本轮离线解析替代）

- **CI 真实 PG 19 集成测试（按本轮指令推迟至 CI 执行）**：`OrchestratorScanLimitIntegrationTest`（M02 超上限多轮消费）、`JobInstanceBatchStatusMapperIntegrationTest`（M01 实库回归）、`Map03ConsoleWriteAndScopeGuardTest`、`Map03OrchestratorArchiveAndCasGuardTest`、`PipelineProgressGenerationGuardIntegrationTest`、`FileDispatchGenerationAndEmptyClaimGuardTest` 已全部通过编译、Spotless 与测试约定检查，留由远端 CI PR/Full Gate 在真实 PG 19 容器全量复跑。
- **配对前端 `batch-console` 跟进**：只读核查 `batch-console/src/api/instance.ts:125`（`instanceApi.batchStatus`）当前无生产 UI 调用方（仅单测引用），但未对空数组短路；后端 OpenAPI 合入后需在 `batch-console` 补空数组短路并运行 `npm run gen:api`。
