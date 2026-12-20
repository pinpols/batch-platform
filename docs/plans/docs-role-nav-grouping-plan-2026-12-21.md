# 文档站角色导航分组与 AI 文档拆分方案（2026-12-21）

- **状态**：本地实现完成；生产四角色文档站联验待 Nginx `auth_request` 环境执行
- **范围**：配对前端 `batch-console`（`feat/docs-role-nav-grouping`）与后端 `file-batch-system`（`feat/docs-role-nav-grouping`）
- **基线**：前端 `124574e96`、后端 `5789ff0f2`；包含主工作区暂存的文档站 404 修复基线
- **依据**：现有双产物 VitePress 文档站、`DocsAccessPolicy`、`ConsoleAiKnowledgeBase` 与四类正式角色模型

## 1. 目标与问题

现有双产物文档站已具备公开使用指南（`/docs/`）与平台内部文档（`/docs/internal/`）隔离，但仍有四个问题：

1. 公开站顶部导航把「平台内部文档」静态展示给所有用户，租户角色会看到无权访问的入口。
2. 顶部导航仍按“前端/后端”技术栈分组，未按角色和任务重组；使用指南侧栏遗漏「角色与页面矩阵」「运维工具」。
3. AI 文档混在单一「AI 助手与诊断」页面，未区分使用指南、运维与治理、技术架构的读者范围。
4. AI 知识库仅硬编码排除 `07-cluster-stuck.md` 与 `10-engineering-governance.md`，缺少按知识分类统一管理的权限边界。

## 2. 权限矩阵

| 内容 | 平台管理员 `ROLE_ADMIN` | 平台审计员 `ROLE_AUDITOR` | 租户管理员 `ROLE_TENANT_ADMIN` | 租户用户 `ROLE_TENANT_USER` |
|---|---|---|---|---|
| 产品使用指南 / AI 使用指南（`/docs/frontend/user-guide/**`） | 可读 | 可读 | 可读 | 可读 |
| AI 助手功能（`AI_ASSISTANT_USE`） | 默认授权 | 默认授权 | 按配置/白名单授权 | 按配置/白名单授权 |
| 平台内部文档（`/docs/internal/**` 页面、资源、搜索索引、内部导航清单） | 可读 | 可读 | 403 | 403 |
| AI 运维与治理、AI 技术架构文档 | 可读 | 可读 | 403 | 403 |
| AI 知识库 `usage-guide` 分类 | 可检索/读取 | 可检索/读取 | 可检索/读取（需 AI 能力） | 可检索/读取（需 AI 能力） |
| AI 知识库 `ops-governance` / `technical-architecture` 分类 | 可检索/读取 | 可检索/读取 | 拒绝 | 拒绝 |

> 前端隐藏入口不是安全边界；生产 `/docs/*` 由 Nginx `auth_request` + 后端 `DocsAccessPolicy` 执行路径与角色校验。本地 Vite 与 VitePress preview 不执行生产鉴权。

## 3. 导航分组方案

### 3.1 使用指南（公开站与内部站均展示）

顶部「使用指南」分组固定 8 项：快速入门、角色与权限、作业与工作流、运行与审批、文件与配置、监控与排障、AI 助手、常见问题。侧栏补齐「角色页面矩阵」「运维工具」并保留平台治理。

### 3.2 平台内部文档（仅平台角色）

内部站顶部「平台内部文档」按 8 个分类组织：

1. 系统架构：架构总览、架构图导览、ADR、工程结构
2. 前端工程：前端总览、项目结构、工程规范、前端运维与 CI、前端测试、视觉重设计
3. 后端工程：后端总览、模块设计、工程规范、编码规约
4. API 与 SDK：API 文档、SDK 文档、Console API 协议
5. 部署与运维：后端运维手册、前端运维手册、凭据矩阵、事故响应
6. AI 架构与治理：AI 技术架构、AI 运维与治理、AI 前端设计与验收、AI 诊断 Harness 运维手册
7. 安全与审计：多租户与安全、安全与运行资源审计、凭据矩阵、审计报告索引
8. 测试与验收：后端测试索引、前端测试体系、发布门禁、上线审计检查清单

公开站对平台角色展示「平台内部文档」入口：页面挂载后调用 `/api/console/auth/check`（`X-Original-URI: /docs/internal/`）确认平台角色，204 才读取受保护的 `/docs/internal/internal-nav.json` 并渲染 8 分类菜单；租户角色或探测失败不渲染入口。公开产物不包含内部文档页面路径与导航清单内容，保持 `check-docs-isolation` 隔离门禁。

### 3.3 AI 文档三分

| 分组 | 读者 | 内容 | 位置 |
|---|---|---|---|
| AI 使用指南 | 所有已登录用户 | 如何提问、诊断失败作业、对象上下文、会话分享、使用限制与常见问题 | 公开站 `/docs/frontend/user-guide/ai-assistant` |
| AI 运维与治理 | 平台角色 | 模型配置、费用、限流、熔断、脱敏、紧急关闭 | 内部站 `/docs/internal/backend/runbook/ai-ops-governance` |
| AI 技术架构 | 平台角色 | 调用链、RAG、工具调用、确定性诊断规则、模型排序、权限设计 | 内部站 `/docs/internal/backend/design/ai-assistant-architecture` |

