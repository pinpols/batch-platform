# Console AI 运维与治理

> **关注角色**：`ROLE_ADMIN`、`ROLE_AUDITOR`（平台内部文档）
> **文档对象**：平台管理员、平台审计员、值班运维
> **最后核查**：2026-12-21（对齐 `ConsoleAiProperties`、`application.yml`、`ConsoleAiAuthorizationService`、`ConsoleAiSensitiveDataRedactor` 与 `ConsoleAiKnowledgeCategory`）

本文汇总 Console AI 助手的生产配置、成本与限流、故障隔离、脱敏与紧急关闭入口。AI 使用说明面向所有已登录用户，见[产品使用指南中的 AI 助手](/frontend/user-guide/ai-assistant)；AI 实现与权限设计见[AI 助手技术架构](../design/ai-assistant-architecture.md)。诊断排序的完整值班手册见[Console AI 诊断 Harness 运维与回退手册](./console-ai-diagnosis-harness.md)。

## 1. 默认运行态与权限边界

| 维度 | 当前实现与约束 |
|---|---|
| 总开关 | `batch.console.ai.enabled` / `BATCH_CONSOLE_AI_ENABLED`，默认 `false`。关闭时菜单不展示、接口拒绝，且不调用外部模型。 |
| 使用授权 | 必须已认证、服务开启并命中 `allowed-users` / `allowed-authorities`；默认用户 `admin`、角色 `ROLE_ADMIN` / `ROLE_AUDITOR`。`AI_ASSISTANT_USE` 能力由后端按实时账户与角色计算。 |
| 角色与租户 | 会话、历史、分享、附件、工具查询与诊断均按当前租户与主体实时权限校验；`ROLE_ADMIN` 可调用集群/实例深度诊断工具，其他获授权角色只读当前租户基础事实。 |
| 知识库边界 | 内置语料位于 `batch-console-api/src/main/resources/ai-knowledge/*.md`，通过 YAML front matter 的 `category` 分类：`usage-guide` 所有获授权 AI 用户可检索/读取；`ops-governance` 与 `technical-architecture` 仅平台角色可检索/读取；缺失或未知分类按平台级 fail-closed。 |
| 外发边界 | 默认 provider 为 `anthropic`，`failover-enabled=false` 禁止静默切换未经批准的供应商。RAG embedding 走 `spring.ai.openai.embedding`；`openai-compatible` 仅用于聊天模型。 |

## 2. 模型与入口配置

所有配置位于 `batch-console-api/src/main/resources/application.yml` 的 `batch.console.ai` 前缀，启动期由 `ConsoleAiProperties.validateGovernanceSettings()` 做边界校验，越界配置直接启动失败。

| 能力 | 配置 / 环境变量 | 默认值 | 说明 |
|---|---|---|---|
| 服务开关 | `batch.console.ai.enabled` / `BATCH_CONSOLE_AI_ENABLED` | `false` | 生产默认关闭，按租户/环境受控开启 |
| 聊天 provider | `batch.console.ai.provider` / `BATCH_CONSOLE_AI_PROVIDER` | `anthropic` | 可选 `anthropic`、`openai`、`openai-compatible` |
| 跨 provider 切换 | `BATCH_CONSOLE_AI_FAILOVER_ENABLED` | `false` | 启用前须确认数据处理与供应商合规 |
| 兼容端点 | `BATCH_CONSOLE_AI_OPENAI_COMPATIBLE_BASE_URL` / `_API_KEY` / `_CHAT_MODEL` | 空 | 用于 DeepSeek、千问、智谱、Kimi、MiniMax 或私有兼容代理；需显式配置地址、密钥与模型 |
| 图片输入 | `BATCH_CONSOLE_AI_IMAGE_INPUT_ENABLED` / `BATCH_CONSOLE_AI_OPENAI_COMPATIBLE_IMAGE_INPUT_ENABLED` | `false` | 仅在图片流式探针与上传边界验收通过后开启 |
| 单次超时 | `BATCH_CONSOLE_AI_REQUEST_TIMEOUT` | `60s` | 应用层硬超时，超时降级不拖住请求线程 |
| 输出上限 | `BATCH_CONSOLE_AI_MAX_COMPLETION_TOKENS` / `BATCH_CONSOLE_AI_MAX_RESPONSE_LENGTH` | `3072` / `10000` | 发送给 provider 的 token 上限与本地字符上限 |
| 输入预算 | `BATCH_CONSOLE_AI_MAX_PROMPT_LENGTH` / `BATCH_CONSOLE_AI_MAX_TURN_INPUT_CHARS` | `4000` / `16000` | 单次提问与整轮输入字符预算；当前提问不允许静默截断 |
| 只读工具 | `BATCH_CONSOLE_AI_TOOLS_ENABLED` / `_MAX_ROWS` / `_MAX_OUTPUT_CHARS` | `true` / `10` / `2400` | 工具按请求构造并绑定当前租户，输出按字符预算裁剪 |
| 会话持久化 | `BATCH_CONSOLE_AI_PERSISTENCE_ENABLED` / `_RETENTION_DAYS` | `false` / `0` | 开启时必须配置 1..3650 天保留期；安全旁路模式下禁止启用 |
| 分享策略 | `BATCH_CONSOLE_AI_SHARE_*` | 7 天默认，1..30 天范围，单会话最多 20 条 | 分享链接支持 TTL 与撤销，读取时实时重验租户与轮次授权 |

