# Console AI 助手技术架构

> **关注角色**：`ROLE_ADMIN`、`ROLE_AUDITOR`（平台内部文档）
> **文档对象**：后端研发、平台管理员、架构与安全评审人员
> **最后核查**：2026-12-21（对齐 `DefaultConsoleAiApplicationService`、`ConsoleAiKnowledgeBase`、`ConsoleAiPromptGuard`、`ConsoleAiTools`、`ConsoleAiAuthorizationService` 与诊断 Harness 实现）

本文描述 Console AI 助手当前实现的模块边界、调用链、RAG、只读工具、确定性诊断规则、模型排序与权限设计。运维配置、成本、限流、熔断、脱敏与紧急关闭见[Console AI 运维与治理](../runbook/ai-ops-governance.md)；诊断排序完整值班手册见[Console AI 诊断 Harness 运维与回退手册](../runbook/console-ai-diagnosis-harness.md)。产品使用说明见[AI 助手使用指南](/frontend/user-guide/ai-assistant)。

## 1. 定位与模块边界

按 [ADR-045](../architecture/adr/ADR-045-console-ai-ops-assistant.md)，Console AI 是控制面只读辅助能力，不接触 orchestrator / trigger / worker 主链，不写业务数据库，不自动执行重跑、取消、重放、审批或配置修改。

- **输入边界**：用户提问、版本化页面上下文、已授权运行态对象快照、脱敏日志节选、配置草稿与只读工具返回。
- **输出边界**：使用指引、只读诊断事实、根因候选、证据引用与受控流程建议。
- **独立模块评估**：诊断 Harness 与普通聊天共享授权、预算、审计和脱敏边界，但诊断事实卡可独立于 AI 总开关与外部模型工作；模块选型与试点退出条件见[Console AI 诊断 Harness 方案](../plans/console-ai-diagnostic-harness-2026-12-12.md)。

## 2. 主调用链

```mermaid
%%{init: {"flowchart":{"curve":"linear","nodeSpacing":32,"rankSpacing":48}}}%%
flowchart TB
  U[Console 页面 / 全局入口] --> A[认证与 AI 授权]
  A --> T[租户一致性校验]
  T --> G[提示词门禁与分类]
  G -->|拒绝| AUD[审计拒答原因]
  G -->|允许| S[上下文脱敏与对象上下文解析]
  S --> R[知识库 RAG 检索]
  S --> K[技能路由与提示词组装]
  R --> B[限流 / 预算准入]
  K --> B
  B --> M[模型调用 / 只读工具调用]
  M --> O[流式输出脱敏与来源返回]
  O --> P[会话 / 分享 / 审计]
```

关键顺序：

1. `ConsoleAiController` 调用 `ConsoleAiAuthorizationService.assertAllowed()`：校验已认证主体、服务开关、用户/角色白名单，并与 `ConsoleLiveAuthorityResolver` 的实时账户状态与角色取交集；异步流排队与分享读取同样重验，撤权或禁用立即生效。
2. `DefaultConsoleAiApplicationService` 校验请求体与 header 的租户一致性，拒绝跨租户注入。
3. `ConsoleAiPromptGuard` 责任链校验开关、长度、安全硬规则（注入、凭据赋值、明文凭据索取）、离题负向规则、领域词表、已核验绑定对象上下文与可选语义路由兜底；拒绝同样写审计。
4. 通过门禁后先对提问执行 `ConsoleAiSensitiveDataRedactor.redact`，再进入检索与模型组装；`ConsoleAiContextSanitizer` 对版本化上下文做白名单与长度裁剪。
5. `ConsoleAiObjectContextResolver` 对 `WORKFLOW_RUN`、`JOB_INSTANCE`、`DEAD_LETTER` 等受支持对象按当前租户重新授权读取实态快照；解析失败或权限不足时 fail-closed。
6. `ConsoleAiRetrievalPolicy` 决定是否跳过知识/向量检索（寒暄、纯实时对象状态查询、纯列表查询可跳过，避免无意义 embedding 出站）。
7. `ConsoleAiSkillRouter` 常驻核心作答协议，并按提问、页面上下文与分类最多注入 2 个专项技能。
8. 进入模型调用前执行限流与月预算预留；模型调用通过有界线程池与硬超时隔离，失败/取消/超时按预留状态结算或释放。
9. 输出经过流式脱敏缓冲、来源组装、会话持久化与审计记录。