## 4. AI 知识库分类权限设计

- 每篇 `batch-console-api/src/main/resources/ai-knowledge/*.md` 首部增加 YAML front matter：`category: usage-guide | ops-governance | technical-architecture`。
- 新增 `ConsoleAiKnowledgeCategory` 枚举统一管理分类键与可见范围；缺失或未知分类归入 `UNCLASSIFIED` 并按平台级 fail-closed。
- `ConsoleAiKnowledgeBase` 在向量/词法索引构建与单篇文档读取时解析并剥离 front matter，按分类与当前主体平台角色过滤；平台级文档对租户角色在检索中不可命中，单篇读取返回 `NOT_FOUND`。
- 现有 10 篇语料分类：`01/02/03/04/06/08/09` 为 `usage-guide`；`05-operations`、`07-cluster-stuck`、`10-engineering-governance` 为 `ops-governance`。
- `DefaultConsoleAiApplicationService.knowledgeDocument` 以 `ConsoleAiAuthorizationService.isCurrentUserPlatformRole()` 传入当前角色判定。

## 5. 实施清单

### 前端（batch-console）

- `scripts/lib/docs-nav.mjs`：使用指南与平台内部文档导航数据单一来源。
- `tools/docs-bridge/frontend/.vitepress/config.ts`：公开站/内部站导航分组、侧栏补齐、跨站入口与死链跳过、内部站 8 分类。
- `tools/docs-bridge/frontend/.vitepress/theme/DocsPlatformNav.vue` 与 `theme/index.ts`：平台角色探测、内部导航清单加载、桌面/移动端菜单渲染。
- `scripts/docs-prepare.mjs`：生成内部站 `internal-nav.json` 与公开首页导航清单。
- `scripts/lib/docs-static.mjs`：旧 `/docs/docs/internal/` 302 兼容与分卷 `.part-NNN` 直接访问（基线）。
- `docs/engineering/unified-documentation-site.md`、`docs/user-guide/README.md`、`docs/user-guide/ai-assistant.md`、`CHANGELOG.md`。

### 后端（file-batch-system）

- `ConsoleAiKnowledgeCategory`、`ConsoleAiKnowledgeBase`、`DefaultConsoleAiApplicationService`：分类权限过滤与单篇文档读取授权。
- `ai-knowledge/*.md`：front matter 分类声明与治理说明。
- `ConsoleAiKnowledgeBaseTest`：分类读取、未知分类 fail-closed、全量语料分类声明、租户/平台检索过滤。
- `docs/runbook/ai-ops-governance.md`、`docs/design/ai-assistant-architecture.md` 及索引、`CHANGELOG.md`。

## 6. 验收与证据

### 6.1 本地已验证（2026-12-21）

| 范围 | 命令 / 检查 | 结果 |
|---|---|---|
| 前端文档测试 | `npm run test:docs-publication` | PASS（22/22，含分卷、静态服务、导航数据测试） |
| 前端文档双产物构建 | `BACKEND_DOCS_ROOT=<后端工作树>/docs npm run docs:build` | PASS（`DOCS_BUNDLE_SIZE`、`DOCS_ARTIFACT_ISOLATION` 通过，公开产物 121 文件） |
| 前端文档结构 | `npm run check:docs` | PASS（105 个当前文档） |
| 前端类型检查 | `npm run typecheck` | PASS |
| 前端文档注册表单测 | `npx vitest run src/components/common/docsRegistry.test.ts` | PASS（6/6） |
| 前端角色导航浏览器验证 | Vite preview + Playwright 拦截 `/api/console/auth/check`：403 时无平台入口，204 时显示 8 分组并进入内部页 | PASS（本地模拟探测，不代表生产鉴权） |
| 后端 AI 知识库 / 文档策略 / 控制器测试 | `./mvnw -pl batch-console-api -am -Dtest=ConsoleAiKnowledgeBaseTest,DocsAccessPolicyTest,ConsoleAiControllerTest -Dsurefire.failIfNoSpecifiedTests=false test` | PASS（12/5/9） |
| 后端格式与文档守卫 | `./mvnw -pl batch-console-api spotless:check`、`check-docs-structure.py`、`check-changelog-sync.py` | PASS |

### 6.2 未运行 / 外部环境待验证

- 生产/预发布四角色联验：需在带 Nginx `auth_request` 的环境用平台管理员、平台审计员、租户管理员、租户用户会话验证公开指南可读、平台内部文档 403、AI 知识文档平台级读取 404；本地 Vite 不具备生产鉴权，不作为该结论证据。
- 目标环境真实外部模型与费用账单校准仍按既有 AI 运维手册与验证记录单独验收。

## 7. 未完成与风险

- 生产四角色联验未执行；需按部署环境执行并留存证据。
- 公开站平台入口依赖 `/api/console/auth/check` 与 `/docs/internal/internal-nav.json`；若反向代理未透传 Cookie 或未配置同源 `/api`，入口将安全隐藏，需在目标环境核对。
- 现有历史审计/计划文档仍可能包含 AI 运维细节；本次仅约束文档站导航与 AI 知识库权限，不重写历史记录。