## 3. 成本、限流与熔断

### 3.1 调用限流与日预算

- `batch.console.ai.rate-limit-per-minute`（`BATCH_CONSOLE_AI_RATE_LIMIT_PER_MINUTE`，默认 `20`）：按租户 + 用户每分钟滑动窗口限流，超限返回 `429 RATE_LIMITED`；小于等于 0 关闭。
- `batch.console.ai.daily-request-limit`（默认 `0`）：每租户自然日请求预算；大于 0 时依赖 Redis 原子滑动窗口。
- `batch.console.ai.budget-fail-closed`（默认 `true`）：日预算无法访问 Redis 时拒绝请求，避免成本护栏失效。
- 模型调用线程池上限 16、不排队，超出按降级拒绝，防止 provider 卡死拖垮 Tomcat 线程。

### 3.2 费用估算与月预算

- `batch.console.ai.cost.monthly-budget-usd`（默认 `0` 表示不执行费用预算）按租户、UTC 月份原子预留与结算。
- `batch.console.ai.cost.provider-rates.*` 配置各 provider 的输入/输出每百万 token 单价；自定义 `openai-compatible.provider-name` 自动复用 `openai-compatible` 费率。
- 未配置有效费率时审计标记 `cost_status=UNPRICED`，不写入 `console_ai_monthly_usage` 结算；费用为估算值，不替代供应商账单。
- 预算预留按提示词 UTF-8 字节上界、最大输出 token 与 `reservation-margin`（默认 `1.25`）估算；实际费用超出预留时计入当月已用额并阻止后续超预算准入。
- 审计表 `console_ai_audit_log` 记录 token、费用状态与内容哈希；`audit-preview-enabled` 默认 `false`，开启后新记录最多保存 512 字符预览。审计保留策略 `audit-retention-enabled` 默认关闭，需完成合规评审后再开启。

### 3.3 诊断排序的并发与熔断

诊断候选排序默认关闭（`BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_ENABLED=false`），仅输出确定性事实卡时零外部模型调用。

| 配置 | 默认值 | 合法区间 | 作用 |
|---|---|---|---|
| `BATCH_CONSOLE_AI_DIAGNOSIS_MAX_CONCURRENT_RANKINGS` | `2` | `1..16` | 单实例并发排序槽位 |
| `BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_TIMEOUT` | `8s` | `1s..60s` | 单次排序模型调用硬超时 |
| `BATCH_CONSOLE_AI_DIAGNOSIS_CIRCUIT_BREAKER_FAILURE_THRESHOLD` | `3` | `1..20` | 连续失败达到阈值后打开熔断 |
| `BATCH_CONSOLE_AI_DIAGNOSIS_CIRCUIT_BREAKER_OPEN_DURATION` | `60s` | `5s..600s` | 熔断冷却窗口；到期后放行一次试探，成功即清零失败计数 |

