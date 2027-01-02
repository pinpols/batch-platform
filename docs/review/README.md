# docs/review/

代码深度审查记录(reviewer 视角的快照),区别于 [`../analysis/`](../plans/README.md) 的架构演进。

## 与其他子目录的分工

| 目录 | 视角 | 例子 |
|---|---|---|
| `review/`(本目录) | **代码级 PR / 模块级深度审查**:bug、坏味道、规约违反、改进点列表 | 单次对 SDK 全模块的 deep-review |
| [`../analysis/`](../plans/README.md) | **演进向治理**:当前问题与硬化事项的持续台账 | 待办总表 / hardening backlog |
| [`../audit/`](../audit) | **架构级 audit**:特定时点对单个 bounded context 的结构审视 | console-api-arch-audit-2026-05-23 |

简单判定:
- 单次评 PR / 评模块的实现细节 → `review/`
- 滚动维护问题清单 / 修复计划 → `analysis/`
- 一次性给某模块画架构剖面图 → `audit/`

## 文件清单

| 文件 | 范围 | 一句话 |
|---|---|---|
| [MyBatis 集合与动态条件逐句复核](mapper-parameter-boundaries-2027-01-02.md) | 202 份生产 Mapper XML、148 条集合语句与 314 条动态语句 | MAP-0102 逐句复核台账，记录 M01–M05 反例与 F001–F148 调用链证据 |
| [工作流图规范双仓复核](workflow-topology-2027-01-02.md) | WF-END-0102 本地增量 | 启动查询范围、冻结图恢复、设计器类型与历史 TASK 复制 |
| [后端过度抽取与手写数据结构/造轮子专项审查](over-extraction-and-data-structures-2027-01-02.md) | 主干 #1783，后端模块与 Java SDK | 高基数节流、工作流多终点、审批去重和诊断满容复核，区分行为缺陷与结构候选 |
| [后端十个 PR 复核](pr-1772-1782-2027-01-02.md) | 主干截至 #1782 与集合专项、1.x 简化方案 | 三项局部复现、一项调度恢复风险及定向测试证据 |
| [前后端代码易读性与控制流深度审查](code-readability-control-flow-review-2027-01-02.md) | 双仓 `if/else/switch`、长条件、嵌套调用与重复属性获取 | 定位 25 处高收益局部精修点，划定跨 `await`/跨事务锁/有副作用重读不可合并的四条安全红线 |
| [前后端全面深度审查：设计模式、数据结构、冗余逻辑与过度设计](full-stack-simplification-deep-review-2027-01-02.md) | 后端全模块、505 个 Console 端点与配对前端全量 TS/Vue | 去重盘点可删除死抽象/孤儿组件、可合并样板、可简化缓存与必须保留的核心护栏，配套 1.x 减法方案 |
| [工程设计边界抽查](design-boundaries-2027-01-02.md) | 审批、导入、投递、补偿、进度与交付 | 核对规则归属、重复判断及验证边界 |
| [后端三大专题深度复核报告](backend-three-topics-deep-review-2026-12-30.md) | Skill 治理、基础设施调整、运行时语言与依赖升级 | 基线 `ccf66508d` + PR `#1710` 收口复核：PR/SHA/CI 核实、验证边界、主线 CI 失败与文档漂移清单 |
| [四仓工具链升级复核](four-repo-toolchain-review-2026-12-30.md) | 平台、控制台、工具箱与 DevKit | 主线证据、SDK 编排超时与配对版本反例 |
| [后端全系统深度审查](backend-full-system-deep-review-2026-12-29.md) | 后端全模块、迁移、五语言 SDK、脚本与 CI | 基线 `f40fd2a4c` 三维审查：4 项 P0、9 项 P1、5 项 P2/P3 系统问题，9 项治理缺口（含 `2026-12-31` 软门禁到期预警）与 25+6 规约核查 |
| [Console 登录认证历次复核](../plans/console-auth-development-design-2026-12-26.md#history) | 双仓与 OttoK | 2026-12-26 阶段 A 与三轮因子复核原始证据，当前进度见设计正文 |
| [SIM 批次隔离二次复核](sim-batch-recheck-2026-12-26.md) | 6c/6d | 上轮三项定向通过，6c 等待仍会混批 |
| [Trigger Outbox 与 SIM 修复复核](backend-quality-recheck-2026-12-26.md) | BUG-1226-01 至 04 | Java 两项通过，SIM 仍有三条失败路径 |
| [设计模式与数据结构专项审查](patterns-collections-2027-01-02.md) | SSE、Quartz、进度缓存、导入与扩展点 | 两轮取证，涵盖并发时序、缓存生命周期与批量访问计数 |
| [后端代码与工程质量复核](backend-quality-2026-12-26.md) | Trigger Outbox、SIM 6c/6d | 领取退避、异常载荷、批次隔离与重跑证据 |
| [本地钩子与 CI 按需触发代码复核](ci-on-demand-gates-code-review-2026-12-09.md) | 暂存索引、待推提交、Mapper 与 PR 路由 | 记录快照错读、已有回归失败和选测漏项 |
| [工程流程 Harness 增量代码复核](harness-governance-increment-code-review-2026-12-09.md) | 预检、测试报告对账与四边界守卫 | 记录真实制品路径复现、计划与执行差异及守卫漏检 |
| [分布式批量调度整改代码复核](distributed-batch-remediation-code-review-2026-12-08.md) | Dispatch、容量 SQL、宽 DAG 与迁移 | 核验旧回执串单、统计分母、轮询预算和索引执行计划 |
| [system-design-capacity-code-review-2026-11-10.md](system-design-capacity-code-review-2026-11-10.md) | 系统设计与容量整改代码复核 | 记录历史文件清单例外、部署顺序及静态复核边界 |
| [file-wait-trigger-review-2026-11-09.md](file-wait-trigger-review-2026-11-09.md) | 文件等待、触发与预期 | 对渠道过滤、扫描范围、延迟和预期满足语义的源码核查 |
| [frontend-backend-bug-review-2026-10-27.md](frontend-backend-bug-review-2026-10-27.md#backend-review-record) | 前后端Bug及分层验证汇总 | 原14项风险片段复核、问题/首红/命令、历史运行证据及当前未验边界；合并三份原报告 |
| [backend-bug-review-2026-10-26.md](backend-bug-review-2026-10-26.md) | 后端高风险业务链与部署配置 | 初轮九项及后续逐文件审查证据，当前任务仍未全量完成 |
| `batch-worker-sdk-deep-review-2026-05-31.md` | SDK 三件套(core + starter + testkit) | SDK 全模块代码深度审查,产生改进点列表 |
| `project-deep-review-2026-06-08.md` | 前后端全项目 | 架构/设计/安全/资源/业务/流程/运维/测试全局深度审查快照 |
| `be-test-consistency-2026-05-21.md` | 全仓测试代码 | 测试一致性专项审查 |
| `p1-p2-follow-up-2026-08-06.md` | 历史 P1/P2 | 跟进复核与整改计划 |
| `idea-qodana-sonar-cross-review-2026-08-12.md` | IDEA/Qodana/Sonar | 静态扫描交叉复核快照 |
| `runtime-parameter-tuning-review-2026-09-14.md` | JVM/PG/Redis/Kafka/MinIO | 参数落地状态、已有容量证据和生产压测计划 |
| `console-api-restful-review-2026-09-26.md` | Console API RESTful 风格 | 资源 CRUD / 查询投影 / Command API 的全量风格审查 |
| `random-crypto-id-review-2026-10-01.md` | 随机数 / 加密 / ID 生成 | 服务端加密、请求签名、SDK nonce/idempotency-key 和 Snowflake 引入边界审查 |

历史单次审查快照见 [`../archive/review/`](../archive/review)。

## 维护策略

- 单次审查写完即归档形态,**不滚动维护**;同模块再审 → 新加日期后缀文件,旧的保留对照
- 内容如果转化成"长期改进 backlog",**移到 [`../analysis/hardening-backlog.md`](../plans/hardening-backlog.md) 或对应 sub-doc**,本目录文件标 fold link
- 文件 > 6 个月且内容已全部落地 → 移 `../archive/review/`（已存在）

## 代码与资源专项审查

| 文档 | 职责 |
|---|---|
| [commit-review-2026-06-05-to-2026-06-09.md](commit-review-2026-06-05-to-2026-06-09.md) | 提交审查报告:2026-06-05 ~ 2026-06-09 |
| [singleton-resource-lifecycle-review-2026-10-04.md](singleton-resource-lifecycle-review-2026-10-04.md) | 单例与资源生命周期复核报告（2026-10-04） |

## 补充文件与子目录导航

| 文档 / 目录 | 用途 |
|---|---|
| [batch-worker-sdk-deep-review-2026-05-31.md](batch-worker-sdk-deep-review-2026-05-31.md) | batch-worker-sdk 深度评估 — 2026-05-31 |
| [be-test-consistency-2026-05-21.md](be-test-consistency-2026-05-21.md) | 后端测试统一性诊断报告 — 2026-05-21 |
| [console-api-restful-review-2026-09-26.md](console-api-restful-review-2026-09-26.md) | Console API RESTful 风格审查 |
| [idea-qodana-sonar-cross-review-2026-08-12.md](idea-qodana-sonar-cross-review-2026-08-12.md) | IDEA / Qodana / Sonar 交叉复核报告 |
| [p1-p2-follow-up-2026-08-06.md](p1-p2-follow-up-2026-08-06.md) | P1/P2 跟进复核与整改计划 |
| [project-deep-review-2026-06-08.md](project-deep-review-2026-06-08.md) | 项目全局深度审查报告（2026-06-08） |
| [random-crypto-id-review-2026-10-01.md](random-crypto-id-review-2026-10-01.md) | 随机数、加密算法与 ID 生成审查（2026-10-01） |
| [runtime-parameter-tuning-review-2026-09-14.md](runtime-parameter-tuning-review-2026-09-14.md) | 运行参数调优审查与压测计划（2026-09-14） |

全工程 Bug 续审的文件状态与摘要见[2026-10-26 后端逐文件清单](backend-bug-file-coverage-2026-10-26.csv)；当前仍有待审/待验证项，进度以 待办总表 和文件证据为准。

- [2026-10-26 Console 写路径权限候选处置](backend-console-write-auth-review-2026-10-26.csv)：95 文件初筛、12 候选按实际用途排除，不代表完整 Controller 语义审查。