## 3. RAG 知识库

`ConsoleAiKnowledgeBase` 读取 `batch.console.ai.rag.locations`（默认 `classpath:ai-knowledge/*.md`），在进程内构建向量索引与词法章节索引，不引入外部向量数据库。

- **混合检索**：EmbeddingModel 可用时执行向量余弦检索；不可用或调用失败时降级为 Markdown 章节词法检索（英文标识符加权 + 中文二元组 + 标题加权），保证内置知识包在所有部署形态生效。向量与词法结果按 RRF（`k=60`）融合，页面/技能提示可带来有限加权。
- **检索路由与预算**：`ConsoleAiRetrievalPolicy` 在跳过场景零 embedding 出站；`top-k`、`min-score`、`max-context-chars` 与整轮输入字符预算共同约束注入篇幅。
- **知识分类与权限**：每篇知识文档首部 YAML front matter 声明 `category`：
  - `usage-guide`：概念、状态机、错误码、常见故障、失败根因、告警分诊与数据质量规则等，所有获授权 AI 用户可检索与读取；
  - `ops-governance` / `technical-architecture`：集群运维、工程治理、发布门禁与技术架构等，仅平台角色（`ROLE_ADMIN` / `ROLE_AUDITOR`）可检索与读取；
  - 缺失或未知分类归入 `UNCLASSIFIED` 并按平台级 fail-closed。
- **过滤位置**：`ConsoleAiKnowledgeBase` 在词法/向量命中过滤与单篇文档读取（`GET /api/console/ai/knowledge/{source}`）两处均按分类与当前主体平台角色校验；租户角色读取平台级文档返回 `NOT_FOUND`，不暴露文档是否存在。`DefaultConsoleAiApplicationService` 通过 `ConsoleAiAuthorizationService.isCurrentUserPlatformRole()` 传入当前角色判定。
- **索引与正文**：front matter 在切片、向量化、词法索引与前端原文返回前剥离，不作为提示词或页面正文展示。

## 4. 只读工具与对象上下文

`ConsoleAiTools` 按请求构造，构造期绑定当前 `tenantId` 且不向模型暴露；模型只能传业务 ID，所有查询强制限定当前租户。

- **工具范围**：作业实例、执行日志、失败实例、工作流进度、Trace 快照、告警、批次日/窗口、死信、文件、集群诊断等只读查询。
- **深度诊断分级**：集群诊断与实例深度诊断工具要求 `ROLE_ADMIN`；非管理员调用直接拒绝且不触发底层诊断服务。
- **输出约束**：工具结果按 `max-rows` 与 `max-output-chars` 裁剪；真实内部 ID 收敛为请求内代号，原始结果摘要与敏感字段不进入提示词。
- **对象上下文**：前端只传 `pageType`、对象类型/ID 与白名单字段；后端重新读取当前授权事实。`WORKFLOW_RUN`、`JOB_INSTANCE`、`DEAD_LETTER` 支持自动实体快照，其他对象类型仅作为文本引用。

## 5. 确定性诊断规则与模型排序

诊断 Harness 将“取证与规则判断”和“模型润色排序”拆为两层：

