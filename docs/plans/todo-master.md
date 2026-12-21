# 前后端当前待办唯一总表

> **唯一入口口径（2026-12-19 收口）**：`file-batch-system`（后端）与 `batch-console`（前端）**全部仍未闭环的事项统一集中在本页**，不再散落在前端 `docs/backlog/`、各期审计报告或旧台账中。
> - **2026-12-21 复核**　前端 main `e765091d8`（#522–528），后端 main `79a05670d`（#1636–1640）。按合入记录、源码、专题报告和验收矩阵整理，未重新执行目标环境验收。
> - **此前已合入**　近期 40-PR 独立复核（#1625）、发布治理 P1（#1626）、大文件分片上传（#1627 / #514）、业务可运营性 O1–O6（#1628 / #1629 / #515 / #516 / #517）、最近 15 次 PR 复核及 AI 诊断 H01–H11 仓内代码与自动化验证均已合入 `main`。
> - **历史归档**：2026-10 至 2026-12-17 的全部已关闭批次、过程日志与旧快照已无损归档至 [`docs/archive/plans/todo-master-history-2026-12-19.md`](../archive/plans/todo-master-history-2026-12-19.md)。
> - **状态口径**：`⏳ 待联验/演练`（代码已合入，缺目标环境或真机/人工验收） · `🔒 外部阻塞`（需 Staging / Ops / DBA / 业务方 / 外部凭据） · `🔧 P3 微调`（低优顺手收口） · `🟡 暂缓` / `❌ 不做`（留档防重复立项）。

---

<a id="后端执行顺序"></a>
<a id="2026-11-03全部开放事项统一索引"></a>

## 一、近期专项（待修复、联合验收、校准与演练）

### 当前执行顺序

**首批 13 项已完成代码整改并合入 `main`，下一步用同一组前后端版本联合验收。** 2026-12-21 更新：前端 #527 收口隐蔽缺陷、验证线索与键盘交互实现，后端 #1640 补齐查询/契约、业务时区窗口与残留修复。前端四轮共 **42 项**，含[隐蔽缺陷及验证线索](#前端隐蔽缺陷复核) 20 项、[日期与编码](#前端日期与编码复核) 16 项、[键盘交互](#前端键盘交互复核) 6 项；当前均无待补实现或契约，全部进入联合验收。

