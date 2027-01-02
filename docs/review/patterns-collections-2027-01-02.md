# 设计模式与数据结构专项审查（2027-01-02）

后端 `bdc28f01a`，配对控制台 `a07c84b8`。审查 Trigger 执行计时、Orchestrator 进度与补偿、Worker 文件解析和扩展点、Console 订阅和回放、前端运行图。通过 `git log`、`rg`、源码及本地 JDK 25 探针核对。未逐文件审计 SDK、数据库、前端全部页面，未进行集群压测或真实浏览器断线验收。派工见[待办总表](../plans/todo-master.md)。

## 一、局部复现的四项问题

使用仓库外临时 Java 程序，以本地 Maven 依赖和当前源文件编译，直接调用业务类。以下分别给出重建用例的方法。受控时序证明路径存在，不能据此估算线上频率。

### DS-0102-A · P1 · 订阅初始化失败后未释放资源

[ConsoleRealtimeEventHub.subscribe](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/observability/realtime/ConsoleRealtimeEventHub.java#L86) 先登记、递增指标、注册心跳，最后回放。带游标时，[Redis 回放](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/realtime/ConsoleRealtimeReplayStore.java#L83)读失败可抛异常。此时控制器尚未返回 emitter，无法假设容器会触发完成回调。影响共用该 Hub 的流，与旧进度发布器停查是两个问题。

- 复现：真实 ThreadPoolTaskScheduler，容量设为 1，注入抛异常的回放存储。首次订阅失败后观察到订阅数 1、心跳任务 1，下一次无游标订阅收到 `error.realtime.subscription_limit_exceeded`。未连接 Redis 制造真实故障。
- 建议：把登记后的初始化作为一次资源获取过程，异常时复用原有幂等关闭路径，保留原异常。还要处理关闭早于心跳句柄写入的顺序。
- 验收：回放或调度失败后名额、活跃指标和可执行心跳均回到基线，下一次订阅成功。重复关闭只释放一次。

### DS-0102-B · P2 · 订阅上限检查与加入分离

同一方法第 89–100 行先查 `subscriptions.size()`，再单独 `add`。CopyOnWriteArrayList 适合发布时遍历稳定快照，单次操作线程安全并不保证组合操作原子。

- 复现：上限 1，两个线程在读取 emitter 超时时用屏障会合，使二者均已通过容量检查，模拟心跳调度。两个订阅均返回，列表长度 2。
- 建议：短临界区内完成限额判断和登记，心跳、发送、回放留在锁外。与 A 共用释放逻辑，保留无上限配置。
- 验收：仅一方获准，另一方返回原有限流错误，关闭后可补入；不得仅靠更换集合处理。

### DS-0102-C · P2 · 内存回放队列被摘除后仍可写入

仅 `batch.console.realtime.bus=memory` 生效。[append](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/realtime/InMemoryRealtimeReplayStore.java#L51) 取得队列后才加锁，[replay](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/realtime/InMemoryRealtimeReplayStore.java#L76) 可在锁内移除空队列的映射。

- 复现：旧事件到期，探针持有队列监视器，等待追加线程取得引用并阻塞，再由持锁线程重入回放、清空并移除映射。放行追加线程后，映射数 0、脱离映射的队列中有 1 条、按新游标回放未命中。串行对照命中。结果是断线回放可能要求重置，不代表业务数据丢失。
- 建议：同一租户与流的映射创建、追加、过期和摘除按键串行化，锁内只生成快照。另需注意仅访问同一键才触发淘汰，冷键没有主动释放保证；是否增加定期回收取决于实际键数量。
- 验收：过期和追加交错后新游标仍可查，保留事件顺序、容量、租户隔离与过期重置语义。默认 Redis 实现不套用此结论。

### DS-0102-D · P2 · Quartz 计时用作业标识代替单次执行标识

[监听器](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/observability/QuartzMetricsListener.java#L32) 以 JobKey 保存起点。[QuartzLaunchJob](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/infrastructure/QuartzLaunchJob.java#L66) 未声明禁止并发。本地 Quartz 2.5.2 的 JobDetailImpl 根据注解判断是否禁止并发，不能依赖监听器注释中的默认串行假设。

- 复现：两个模拟执行上下文共享 JobKey、执行 ID 不同，依次开始 A、开始 B、结束 A、结束 B。真实 Micrometer SimpleMeterRegistry 记录触发 2 次、计时 1 次。仅证明回调重叠时指标失真，未证明线上存在重复调度。
- 建议：将起点保存在单次执行上下文或以 fireInstanceId 索引，指标仍按原 group 聚合。不要通过限制调度并发来修正统计。
- 验收：交错完成有两个独立耗时样本，否决其中一次不删除另一次起点，正常和异常结束均释放状态。

## 二、设计取舍与性能候选

| 路径 | 当前选择与代价 | 建议与验证 |
|---|---|---|
| 进度聚合 | [进度缓存](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/progress/PipelineStageProgressCache.java#L192) 的同步方法在实例锁内访问 Redis。Redis 缺席或批读返回 null 时，逐流水线遍历本地任务全集，再逐样本扫描认领与阶段。批量上限 100，P 个有认领和阶段的流水线、N 条本地样本需遍历 P×N 个条目。 | 先测健康、慢响应、降级下的锁等待和心跳延迟。瓶颈成立时按本批目标一次分组，并对认领和阶段建立局部索引。保持有效认领、最新尝试顺序与 TTL，不能直接删锁。 |
| 导入尾行 | [分隔格式](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/stage/format/DelimitedFormatParser.java#L68) 和 [定长格式](../../batch-worker/import/src/main/java/io/github/pinpols/batch/worker/imports/stage/format/FixedWidthFormatParser.java#L45) 用 ArrayList 做 FIFO，窗口满后每次 remove(0) 搬移尾行数个引用。 | 大尾行窗口可改用 ArrayDeque。尾行数为 0 或 1 时收益有限。验证空文件、行数小于或等于窗口、表头、输出顺序与逻辑行号。 |
| 补偿分派 | [执行路由](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/governance/DefaultCompensationService.java#L132) 一次建立，适合七类操作；第 456–478 行却为三类追踪目标每次构造函数表再查询一次。 | 轻微过度设计。可用局部 switch 或一次性映射，保留未知类型无追踪的语义，不增加策略类。 |
| 控制台工作流 | 配对仓库 `src/views/monitor/workflowRunNodes.ts:8–92` 导出合并函数与虚拟节点集合，静态搜索未发现生产引用。`WorkflowRunDetail.vue:800–857` 独立维护 START/END 集合。 | 确认入口与动态引用后再移除闲置实现或单独共享虚拟节点判断。不要把全图合并直接接到分页列表。回归筛选、分页与节点选中状态。 |

以上为静态分析或条件建议，未取得端到端性能收益证据。按变更需要复核，不作为本轮阻断项。

## 三、适合保留的模式

[导出格式注册表](../../batch-worker/export/src/main/java/io/github/pinpols/batch/worker/exports/stage/format/ExportFormatStrategyRegistry.java#L27) 启动期构建不可变映射，格式唯一且有多个实现；[内容校验器](../../batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/verifier/ContentVerifierRegistry.java#L53) 允许多项依次匹配，保留有序列表。两者的基数和顺序约束不同，不宜统一成通用注册中心。进度缓存的多索引也承担任务归属和旧心跳清理职责，优化前须先证明替代实现保持这些语义。

## 四、第二轮深查：并发、缓存与批量读取

同日、同基线。下列 E–G 为三项可复现的行为问题，H–J 为三项可量化的成本，不与第一轮 A–D 重复计数。E 涉及的两个故障窗口应分别验收。所有状态以[待办总表](../plans/todo-master.md)为准。

**验证范围。** JDK 25，使用仓库外临时 Java 程序，以本地 Maven 测试类路径编译当前源码。用共享内存替身模拟 Redis Hash 读写、连接故障及线程交错，使用真实缓存类与序列化方法。使用 Spring 任务调度器、受控摘要查询和事件接收器验证刷新时序。用计数列表、模拟 Mapper 记录访问与调用次数。没有真实 Redis 故障注入、生产并发率、数据库耗时、实际页面或吞吐结论。以下输入可重建为仓内回归用例。

### DS-0102-E · P2 · 同一阶段尝试的进度可能回退

[心跳入口](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/service/DefaultWorkerRegistryService.java#L337) 调用 [PipelineStageProgressCache](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/progress/PipelineStageProgressCache.java#L65)。第 131–151 行优先取远端旧样本再在 JVM 中比较行数，第 223–233 行仅当远端读取失败才取本地值。[Redis 写入](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/redis/OrchestratorRedisSupport.java#L153)在缓存故障时允许跳过，Lua 原子写入字段与整键 TTL，没有比较每个字段的旧进度。

固定同一租户、流水线、任务、Worker、认领 ID、LOAD 阶段和 stepRunId，查询时提供相同有效认领与运行阶段，均在 TTL 内。

| 场景 | 受控顺序 | 实际结果 |
|---|---|---|
| 单实例恢复 | 远端 10，故障期间本地推进到 40，恢复后读取，随后收到迟到的 20 | 查询依次为 40、10、20 |
| 双实例竞争 | 远端 10，实例 A 读取后暂停。B 写入 40 并查到 40，A 恢复并写入 20 | B 再查得到 20 |

**边界与验收。** 仅证实实时样本回退，不能据此断言业务漏数或恢复位点被改写。单机需对齐本地与远端有效样本；多实例需在共享写入端保证同一尝试的比较与写入原子。不要对跨尝试、已过期样本或全流水线总数取历史最大值。用真实 Redis/Valkey 重放两组时序，单查、批查保持一致，检查行数、里程碑、最后推进时间及过期行为。换认领或新 stepRunId 后允许从低值重新计数。故障期只在单机存在的最新值，对从未见过它的其他节点不能承诺全局可见。

### DS-0102-F · P2 · 空心跳留下无任务的 Worker 索引

[第 115 行](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/progress/PipelineStageProgressCache.java#L115) 无条件写入 workerTasks，空列表也产生键。第 76–83、329–340 行只从过期任务反查 Worker，纯空索引没有对应任务可触发删除。[Worker 身份配置](../../batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/config/WorkerIdentityProperties.java) 支持实例后缀，因此实例更替会增加不同键。

- 本地缓存模式下，用同一租户的 1,000 个不同 workerCode 上报空列表，测试时钟前进 1 小时，再由已有 Worker 触发清理。只读检查得到 taskStore 为 0，workerTasks 仍为 1,000。该数值是键数，不是内存字节数。
- 建议空集合时取出并移除旧索引，保留旧协议清理；带认领 ID 的有效样本仍按数据库有效性和 TTL 判断。验收覆盖从未有任务、非空转空、旧进程迟到空心跳及 Worker 重建。检查三个索引均能收敛，不能因清空索引误删新认领。
- 另有远端生命周期差异：更新任一字段会续期整个 Hash，读取时过滤过期样本不等于删除旧字段。长跑、持续换尝试时应采集 HLEN 和返回字节数后再决定是否治理，未证实线上无界增长。

### DS-0102-G · P2 · 运维摘要刷新执行期间的变更被合并掉

[事件桥](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/observability/realtime/ConsoleRealtimeEventBridge.java#L38) 在提交后转交刷新。[摘要流](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/observability/realtime/ConsoleOpsSummaryRealtimeStream.java#L129) 用 Future.isDone 判断是否合并，将排队等待和已读取快照但未发布的状态视作相同。

- 真实单线程 ThreadPoolTaskScheduler。首次查询捕获待审批数 1 后用闩锁暂停，将值改为 2，再调用同租户 publishRefresh，放行首次查询。等待 850 ms 后只查询一次，只发出 1，队列为空。额外触发一次才发出 2。影响摘要新鲜度，不改变审批事实。
- 建议分别处理等待期合并与运行期变脏。当前轮结束时若有新事件，确保补刷一次。失败、取消、停机及再次触发不能遗留占位或误删新任务。验证等待期多次触发只读一次，运行期变更无需第三次触发即可送达最终值，租户之间相互独立。
- 同类第 89、140、162 行全部强制刷新，第 165–177 行的 summaryCache 始终写入但没有可复用命中路径。建议核对后删除无效缓存。不要通过开启旧值复用掩盖刷新遗漏。scheduledRefreshes 的容量注释与实际 ConcurrentHashMap 也需对齐。

### DS-0102-H · P2 · 进度聚合的锁范围和列表扫描相互放大

[进度读服务](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/PipelineProgressReadService.java#L50) 先去重、限 100 个流水线 ID，再[批量查询认领和运行阶段](../../batch-orchestrator/src/main/resources/mapper/PipelineProgressClaimMapper.xml#L48)。这里未发现逐流水线查库。成本位于缓存层。

- 写侧每个有效样本各调用一次 getHashField，随后才按流水线分组写入。让一个租户的模拟读取阻塞，另一个租户的空心跳停在同一实例的同步方法入口，线程状态为 BLOCKED。真实数据库事务时延仍需测量。
- 读侧第 192–218、252–298 行在实例锁内批读和聚合。降级时每个有有效认领与阶段的流水线重复遍历本地全集。即使只有一个流水线，每个有效样本仍线性匹配认领和阶段，尝试排序还可能再次查 runSeq。

固定一个流水线、一个 Worker、N 个任务与 N 个有效认领，每任务一条样本，每条一行。写侧计数后将批读降级到本地。下表为实际列表元素访问次数，两个阶段分布均得到 N 行。

| N | 写侧单字段读取调用 | 认领列表访问 | 共用 1 个阶段时阶段列表访问 | N 个独立阶段尝试时阶段列表访问 |
|---:|---:|---:|---:|---:|
| 32 | 32 | 528 | 32 | 528 |
| 128 | 128 | 8,256 | 128 | 8,256 |
| 512 | 512 | 131,328 | 512 | 131,328 |

先解决 E，再评估按本批目标一次分组，以任务、Worker、认领三元组建集合，以阶段尝试标识和阶段码建索引。批量读取与共享写入需保留 E 的正确性保证。验收比较健康、慢响应、降级时同负载的 Redis 命令数、往返、锁等待、心跳和快照 P95，核对租户隔离、缺失认领过滤、最新尝试、排序和聚合结果。不能把访问量比例换算为耗时提升。

### DS-0102-I · P3 · 冻结工作流按邻接关系查询时反复扫描整张图

[级联跳过](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/DefaultWorkflowDagService.java#L412) 使用队列与 visited；[快照](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/service/workflow/WorkflowRunExecutionSnapshot.java#L521) 的 node、outgoing、incoming 仍逐次扫描列表。第 429、439、488 行可能对同一目标重复获取入边。

构造 E 条启用边的链，只测快照方法，每条边查一次源出边、一次目标入边。E 为 32、128、512 时分别访问 2,048、32,768、524,288 个边元素。该探针不执行完整调度，不能外推生产 DAG 耗时。大图热点成立时，按单次冻结图建立节点、入边、出边索引，保留原顺序、重复边、禁用边过滤和冻结版本，不能缓存动态节点状态或改变快照序列化。用链、扇出、菱形汇合和条件边验证跳过集合与原因一致。

### DS-0102-J · P3 · 配置包导出按工作流定义重复请求节点与边

[配置包服务](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/DefaultTenantConfigPackageExcelService.java#L210) 先取定义，再分别投影节点与边。[投影实现](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/infrastructure/config/TenantConfigPackageRowProjections.java#L271) 第 273、306 行逐定义调用 Mapper。输入 100 个不同定义，模拟 Mapper 返回空列表，记录节点查询 100 次、边查询 100 次。没有测量真实 SQL 时间。

大租户导出实测受限时再按租户和定义 ID 分批加载，按原定义顺序组装。保留不同版本、节点 node_order / id、边 id、空定义及平台字段隐藏规则。用真实 PG 计数和 XLSX 往返验证，不扩展到配置写入路径。

### 排除项与复核顺序

[限流桶](../../batch-console-api/src/main/java/io/github/pinpols/batch/console/support/ratelimit/InMemoryRateLimitStore.java#L37) 已在锁内复验映射身份，不能套用第一轮 C 的结论。[配置缓存](../../batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/infrastructure/redis/OrchestratorConfigCacheService.java#L133) 有本地失效代际保护，不能把所有先读后写一概认定为竞态。前端 lineageRelations.ts 的 find/filter 只处理已索引的有限候选，不属于全表嵌套扫描。

保留第一轮 A 的优先级。E、F、H 由同一缓存负责人协调，先保行为再调整索引和锁；G 可独立处理。I、J 只在目标负载证明确有瓶颈后排期。