- **确定性事实卡**：`DefaultDiagnosisFactCollector` 采集受控事实，`DefaultDiagnosisRuleEvaluator` 按内置规则输出必看事实、根因候选、证据与建议核查项；`BuiltInDiagnosisKnowledgeCatalog` 将知识条目与场景/事实码映射，供前端查阅原始知识文档。覆盖 `JOB_FAILED`、`JOB_STUCK`、`WORKFLOW_RUN`、`DEAD_LETTER`、`FILE_PIPELINE`、`CONFIG_RELEASE_DIFF` 与 `DAILY_HANDOVER` 等场景。
- **零外发默认态**：`ranking-enabled=false` 时装配 `FailClosedDiagnosisOutboundGate` 与 `DisabledDiagnosisRankingAdapter`，零外部模型调用、零预算预留；事实卡独立于 `batch.console.ai.enabled` 与聊天白名单。
- **受控排序**：仅在 `ranking-enabled=true`、调用方通过 CSRF 双提交保护且必填 `Idempotency-Key` 的 `POST .../diagnosis-harness/ranking` 显式请求、可选检查项多于 1 且存在可用 `ChatClient` 时，才发送最多 1 次只读排序调用。外发内容仅为脱敏投影 `RedactedDiagnosisProjection`，内部 ID 收敛为随机 `snapshotRef`/代号。
- **隔离与回退**：`ControlledDiagnosisOutboundGate` 提供单实例并发信号量、连续失败熔断与冷却恢复；`SpringAiDiagnosisRankingAdapter` 使用专用守护线程池与硬超时，超时取消并释放预算。`DiagnosisRankingValidator` 校验模型输出只能引用快照内检查项与证据，非法 JSON、伪造引用或校验失败均回退模板事实卡。
- **可观测性**：`ConsoleAiDiagnosisMetrics` 以低基数枚举记录请求结果、降级原因与耗时；禁止将租户、实例、快照引用、用户名或异常堆栈写入标签。

## 6. 权限设计

| 层级 | 机制 | 说明 |
|---|---|---|
| 认证与能力 | `ConsoleAiAuthorizationService` + `AI_ASSISTANT_USE` | 仅已认证且服务开启、命中用户/角色白名单的主体可用；前端菜单隐藏不是安全边界 |
| 实时权限 | `ConsoleLiveAuthorityResolver` | 每次授权与异步流执行前与数据库最新角色/启用状态取交集，撤权或禁用立即生效 |
| 平台角色 | `ROLE_ADMIN` / `ROLE_AUDITOR` | 可检索与读取平台级知识文档；`ROLE_ADMIN` 额外可调用集群/实例深度诊断工具 |
| 租户角色 | `ROLE_TENANT_ADMIN` / `ROLE_TENANT_USER` | 仅当前租户授权范围内的基础事实与 `usage-guide` 知识；跨租户或不存在对象统一拒绝 |
| 知识库 | `ConsoleAiKnowledgeCategory` + front matter | 分类驱动检索过滤与单篇文档读取过滤；未知分类 fail-closed |
| 会话与分享 | `ConsoleAiConversationAccessCoordinator` | 按租户、所有者、轮次授权来源与实时权限过滤历史；分享链接带 TTL、可撤销，打开时重验 |
| 审计 | `ConsoleAiAuditService` | 拒绝与成功均写审计；默认仅保存哈希与元数据，预览默认关闭 |

## 7. 数据与持久化边界

| 数据 | 存储与边界 |
|---|---|
| 会话与轮次 | `batch.console_ai_conversation` / `batch.console_ai_turn`，复合租户键；正文应用层 AES-GCM/KMS 加密；持久化默认关闭，开启需配置保留期 |
| 月度用量 | `batch.console_ai_monthly_usage`，按租户与账期原子维护预算预留与实际费用估算 |
| 安全/成本审计 | `batch.console_ai_audit_log`，记录请求、模型、决策、token、费用状态与内容哈希；预览显式开启时最多 512 字符 |
| 知识文档 | 版本控制的内置 Markdown 与 front matter 分类，随应用发布；不写入业务数据库 |
| RAG embedding | 进程内构建与缓存，不写数据库；embedding 调用与聊天调用分别受出口与脱敏策略约束 |
| 附件 | 私有对象存储前缀，按租户/用户/草稿与保留上限隔离；默认仅图片且能力默认关闭 |

## 关联文档

- [AI 助手使用指南](/frontend/user-guide/ai-assistant)
- [Console AI 运维与治理](../runbook/ai-ops-governance.md)
- [Console AI 诊断 Harness 运维与回退手册](../runbook/console-ai-diagnosis-harness.md)
- [Console AI 诊断 Harness 方案](../plans/console-ai-diagnostic-harness-2026-12-12.md)
- [Console AI 助手全局入口与领域/成本治理](../plans/ai-assistant-contextual-experience-and-cost-governance-2026-09-29.md)
- [Console AI 设计导航](../plans/ai-integration-plan-2026-07-10.md#console-ai-设计导航)
- [ADR-045 Console AI 运维助手](../architecture/adr/ADR-045-console-ai-ops-assistant.md)
- [多租户与安全](./multi-tenant-and-security.md)
