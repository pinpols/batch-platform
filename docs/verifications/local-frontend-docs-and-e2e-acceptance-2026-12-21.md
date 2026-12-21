# 前端自动化与文档站本地验收记录（2026-12-21）

> **范围**：`batch-console` 前端自动化与 E2E、双产物文档站构建/权限/死链、后端关联定向测试。
> **基线**：前端 `e765091d8` + E2E 测试漂移修复（`#531`），后端 `79a05670d`（`#1640`）。
> **环境**：本机运行后端 `/api`（`18080`）与前端 Vite（`5173`）；Docker 提供 PostgreSQL 主/备、Kafka、Valkey、MinIO、Prometheus、Alertmanager；文档权限使用本机临时 Nginx `auth_request` + 真实后端会话验证。
> **边界**：本地结果不等于 staging/生产签收；真机、外部 Provider、目标环境 Nginx/PITR/HA 与人工盲评/合规签审不在本记录范围。

## 1. 结果汇总

| 范围 | 命令 / 方法 | 结果 |
|---|---|---|
| 前端全量单测 | `npm run test:unit` | PASS：510 文件 / 2862 项 |
| 前端类型与静态门禁 | `npm run typecheck`、`npm run lint:check`、`npm run check:i18n`、`npm run gen:api:check` | PASS：i18n 8416 键对齐、0 缺失引用；OpenAPI 生成类型同步 |
| 前端治理门禁 | `npm run verify:governance` | PASS（集合汇总通过） |
| 前端生产构建与体积 | `npm run build`、`npm run size` | PASS：生产构建完成，Bundle 体积预算通过（3 项） |
| E2E smoke/导航 | `node scripts/run-playwright.mjs test e2e/smoke.spec.ts e2e/cross-navigation.spec.ts e2e/navigation.spec.ts --project=chromium --workers=2 --retries=0` | PASS：74/74 |
| E2E 键盘与调度导航 | `node scripts/run-playwright.mjs test e2e/keyboard-flow.spec.ts e2e/console-navigation-run-filters.spec.ts --project=chromium --workers=1 --retries=0` | PASS：8/8 |
| E2E 分片列表返回 | `node scripts/run-playwright.mjs test e2e/cross-navigation.spec.ts --project=chromium --workers=1 --retries=0 --grep "Job Step 分片列表"` | PASS：1/1 |
| 文档发布测试 | `npm run test:docs-publication` | PASS：22/22（分卷、静态服务、导航数据） |
| 双产物文档构建 | `BACKEND_DOCS_ROOT=../file-batch-system/docs npm run docs:build` | PASS：公开站死链 0；内部站死链 `1722 → 0`；`DOCS_BUNDLE_SIZE`、`DOCS_ARTIFACT_ISOLATION` 通过 |
| 文档站 Nginx 权限 | 临时 Nginx `auth_request` + 真实后端会话；curl 矩阵 + Chromium 浏览器验证 | PASS：未登录 401；平台管理员/审计员公开指南与内部站/资源/`internal-nav.json` 200，浏览器显示 8 分组平台入口；租户管理员/租户用户公开指南 200，内部站/资源/`internal-nav.json` 403，浏览器不显示平台入口 |
| 后端定向测试 | `./mvnw -pl batch-console-api,batch-orchestrator,batch-trigger -am -Dtest=QuotaResetPolicyTest,ConsoleDashboardQueryServiceTest,ConsoleOpsQueryServiceTest,DocsAccessPolicyTest,ConsoleAiKnowledgeBaseTest -Dsurefire.failIfNoSpecifiedTests=false test` | PASS：12 / 5 / 7 / 5 / 12 |

## 2. 本轮修复的测试漂移（前端 `#531`）

- `e2e/console-navigation-run-filters.spec.ts`：隐藏子路由（窗口/队列）侧栏高亮改为当前可见父入口 `/governance/calendars`；无独立 `PageHeader` 的调度/治理页改用 URL + 顶栏面包屑断言；命令面板同名候选使用 `.first()`。
- `e2e/keyboard-flow.spec.ts`：`新建队列` 限定到页头 `.hub-tabs-shell__actions`，避免与空态操作按钮重名触发 strict mode。
- `e2e/cross-navigation.spec.ts`：指标卡跳转改为当前「我的待办」`.attention__item` / `.baseline__item` 与最新指标名称；返回按钮改测全局顶栏 `.layout-header .nav-arrow` 并先做页内导航；作业运行状态预填改查 `el-tabs` 选中页签，告警级别预填改查筛选区 MetaSelect 译文。
- `e2e/navigation.spec.ts`：业务引导中心适配内嵌抽屉形态，关闭抽屉后通过 `?onboarding=1` 重新打开。

## 3. 文档站清理与权限

- 内部站构建将指向仓库源码、脚本、e2e 或 `.docsignore` 排除资料的相对链接按来源仓库改写为 GitHub blob/tree 链接，已发布文档与静态资源保留站内相对链接（前端 `#530`）。
- 本机临时 Nginx 四角色/未登录矩阵与浏览器导航可见性已通过；目标环境仍需复核代理 Cookie、导航清单、检索索引及目标 Nginx 配置。

## 4. 已知问题与未验证项

- **E2E 清理端点**：多次运行末尾出现 `[global-teardown] cleanup HTTP 500`，清理端点未返回成功；不影响上述测试断言，但本轮 E2E 残留数据清理状态未确认，需单独排查该端点。
- **未在本地签收**：iOS Safari / Android Chrome 真机与物理软键盘、真实外部 AI Provider 并发/429/账单/合规签审、真实企业 IdP、真实 Excel 下载/上传人工复核、目标 Kubernetes/Nginx/PITR/HA 与真人跨班演练。
- 前端 42 项（FE-H01–H18、FE-D01–D16、FE-K01–K06）均有实现与定向单测/构建证据，但仍需按第二阶段联合验收逐项记录真实浏览器、真实数据与目标环境结果；本记录不将自动化通过与逐项业务签收等同。

## 5. 关联记录与 PR

- 前端复核报告更新：`pinpols/batch-console#529`
- 文档站死链清理：`pinpols/batch-console#530`
- E2E 测试漂移修复：`pinpols/batch-console#531`
- 待办与验收总表更新：`pinpols/file-batch-system#1641`