| 阶段 | 责任方 | 执行范围 | 完成条件 |
| --- | --- | --- | --- |
| 1 集中整改 | 前后端开发、产品 | ✅ 已完成：首批 13 项已由前端 #527 与后端 #1640 合入，详见下表去向。 | 11 项实现与契约已合入并附定向验证；K06 已采纳实现；D08 已有真实 PostgreSQL 跨日回归结论。 |
| 2 联合验收 | 前后端开发、测试 | 按原编号核对 42 项，含首批回归和其余 29 项。同期执行[新版诊断与本地回归](#诊断与本地回归安排)、四角色权限及 O1–O6。 | 逐项记录环境、版本、样本、预期与实际结果。按决策暂缓、未执行、环境受限和失败分别记录，不计为通过。 |
| 3 二次整改 | 问题所属端 | 对联合验收失败项按根因归并，关联原编号及复现证据，修复后复跑失败场景和受影响链路。 | 逐项保存修复前后对照，剩余失败保留责任方和下一步。 |
| 4 最终回归 | 开发、测试、运维 | 固定修复后的双仓版本，回归核心业务、诊断、权限、跨租户及异常恢复，更新总表和专题证据。 | 核对原 42 项去向及新增问题。本地通过、目标环境待验、产品暂缓分开，已合入且验收完成的事项按第六节清账。 |

#### 首批 13 项去向

| 原批次 | 编号 | 当前状态与验证入口 |
| --- | --- | --- |
| 先修 4 项 P1 | FE-H02、FE-H04、FE-H07、FE-H11 | ✅ 已合入（前端 #527；FE-H07 另含后端 #1640 服务端过滤），均有定向单测；待联合验收。 |
| 再修 5 项业务与契约 | FE-H13、FE-H16、FE-H18、FE-V01、FE-V02 | ✅ 已合入（前端 #527；FE-V02 后端 #1640 补 OpenAPI `instanceNo` 并重新生成类型）；待联合验收。 |
| 键盘交互 2 项 | FE-K04、FE-K05 | ✅ 已合入（前端 #527），定向单测通过；待实页与真实输入法验收。 |
| 产品决策 1 项 | FE-K06 | ✅ 已采纳并实现（前端 #527）：`keyboardActions` 统一动作声明、主题/语言命令面板入口与 Alt+T/L、单字符键及长按 Alt 偏好；待实页验收。 |
| 先验证 1 项 | FE-D08 | ✅ 后端 #1640 已将 Dashboard 日趋势/状态聚合/SLA/周期对比改为平台业务时区显式起止业务日并通过真实 PostgreSQL 跨日回归；前端趋势补日已落地；待实际跨日会话与图表/总数联验。 |

**目标环境另行排期。** 可同步预约 OPS-20261219-01 集群复核和 AI-REL-03 至少 15 分钟故障对照，保留拓扑、SLO、告警与回退证据。首页图表范围另由产品决定。Staging、Workflow 剩余 12 项、Worker 恢复、数据库割接与灾备见第二节，容量 A/B、OIDC、托管云与发布证明见第三节。

2026-12-21 本地自动化与补充验收证据：前端 `npm run test:unit` 510 文件 / 2862 项通过，`typecheck`、`lint:check`、`check:i18n`、`gen:api:check`、`verify:governance`、`build`、`size` 通过；E2E smoke/导航 74/74 与 keyboard-flow/console-navigation 8/8 通过（测试漂移由前端 #531 修复）；文档站死链 1722→0、本地 Nginx 四角色/未登录矩阵通过（前端 #530）；后端 `QuotaResetPolicyTest`、`ConsoleDashboardQueryServiceTest`、`ConsoleOpsQueryServiceTest`、`DocsAccessPolicyTest`、`ConsoleAiKnowledgeBaseTest` 定向通过。补充：后端 `#1642` 修复 E2E 清理端点外键 500 并真机验证清理成功；前端 `#532` 修复全页面零告警巡检的 19 项 Vue 属性透传告警，复跑 34/34 通过；24 个复核关联测试文件 222 项通过；FE-D01–D05/D10/D14/D16、FE-H01/H03–H07/H13/H14、FE-K01/K03/K06 与 FE-V02 已在本机真实 PG/API/Chromium 下逐项留证，仍余 D06–D09/D11–D13/D15、H02/H08–H12/H15–H18、K02/K04/K05 待继续实页验收。详见 [本地验收记录](../verifications/local-frontend-docs-and-e2e-acceptance-2026-12-21.md)。以上不替代真实设备、外部 Provider、目标环境与人工签收。

<a id="业务可运营性专项"></a>

### 1.1 业务可运营性专项（双仓）

来源：[2026-12-19 审查报告](../audit/business-operability-review-2026-12-19.md)。后端 `#1628`/`#1629` 与前端 `#515`/`#516`/`#517` 已合入 `main`，剩余真库/页面联验与排空演练：

| 编号 | 端 | 优先级 | 当前状态 | 已合入代码与剩余关闭条件 |
|---|---|---|---|---|
| **OPS-20261219-01** | 双仓 | P0 | ✅ 本机真实 PG + Chromium 已联验（留目标集群复核） | 代码已合入（后端 `#1628`/`#1629` + 本轮修复 `BatchDayMapper.xml` 缺失 `wnr.tenant_id` 生产 SQL 缺陷，前端 `#516`/`#517`）；`ConsoleOpsSummaryOperabilityIntegrationTest`（真实 PG 17）与 `e2e/operability-o2-o6-cards.spec.ts`（`ROLE_TENANT_USER`/`ROLE_AUDITOR` 双角色 Chromium）均已通过，证据见 [2026-12-19 联验报告](../verifications/operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md)。剩余仅目标集群拓扑上线前复核。 |
| **OPS-20261219-02** | 双仓 | P1 | ✅ 本机真实 PG + 结算/A20 已联验（留目标集群复核） | 代码已合入；真实 PG 17 验证 O3 四样本告警隔离、O4 `result_version`（`EFFECTIVE`/`PENDING`/`SUPERSEDED`/无版本）精确聚合，`DispatchReceiptPollIntegrationTest`（3/3）与 `BatchDaySettleSchedulerTest` + `BatchDayFenceLockModeIntegrationTest`（22/22）全部通过，证据见 [2026-12-19 联验报告](../verifications/operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md)。剩余仅目标集群跨日上线前复核。 |
| **OPS-20261219-03** | 双仓 | P1 | ✅ 本机五组校准与双角色联验已通过（留目标拓扑与真人跨班演练） | O5 五组场景排空估算公式零偏差校准通过、前端依据标注已验；O6 确定性恢复指引与只读权限边界已验（见 [2026-12-19 联验报告](../verifications/operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md)）。剩余目标集群排空误差校准与真人跨班交接演练留档。 |

<a id="诊断-harness-交付顺序"></a>

### 1.2 Console AI 诊断、成本与前端降级（双仓）

来源：[AI 诊断 Harness 方案](console-ai-diagnostic-harness-2026-12-12.md) · [2026-12-16 真实模型评测](../verifications/console-ai-live-provider-eval-2026-12-16.md) · [前端 AI/用量/降级台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/ai-and-usage-statistics-todo-2026-09-29.md)。H01–H11 与安全矩阵 `AI-SEC-01`–`11`、`AI-RAG-01`、`AI-REL-01`–`02` 均已仓内落地并通过本机真实模型 60 例黄金集复测（14/14 校验通过，P95 5.16s）；生产维持 `ranking-enabled=false`，剩余上线前签审与外部验收：

| 编号 | 端 | 优先级 | 当前状态 | 剩余关闭条件 |
|---|---|---|---|---|
| **AI-REL-03** | 后端 | P0 | ✅ 本机故障注入对照与回退演练已过（🔒 目标压测环境 15 分钟长稳复核） | 本机已完成并发超时/503 故障注入与紧急回退对照（`ConsoleAiDiagnosisFaultIsolationTest` 6/6，40 并发事实卡 100% 一致且 P95 < 2s、回退后 `MODEL_RANKED=0`，见 [2026-12-19 联验报告](../verifications/operability-and-ai-fault-isolation-local-acceptance-2026-12-19.md)）；剩余在目标压测环境按 [runbook §6.1](../runbook/console-ai-diagnosis-harness.md) 执行 ≥15 分钟全链路 SLO 对照。 |
| **AI-H04** | 双仓 | P1 | ⏳ 待人工盲评 | 以真实脱敏值班工单完成人工盲评，决定是否放行 `ranking-enabled=true` 受控试点。 |
| **AI-RAG-02** | 后端 | P1 | 🔒 外部阻塞 | 纯文本与带工具调用轮次本地均已校准落入 `0.7..1.3`；剩余上线后与外部模型供应商真实账单最终对账。 |
| **AI-SEC-12** | 后端 | P1 | 🔒 外部阻塞 | 安全/法务/运维按 [runbook §6.2](../runbook/console-ai-diagnosis-harness.md) 签署供应商零留存、区域合规、出口白名单与密钥轮换清单。 |
| **FE-AI-2 / 3 / 4** | 前端 | P1 | 🔒 环境验收 | iOS Safari / Android Chrome 真机物理软键盘复核；真实外部 Provider 并发与线上主动 429 限流/超时抽验。 |
| **FE-USAGE-4 / FE-DEGRADE-2** | 双仓 | P1 | 🔒 环境验收 | 生产业务租户切换与 `console_usage_daily` 真实用量/版本维度对账；真机移动端及其他下游服务恢复验收。 |

### 诊断与本地回归安排

以下均为**第二阶段联合验收**的场景，第一阶段完成后执行。前端 #521、#524 的诊断与前端 #525、后端 #1637 的知识权限共用同一组运行版本。沿用 FE、OPS 和 AI 编号，不重复计数。

| 场景 | 验收范围 | 验收条件 |
| --- | --- | --- |
| 只读诊断 | 固定运行版本、角色与租户，选正常、失败、缺数据三组样本。先查运维诊断、Kafka Lag、Outbox、Worker、Trace，再从告警进入作业实例、工作流与恢复指引。 | 同一实例的租户、业务日、Trace 与证据一致。查询失败不能显示零积压。无在线 Worker 时区分有无在跑任务。核对知识引用、只读提示和恢复建议，不触发补救操作。 |
| 整改复验 | 对第一阶段已实施项做跨页面回归。用延迟响应、切租户、撤权、刚建连即断开及旧票据 403 复测诊断上下文。 | 旧目标不可提交，旧响应不覆盖新证据，重试有上限，跨页命中可达，弹层与表格不串操作。 |
| AI 与降级 | 核对作业、工作流、容量、服务端诊断卡和消化风险 AI 解读，联验 O5、O6 与 FE-D06。模拟关闭模型、超时、429、503，再恢复。 | 比对积压量、预计消化时间、截止余量与估算依据。失败仍显示可用事实和恢复指引，区分模型建议与事实，跨日时间正确，过期结果不回填。 |
| 隔离联验 | 核对 V401 迁移和测试租户，使用前端 `e2e/ai-live-diagnosis-h08-h11.spec.ts` 验配置差异、日报交接、反馈与审计。分别用平台管理员、平台审计员、租户管理员、租户用户核对知识检索及原文。 | 对照页面、API、快照编号、数据库及审计汇总，核对估算费用口径。只写独占样本，清理后回读。Outbox 清理、重发布及真实恢复另行安排，不随页面冒烟执行。 |
| 业务与交互 | 覆盖 O1–O6、真实 PostgreSQL 与 Excel、日期编码、缓存、审批、移动端、键盘和断网恢复。 | 核对页面对象、请求目标、后端处理、持久化与审计。对照业务日、时区及租户，保留样本和结果。 |

目标环境的真实模型账单、盲评、合规签署、Nginx 四角色、真机和 AI-REL-03 长稳按原条目独立签收。

### 文档站权限与分组复核（2026-12-21）

前端 #525、后端 #1637 已合入。前端 `docs/engineering/unified-documentation-site.md` 记录路径和权限。原入口重复拼接 /docs、分卷跳转及内部链接误判已修复。此前双产物构建、隔离检查和静态服务 10 项测试通过，Chromium 验证旧入口、指南到内部站、架构图、AI 指南与运维手册、分卷锚点及翻页。

- P1 本机 Nginx 四角色/未登录已联验（留目标环境复核）。使用真实 Nginx `auth_request` + 本机后端 + 最新双产物核对：未登录 `/docs/` 与 `/docs/internal/` 401；平台管理员/审计员公开指南与内部站页面、`internal-nav.json`、资源均 200，浏览器显示 8 分组平台入口；租户管理员/租户用户公开指南 200，内部站页面、资源与 `internal-nav.json` 均 403，浏览器不显示平台入口。另核对 AI 知识原文：平台两角色 200；租户两角色在 AI 未授权时先返回 403（授权后受分类过滤返回 404 的路径由 `ConsoleAiKnowledgeBaseTest` 与服务层覆盖）。本地 Vite 不校验身份，目标环境仍需复验代理 Cookie、导航清单与检索结果。
- P2 本地已修（前端 #530，待合入）：内部站构建将指向仓库源码、脚本、e2e 或 `.docsignore` 排除资料的相对链接改写为 GitHub blob/tree 链接，已发布文档与静态资源保留站内链接；内部站 `dead-link` 标记由 1,722 降至 0，公开站保持 0，双产物体积与隔离门禁通过，文档测试 22 项通过。
- P2 已合入[分组与权限方案](docs-role-nav-grouping-plan-2026-12-21.md)。平台入口按授权结果显示，侧栏补齐角色矩阵与运维工具，AI 使用说明与内部技术、运维资料分开发布；本机真实后端浏览器已验证平台/租户入口可见性，目标环境导航与知识访问待复核。

### 前端隐蔽缺陷复核

来源为 [2026-12-20 两轮复核报告](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-20-hidden-bug-review.md)。编号 FE-H01–07 对应首轮第 1–7 项，FE-H08–18 对应第二轮 H08–H18。前端 #523 已合入主体改动；后续前端 #527 与后端 #1640 已补齐全部剩余实现与契约缺口，FE-H07、FE-V02 的双仓配合已落地。2026-12-21 复核：20 项均有实现与定向单测，全部进入待验收。函数级复现与验证边界见上文链接报告末节。原报告保留当时复核快照、代码位置与验证限制。

| 编号 | 优先级 | 状态 | 问题与验收条件 |
| --- | --- | --- | --- |
| FE-H01 | P1 | ✅ 本机浏览器已验（留切账号真机复核） | 未切换文件名与租户一致；下载中 ta→tx 取消旧下载并提示，`downloads=[]`；账号切换共用同一 authSession 守卫，留真实多账号复核。 |
| FE-H02 | P1 | 已合入（待验收） | 前端 #527 已在筛选/租户切换时清空旧行、禁用旧操作，并在批量确认前后重验作用域与目标；定向测试覆盖 CRITICAL→ERROR 与批量确认期间切租户零提交。待实页验证列表、计数与操作目标一致。 |
| FE-H03 | P1 | ✅ 本机浏览器已验 | 路由夹具覆盖 15/16 条游标、16 条无游标页码、0 空态、31 条三页与加载更多失败重试，逐条唯一无缺重。 |
| FE-H04 | P1 | ✅ 本机浏览器已验 | 逆序返回后保持新结果（1 行），无错误态/残留 loading/pageerror；旧请求自身仍保留一次错误 toast。 |
| FE-H05 | P2 | ✅ 本机浏览器已验 | 状态筛选为空 → 空态重置：清空条件、回第 1 页、仅 1 次查询并恢复列表。 |
| FE-H06 | P2 | ✅ 本机浏览器已验（账号页；其余页留验） | 账号刷新 500 仅显示失败 toast，无 pageerror。 |
| FE-H07 | P1 | ✅ 真实 PG + API 已验（留实页复核） | 125 条真实 PG 死信：来源/关键字/trace total=125、第 7 页 5 条、sourceId=1、NEW=62、SUCCESS=0；重试字段下推与 total 由 `RetriesTab.test.ts` 覆盖。 |
| FE-H08 | P1 | 待验收 | 移动审批从确认起互斥，批量通过 A、B 期间不能单笔拒绝 A。切筛选、切租户及失败后按钮恢复，旧请求不能释放新锁。 |
| FE-H09 | P1 | 待验收 | 移动批量确认后重验账号、租户版本、权限、写冻结、申请人及待审批编号。撤权或 A、B 被 C 替换时取消并提示重选，不提交旧目标或自动改投 C。 |
| FE-H10 | P1 | 待验收 | 日历与窗口快捷创建在校验前互斥，按钮、回车及表单重复提交只发一次。提交 AAA 后禁止改成 BBB，成功按实际提交结果回填，覆盖失败、关闭重开。 |
| FE-H11 | P1 | 已合入（待验收） | 前端 #527 已改为连接稳定 10 秒后才清零重试计数、等 open/ready 再标记实时，并在重连成功后补拉当前范围；定向测试覆盖刚 open 即断开与稳定期内收到事件。待逐页断网复验 7 页 8 处订阅。 |
| FE-H12 | P2 | 待验收 | 快捷创建成功后立即更新写入租户的日历或窗口缓存，5 分钟内当前表单、重新进入、批次日页及工作流节点均能选到新项，其他租户不受影响。 |
| FE-H13 | P2 | ✅ 本机浏览器已验 | 双击通过与确认仅 1 次 approve POST，成功 toast 保留并触发列表刷新（4 次请求）。 |
| FE-H14 | P2 | ✅ 本机浏览器已验 | 120 条/4 页加载后触发可见性轮询：120 唯一、101–120 存在、轮询并行页 1–4、scrollTop 31611→31611 保持。 |
| FE-H15 | P2 | 待验收 | 审批两项徽章按租户版本清空及回写。B 显示 2 后 A 迟到的 47 不覆盖，审批完成后同步刷新。 |
| FE-H16 | P2 | 已合入（待验收） | 前端 #527 已在路由筛选变化或重新激活时关闭详情抽屉、清选择并统一走带错误处理的导航加载；定向测试覆盖普通列表→我的申请→返回与翻页保留 `requester=me`、`status=PENDING`。待浏览器堆叠效果复验。 |
| FE-H17 | P2 | 待验收 | 监听权限就绪、角色和开关，撤权或禁用即关流、取消待执行刷新、清除实时标记，恢复权限后重新取数，核对顶栏状态。 |
| FE-H18 | P2 | 已合入（待验收） | 前端 #527 已在处理票据异常前校验连接代次，旧租户迟到 403 不污染新租户状态；切租户/重新启用会重置重试次数与提示。定向测试覆盖独立重试机会；待真实断网与跨租户验收。 |
| FE-V01 | 待定 | 已合入（待验收） | 前端 #527 已将租户作用域传入 `runLoadRetry`，旧租户失败不再覆盖新租户错误状态；导出趋势回写守卫保留。待真实验收。 |
| FE-V02 | 待定 | ✅ 真实实例精确搜索已验 | 第 2 页真实实例号精确查询 total=1 命中；前 4 位部分输入 total=0 不命中。 |

验收分层记录组件回归、真实浏览器与服务端证据。补测真实下载、大数据量、跨标签切账号、移动确认期间刷新、物理键盘提交、断网重连。审批和建档须对照界面目标、实际请求、服务端裁决与持久化结果，模拟调用次数不能证明越权或重复落库。

### 前端日期与编码复核

[2026-12-20 复核与整改记录](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-20-datetime-code-review.md)覆盖前端及配对后端。下列优先级沿用原报告，编码展示和枚举译名分开验收。前端 #523、后端 #1636 与 #1640 已合入（#1640 补齐 Dashboard 业务时区窗口），跨时区与导出结果仍需联验。原报告的定向测试不能替代真实数据库、浏览器及 Excel 联验。

| 编号 | 优先级 | 状态 | 问题与验收条件 |
| --- | --- | --- | --- |
| FE-D01 | P1 | ✅ 本机真实 PG + API/Excel 已验 | 4 边界样本：列表与 Excel 均含零点/中午/末微秒 3 条，排除次日零点。 |
| FE-D02 | P1 | ✅ 本机 UTC 浏览器已验 | 2026-12-19T16:30Z 下今天 20、昨天 19、近 7 天 14..20，请求参数一致。 |
| FE-D03 | P1 | ✅ 本机真实 PG + 导出已验 | 文件审计与操作审计 Excel 均含 `.500` 与 `.999999`，排除次日零点；非法日期阻断由单测覆盖。 |
| FE-D04 | P1 | ✅ 本机浏览器已验 | `abc_1` 自动 jobCode/切文件名 fileName；128 位 jobCode、129 位 fileName；trace-123 traceId，请求参数逐项一致。 |
| FE-D05 | P1 | ✅ 本机浏览器已验（移动作业；工作流留验） | `#9007199254740993` 详情请求精确为 `/instances/9007199254740993`，无精度丢失。 |
| FE-D06 | P2 | 待验收 | 四张 AI 诊断卡、消息时间及会话分组按同一展示时区跨日。用 FE-D02 样本验证上海显示 20 日 00:30 且分组一致。 |
| FE-D07 | P2 | 待验收 | 重试时间线在 UTC 设备按上海输入 10:00，延迟 60 秒显示 10:01。时区换算工具默认钟表、所选来源及换算结果一致。 |
| FE-D08 | P2 | 已合入（待验收） | 导出中心七日趋势已调整补日与 SQL 天数；后端 #1640 已将 Dashboard 日趋势、状态聚合、SLA、近期计数与周期对比改为平台业务时区显式起止业务日，Mapper 使用业务时区分组日期并移除 `current_date`，真实 PostgreSQL 会话时区切 UTC 的跨日回归已通过；待实际跨日会话与图表/总数联验。 |
| FE-D09 | P2 | 待验收 | 作业包恢复、租户配置复制及草稿恢复统一日期或时分格式，切换展示时区后与共享格式函数结果一致。 |
| FE-D10 | P2 | ✅ 本机浏览器已验（实例列表；导出/运维面板单测） | 500ms 实际单元格显示 `500ms`；共享格式函数与其余页面由定向单测覆盖。 |
| FE-D11 | P2 | 待验收 | 通用校验、作业创建与编辑、文件模板、日历及窗口复用编码规则。验证字母起始、128/129 位和依赖作业编码特例 64/65 位。 |
| FE-D12 | P2 | 待验收 | 作业定义、补跑审批与调度队列长编码需完整可读，按权限核对导航与复制。队列单元格关闭内联复制，操作列另有 CopyButton，验证复制结果为完整编码。 |
| FE-D13 | P2 | 待验收 | 重试和死信状态按枚举元数据展示，核对中英文译名、缺失元数据和未知值回退原码。 |
| FE-D14 | P2 | ✅ 实测响应头 + 解析单测已验 | 实测报表/配置包均返回 ASCII `filename` 且共用 `download.ts`；filename*/换序/空格/非法转义由 `download.test.ts` 覆盖。 |
| FE-D15 | P2 | 待联验 | 文件模板来源和目标字符集复用 UTF-8 默认值。验证实际上传、转码及 Excel 内容，分别检查 AI 附件严格解码与工具 BOM、UTF-16 识别。源码扫描未发现乱码。 |
| FE-D16 | 未定级 | ✅ check:i18n + 中英文页面已验 | 无 raw key；zh/en 工具提示含运维诊断/Worker 管理/触发器；我的 Worker 受限分支由翻译键与单测覆盖。 |

### 前端键盘交互复核

[2026-12-20 桌面键盘复核](https://github.com/pinpols/batch-console/blob/main/docs/audits/ui-ux/keyboard-review-2026-12-20.md)记录初始风险，[快捷键规范](https://github.com/pinpols/batch-console/blob/main/docs/engineering/keyboard-shortcuts.md)记录后续实现。前端 #522 已合入基础保护，前端 #527 已统一快捷键分派并实现 K04–K06；需用业务页、真实输入法、读屏与不同浏览器验收，模拟点击未证明重复写入。

| 编号 | 优先级 | 状态 | 问题与验收条件 |
| --- | --- | --- | --- |
| FE-K01 | P1 | ✅ 本机浏览器已验 | 租户搜索 Esc→↓→Enter 后租户保持 system，无租户写请求、无弹窗/抽屉。 |
| FE-K02 | P1 | 待验收 | 已限定显式 data-shortcut-submit，拦截确认框、下拉和长按重复。仍按 DOM 顺序取最后一个可见弹层，验证堆叠顺序不同时仅最上层响应。批量开户连续 Ctrl/⌘+Enter 只出现一次确认，取消零写入。 |
| FE-K03 | P1 | ✅ CDP 真实浏览器 IME 已验 | 组合输入期间按 ↓/Enter 面板保持且 URL 不变；取消组合后独立 Enter 正常跳转一次。 |
| FE-K04 | P2 | 已合入（待验收） | 前端 #527 已让表格巡航按焦点/活动表绑定同容器分页器并使用稳定行 ID 跟踪活动行，多表不再跨表回退，排序与行消失后继续原业务行，详情抽屉关闭归还触发行；定向单测覆盖双表、排序、行消失、行分页与焦点归还，待实页验收。 |
| FE-K05 | P2 | 已合入（待验收） | 前端 #527 已让全局快捷键跳过已消费事件与长按重复，工作流设计器快捷键统一注册到全局分派，弹层/抽屉打开时画布静默，`Esc` 逐层退出（面板→检查器→专注模式）；定向单测覆盖阻断、已消费事件、长按与逐层退出，待实页与真实输入法验收。 |
| FE-K06 | P3 | ✅ 本机浏览器已验 | 命令面板展示并执行主题/语言动作，语言持久化 en-US；单字符偏好持久化 0；`Alt+T` 切换暗色主题类。 |

---

## 二、发布前目标环境（Staging / Ops / DBA / 产品）联合验收

下一阶段联合签收沿用 `G01`–`G09` 与 [32 个场景组清单](full-scenario-acceptance-plan-2026-12-04.md)，总闸门见 [前后端联合上线验收清单](../runbook/go-live-readiness.md) 与 [前端上线准入清单](https://github.com/pinpols/batch-console/blob/main/docs/runbook/go-live-readiness-checklist.md)。

| 顺序 | 责任方 | 主题 | 当前状态 | 剩余关闭条件与权威原文 |
|---|---|---|---|---|
| **1** | 运维 · 双仓 | **Staging 接入与联合发布基线** | 🔒 外部阻塞 | 确认目标主机、配置与 GitHub Environment，固定配对前后端 SHA、不可变镜像 digest 与 release manifest，验收首个稳定回滚基线与故障阻断。见 [后端 Compose CD](../runbook/compose-cd-roadmap.md#8-待办) · [前端 Compose CD](https://github.com/pinpols/batch-console/blob/main/docs/runbook/compose-cd-roadmap.md#目标环境待验收)。<a id="platform-evolution"></a>GitOps 接入状态归 `PLAT-GITOPS-1`（[GitOps 接入指南](../runbook/gitops-onboarding.md)）。 |
| **2** | 平台与应用 · 双仓 | **目标环境核心业务与 Workflow 验收** | 🔒 外部阻塞 | Workflow R01–R36 已验 24/36，剩余 12 项（EX-01/03/04 目标拓扑、容量、部署后观察）；三租户覆盖包 staging 执行；Workflow 活跃上限 W3 滚动发布；共享 Worker 回退三态验证；配置失效混版与跨账号旧标签/OIDC 验收。见 [staging 手册](../runbook/go-live-staging-execution.md) · [Workflow 矩阵](workflow-daily-integration-acceptance-matrix-2026-10-14.md) · [三租户覆盖包](tenant-coverage-packages-2026-11-03.md#harness-固化) · [活跃上限 W3](workflow-active-run-limit-console-plan-2026-11-28.md#3-交付与验收)。 |
| **3** | Worker 与运维 · 后端 | **Worker 恢复、可观测性与集群运维** | 🔒 外部阻塞 | 第 3 批恢复合同（真实 S3/云存储、多实例扫描、失租与断点恢复、外部接收端幂等与原请求身份）；集群 `WK-up-1/2/3`（真实 Pod drain / 驱逐接管 / force-offline）；<a id="事件与可用性监控目标环境验收2026-10-26"></a>`OBS-ENV-01–06`（Prometheus / OTLP / Alertmanager 真实收件与解除）；`RES-2/3/5/6`（多副本连接池预算与 Redis 故障回源告警）；取证包双 Pod 共享卷下载与混版发布器退出顺序。见 [Worker 恢复矩阵](worker-design-remediation-plan-2026-11-22.md#第-3-批恢复合同) · [架构整改状态](backend-architecture-remediation-2026-11-22.md#实施状态2026-11-22) · [容量治理](../runbook/production-capacity-governance.md)。 |
| **4** | DBA 与运维 · 后端 | **数据库迁移、受限角色割接与灾备演练** | 🔒 外部阻塞 | 目标库 V394 孤儿预检与 V396 大表锁等待演练；受限业务角色（Worker / Console / Trigger / Orchestrator）与 Flyway owner 分账号切换；PG 分区 owner 定时预建调度；ShedLock JDBC 切换演练（`V7-TEST-3`）；多节点 PG/Kafka/Redis HA 与真实 PITR 恢复（留存数据对账、RPO/RTO）。见 [数据库总方案](database-integrity-index-partition-remediation-2026-10-18.md) · [引用专项](database-reference-integrity-remediation-2026-10-18.md) · [高可用就绪](../runbook/ha-readiness.md)。 |
| **5** | 产品与前端 · 双仓 | **前端界面、交互、移动端与批量开户验收** | ⏳ 本机桌面与批量开户已验（留真机与目标环境） | <a id="前端-todo"></a><a id="批量账号开户bulk-user-provisioning"></a>① 桌面端时刻表重设计、列表空态、表单抽屉、诊断面板与 `JetBrains Mono` 字体 **2026-12-20 已本机实页复核通过**（首页图表化决策待产品最终拍板）；② 移动端 `MUI-01`–`08` 真机复验；③ 桌面导航与筛选（前端 `#438`）及产品 IA 整改（`#394`/`#411`）目标环境发布验收；④ 批量账号开户（`bulk-user-provisioning`）**2026-12-20 已完成本机真实 PG+Redis 并发（1×200+1×409）、过期预览（404）、一次性初始密码（`argon2id`）与审计检索验收**（`ConsoleUserBatchProvisioningIntegrationTest` 3/3 + `e2e/user-batch-provisioning.spec.ts` 通过），剩余目标环境复核。原文细则见 [界面验收台账](https://github.com/pinpols/batch-console/blob/main/docs/backlog/frontend-ui-acceptance-2026-11-02.md) · [批量开户验收](https://github.com/pinpols/batch-console/blob/main/docs/backlog/bulk-user-provisioning.md) · [IA 整改方案](https://github.com/pinpols/batch-console/blob/main/docs/engineering/product-ia-remediation-plan-2026-11-06.md#进度)。 |

---

<a id="worker-生命周期与压测门禁2026-11-18"></a>
<a id="结构瓶颈需业务或容量决策"></a>

## 三、隔离环境容量 A/B 与外部系统按需接入

| 编号 / 主题 | 端 | 当前状态 | 下一步与触发条件 |
|---|---|---|---|
| **BF-20261120-01 / BF-20261122-01..03** · Workflow Launch 容量 A/B | 后端 | ⏳ 待同拓扑复测 | 2026-12-18 宿主 JAR P0/P1/P2 批次 1 已落地 `bizDate` 分区裁剪与重复键扫描降频（1,500 请求速率 12.66→17.21/s、根 launch 498.2→331.8 ms，见[实测报告](../verifications/launch-capacity-p0-p1-p2-2026-12-18.md)）。**下一步**：在 Docker `benchmark.yml` 固定 12 分区 / 6 consumer / 基数 100 同拓扑及目标多宿主环境复测，核对绑定写次数、p95 与 10 万级排空斜率；同时承接 `PERF-20261118` 容量观察。 |
| **OIDC 企业单点登录** | 双仓 | 🔒 随启用范围 | 本地账号绑定已完成；真实企业 IdP 回跳、账号映射与生产启用见 [OIDC 方案](console-oidc-sso-integration-plan-2026-10-09.md) 与 [前端能力矩阵 G08](https://github.com/pinpols/batch-console/blob/main/docs/engineering/backend-capability-alignment-plan-2026-10-25.md#关闭矩阵)。 |
| **托管云基础设施切换（C6）** | 后端 | 🔒 随启用范围 | 端口收敛 B0–B3 与 C1–C5（S3/Kafka SASL-TLS/Redis 驱逐自检/PG 分区 owner 脚本）已落地；上托管云前按 [端口收敛方案 §12](infra-client-port-consolidation-2026-12-12.md#12-切换前检查清单) 完成目标环境验证（C4 Redis Cluster Bucket4j 仅在启用 Cluster 时实施）。 |
| **IPv6 Staging 与 SDK SLSA 证明** | 后端 | 🔒 随发布接入 | IPv6 见 [IPv6 渐进路线](ipv6-happy-eyeballs-rollout-2026-09-24.md)；npm 已启用 provenance，统一 GitHub SLSA 证明随正式 SDK 发布接入（[SDK 发布手册](../runbook/sdk-release.md#sdk-制品来源证明)）。 |

---

## 四、低优先级微调（P3）

> ✅ **2026-12-19 该批次已清零，新增键盘偏好见 [FE-K06](#前端键盘交互复核)**：前端表单 P3（`AlertRoutingPanel` `:columns="3"` 与 `MaintenanceSettings`/`InitialTenantSetup` 提示收口 `.field-hint`）、前端字体合规 P3（确认 `downloadSvg()` 零商业字库名且不引入多 MB 中文字库）、`V7-TEST-5`（`MinioObjectStoreContainer` 升级为 `Wait.forHttp("/minio/health/ready")` 并通过真实容器回归）均已关闭；`V6-DBA-P1-1/2` 索引观察窗口属生产负载驱动项，已归入下方第五节。

---

## 五、条件暂缓与明确不做（防重复立项速查）

| 分类 | 事项 | 触发条件 / 决策理由 |
|---|---|---|
| 🟡 暂缓 | `V6-DBA-P1-1/2` 索引治理观察窗口（`IDX-03`–`08`） | `IDX-01`/`IDX-02` 已关闭；其余候选须基于真实生产 `pg_stat_user_indexes` 观察窗口与代表性负载 `EXPLAIN (ANALYZE, BUFFERS)` 驱动，不在空库盲目建删索引（[索引整改方案](database-index-review-remediation-2026-10-18.md)） |
| 🟡 暂缓 | 对外导出成品的开源中文字体（前端字体合规 P3） | P1 已清理商业字库名，`downloadSvg()` 仅含开源/通用无衬线栈；仅未来新增对外商用中文 PDF/宣传图需求时再按 `unicode-range` 评估 |
| 🟡 暂缓 | `ADR-024` 冷热分层、`ADR-027` 资源亲和、`ADR-022 v0.2` 7年影子表 + 对象锁、`LIC-2` SBOM 嵌入 artifact | 数据量/备份/异构集群/7年监管或客户 SBOM 要求明确触发后再立项 |
| 🟡 暂缓 | `BF-20261119-02` 控制面按租户分片（No-Go） | 单 PG CPU 持续 > 80% 或压缩 launch 事务后单租户仍不足 12 run/s 时重评（[分片评估](control-plane-sharding-assessment-2026-11-19.md)） |
| 🟡 暂缓 | `BE-AI-REV-4/6/7` & `FE-AI-REV-4/6`（AI 大文件拆分、历史诊断持久化、双语语料）、Phase 3 AI 直接写操作/HITL | 改动对应功能时顺手拆分；结构化诊断快照仅运行时返回；AI 维持只读排障副驾驶 |
| 🟡 暂缓 | 到达组确定性坏数据自动隔离终态（[ADR-046](../architecture/adr/ADR-046-file-bundle-aggregation.md)）、积压自适应并发（`BF-20261118-04`） | 生产重复出现对应运行证据后再评审 |
| ❌ 不做 | `ADR-033` Quartz → Wheel 时间轮替换 | 旧提案已撤销，继续使用 Quartz |
| ❌ 不做 | AI 数据库配置中台（`BE-AI-REV-3`/`FE-AI-REV-7`）、技能审计 UI（`BE-AI-REV-9`/`FE-AI-REV-8`）、移动端完整 AI 历史分享（`FE-AI-REV-5`）、外部 AI Provider 接入无密钥 CI | 2026-12-12 决策锁定：内部控制台内置只读助手不做 SaaS 配置中台，CI 不伪造外部 Provider 验证 |

---

## 六、维护与收口规则

1. **单一真源**：新增前后端任何未闭环待办，统一登记到本页一～四节；专题方案、验收矩阵与前端 `docs/backlog/` 只维护详细用例、操作步骤和证据原文，不再另建独立排期总表。
2. **闭环即清账**：事项完成且合入 `main` 后直接从本页移出，必要时将阶段记录归档至 `docs/archive/plans/`，保持本页一屏可读。
3. **验证分层**：严格区分「仓内代码与单测」「本机真实容器/浏览器」「目标环境（Staging / 生产 / 真机 / 外部 Provider）」，不以本地通过替代目标环境签收。