任何门控拒绝、超时、异常或输出校验失败均自动回退模板事实卡；详细降级码、Prometheus 指标与告警建议见[Console AI 诊断 Harness 运维与回退手册](./console-ai-diagnosis-harness.md)。

## 4. 脱敏与数据保护

- **统一脱敏器**：`ConsoleAiSensitiveDataRedactor` 对提问、日志摘录、上下文、历史轮次、流式输出与会话标题执行确定性脱敏，覆盖 PEM 私钥、JDBC 口令、Bearer/JWT、常见 API Key 前缀、键值凭据（含 `access_token` / `client_secret` 等）、身份证号、银行卡号、手机号与邮箱。
- **流式输出**：`ConsoleAiStreamRedactionBuffer` 以有状态滑动窗口识别跨分片凭据与 PEM 私钥块，防止敏感串拆半提前释放。
- **外发最小化**：检索与聊天前统一脱敏当前提问；外发上下文移除真实 `tenantId` / `sessionId`，工具结果与诊断投影将内部 ID 收敛为请求内代号；不向模型发送数据库密码、系统提示词或原始日志全文。
- **存储保护**：会话正文以平台 AES-GCM/KMS 加密后入库；审计默认仅保存 SHA-256 哈希与元数据；附件按租户、用户与草稿/保留上限隔离，默认仅允许图片且能力默认关闭。
- **操作边界**：AI 与诊断工具严格只读，不执行重试、取消、重放、审批或配置修改；写操作仍由有权限的用户在原有受控流程中完成。

## 5. 紧急关闭与回退

| 目标 | 操作 | 生效方式 | 核验 |
|---|---|---|---|
| 仅关闭诊断模型排序，保留无模型事实卡 | 设 `BATCH_CONSOLE_AI_DIAGNOSIS_RANKING_ENABLED=false` 并滚动重启 `batch-console-api` | 重启 / 滚动发布（非热更新） | `POST .../diagnosis-harness/ranking` 仅记录 `MODEL_RANKING_DISABLED` 降级，`increase(batch_console_ai_diagnosis_requests_total{outcome="MODEL_RANKED"}[5m]) == 0` |
| 关闭全部 AI 聊天外发 | 设 `BATCH_CONSOLE_AI_ENABLED=false` 并滚动重启 | 重启 / 滚动发布 | 菜单隐藏、聊天接口拒绝，无新增模型调用；事实卡链路按自身边界独立可用 |
| 怀疑凭据泄露或异常外发 | 关闭 `BATCH_CONSOLE_AI_ENABLED=false`、轮换模型 API Key，必要时在网关/Ingress 临时阻断 `/api/console/ai/**` | 按事故响应流程 | 保留受影响时间窗日志、网关访问日志与指标快照，严禁粘贴原始 Token 或密钥 |
| 疑似跨租户越权或角色分级异常 | 立即关闭 AI 与排序外发，阻断相关诊断入口，保留取证材料 | 按事故响应流程 | 完成根因定位、修复及双租户只读隔离复测前不得恢复 |

补充说明：

- 关闭总开关不会删除历史会话与审计；保留期清理由 `audit-retention-enabled` 与 `persistence.enabled/retention-days` 独立控制，生产开启前须完成保留策略评审。
- 修改 provider、白名单、预算、限流、RAG 位置或诊断排序配置均需滚动重启后生效；`ConsoleAiProperties` 启动校验失败会直接阻断启动，回退到安全默认值后再发布。
- 生产开启任何外部模型能力前，须完成供应商零留存/不训练、区域与出口白名单、密钥托管与预算护栏签审，证据要求见诊断 Harness 手册 §6.2。

## 关联文档

- [Console AI 诊断 Harness 运维与回退手册](./console-ai-diagnosis-harness.md)
- [AI 助手技术架构](../design/ai-assistant-architecture.md)
- [故障响应 Runbook](./incident-response.md)
- [特性开关索引](./feature-switches.md)
- [配置治理与生效边界](./config-governance.md)
- [凭据矩阵](./credential-matrix.md)
