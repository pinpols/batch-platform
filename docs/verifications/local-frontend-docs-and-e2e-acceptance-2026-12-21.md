# 前端自动化与文档站本地验收记录（2026-12-21）

> **范围**：`batch-console` 前端自动化与 E2E、双产物文档站构建/权限/死链、后端关联定向测试。
> **基线**：前端 `e765091d8` + E2E 测试漂移修复（`#531`）+ AI 排查按钮告警修复（`#532`），后端 `79a05670d`（`#1640`）+ 测试数据清理依赖顺序修复（`#1642`）。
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
| 测试数据清理修复 | `AdminTestDataCleanupRepositoryTest`、`AdminTestDataCleanupMapperXmlTest`、`AdminTestDataCleanupControllerIntegrationTest` | PASS：8 / 4 / 9；重启 orchestrator `0ea882b3e` 后 E2E `global-teardown` 正常清理，不再出现 HTTP 500 |
| E2E smoke（清理后复验） | `node scripts/run-playwright.mjs test e2e/smoke.spec.ts --project=chromium --workers=1 --retries=0` | PASS：50/50；teardown 返回清理计数而非 500 |
| 前端定向单测补充 | 24 个复核关联测试文件（日期/编码/键盘/审批/移动/死信等） | PASS：222/222 |
| E2E 全页面零告警 | `e2e/all-pages-zero-error.spec.ts --project=chromium --workers=2 --retries=0`（前端 `#532` Vite） | PASS：34/34；此前 19 项 Vue `Extraneous non-props attributes` 告警已由 `#532` 修复 |
| E2E 批次 1（移动/审批/恢复/系统/i18n） | `mobile-ops/mobile-smoke/mobile-accessibility/approval-actions/approval-ops/monitor-ops/sprint-list-controls/error-recovery/user-account-ops/theme-control/system-pages/i18n-critical-pages` | 81 通过 / 28 失败；失败均为旧选择器、旧移动 mock 或自审批夹具漂移，见 §4，不计入产品通过 |
| E2E 批次 2（报表/导入/文件/告警路由/租户流/批量开户/设计器） | `reports-ops/excel-import/file-center/file-ops/alert-routing-crud/alert-routing-validation/multi-tenant-and-stream/user-batch-provisioning/runs-and-palette/workflow-designer-controls/data-fidelity/all-pages-zero-error` | 修复前 75 通过 / 36 失败（其中 19 为零告警产品告警，已由 `#532` 修复并单跑 34/34）；其余 17 为过期用例选择器/数据夹具，见 §4 |

## 1.1 前端 42 项本机真实数据与浏览器验收补充

以下使用真实浏览器（Chromium）、真实运行中的后端与真实 PostgreSQL 数据；路由夹具用例只用于控制响应时序/分页数据，不替代接口契约。

| 编号 | 场景与样本 | 结果与证据 |
|---|---|---|
| FE-D01 | 在真实 PG `batch.alert_event` 写入 tx 租户 2026-12-19 当天零点、中午、`23:59:59.999999` 与次日零点 4 行；查询告警列表并下载 Excel | PASS：列表 total=3、命中 `0000/1200/235999`，次日零点排除；Excel 首表 3 行一致 |
| FE-D02 | Chromium `timezoneId=UTC`，设备时间固定 `2026-12-19T16:30:00Z`，移动端作业快捷日期抓取请求参数 | PASS：今天 `2026-12-20..2026-12-20`、昨天 `2026-12-19..2026-12-19`、近 7 天 `2026-12-14..2026-12-20` |
| FE-D03 | 真实 PG 写入文件审计/操作审计 `23:59:59.500`、`23:59:59.999999`、次日零点边界行，调用两类报表导出 | PASS：两类 Excel 均含 `.500` 与 `.999999`，排除次日零点；非法日期阻断由共享解析单测覆盖 |
| FE-D04 | 移动文件页真实输入 `abc_1`、128/129 位、`trace-123`，切换自动/文件名/作业编码/链路 ID 并核对请求参数 | PASS：`abc_1` 自动走 `jobCode`，切文件名走 `fileName`；128 位走 `jobCode`，129 位回退 `fileName`；trace 走 `traceId` |
| FE-D05 | 移动作业搜索 `#9007199254740993`，抓取详情请求路径 | PASS：请求精确为 `/api/console/queries/instances/9007199254740993`，未发生精度截断 |
| FE-D10 | 作业运行列表 mock 一行开始/结束相差 500ms | PASS：实际单元格显示 `500ms`，未四舍五入为 0s |
| FE-D14 | 真实服务响应头（报表/租户配置包）与共享解析单测 | PASS：实测为 ASCII `filename="..."` 且两接口共用 `download.ts`；UTF-8 `filename*` 优先、双字段换序、空格、非法转义由 `download.test.ts` 覆盖 |
| FE-D16 | `check:i18n` + 中英文系统状态页与工具提示 | PASS：无 raw key；zh 工具提示“运维诊断/前往触发器管理/前往 Worker 管理”，en 为“Ops Diagnostic/Open trigger management/Open Worker management”；“查看我的 Worker”分支受角色权限限制，由翻译键与单测覆盖 |
| FE-H01 | 报表中心下载租户配置包：未切换与下载中 A(ta)→B(tx) 切换 | PASS：未切换下载文件名 `tenant-config-package-ta.xlsx`；切换后请求完成但 `downloads=[]`，提示“租户或账号已切换，已取消本次下载”，未出现成功下载提示 |
| FE-H03 | 移动作业列表路由夹具：16 条游标、16 条无游标页码、0 条空态、31 条三页、加载更多失败重试 | PASS：15→16、16 唯一、31 唯一、空态“暂无实例”、失败提示后重试 16 唯一，均无缺行/重复 |
| FE-H04 | 账号列表先发慢失败请求（启用）再立刻切禁用成功请求 | PASS：逆序返回后仍显示新结果（1 行）、无错误态、无残留 loading、无 pageerror；旧请求自身仍弹出一次错误 toast |
| FE-H05 | 账号仅按状态筛选为空 → 空态点击重置 | PASS：清空关键字/状态并回 `pageNo=1`，重置只触发 1 次用户查询且恢复列表 |
| FE-H06 | 账号刷新接口返回 500 | PASS：出现失败 toast，无未捕获 pageerror |
| FE-H07 | 真实 PG 插入 tx 租户 125 条死信，按来源/关键字/trace/状态/来源 ID 查询 | PASS：来源+关键字+trace total=125、第 7 页 5 条、精确 sourceId total=1、NEW total=62、SUCCESS=0、无匹配关键字=0；重试 relatedId 下推与总数由 `RetriesTab.test.ts` 覆盖 |
| FE-H13 | 审批列表 mock 单号，双击通过并双击确认 | PASS：仅 1 次 approve POST；列表刷新到 4 次请求，成功 toast“已通过审批 APR-E2E-H13”保留 |
| FE-H14 | 移动告警路由夹具 120 条/4 页，加载至 120 条后触发可见性轮询 | PASS：120 条唯一，第 101–120 条存在；轮询并行请求页 1–4 各一次，滚动位置 `31611 → 31611` 保持 |
| FE-K01 | 租户列表搜索框 Esc → ↓ → Enter | PASS：租户保持 `system`，无租户写请求、无弹窗/抽屉打开 |
| FE-K03 | 命令面板中用 CDP `imeSetComposition` 组合选词，按 ↓/Enter | PASS：组合输入期间面板保持打开且 URL 不变；取消组合后独立 Enter 正常跳转 `/ops/summary` 一次 |
| FE-K06 | 命令面板主题/语言/单字符偏好与 `Alt+T` | PASS：命令面板出现主题/语言动作并切换语言持久化 `en-US`；单字符偏好写入 `0`；`Alt+T` 切换暗色主题类 |
| FE-V02 | 真实第 2 页实例号精确搜索与部分输入 | PASS：精确 `instanceNo` total=1 命中；前 4 位部分输入 total=0、不返回样本 |

仍未在本次本地逐项做实页/数据签收的 22 项：`FE-D06/D07/D08/D09/D11/D12/D13/D15`（主要依赖 AI 时间/枚举/模板/格式与上传转码，已有定向单测与部分 E2E）、`FE-H02/H08/H09/H10/H11/H12/H15/H16/H17/H18`（主要依赖时序/权限/移动审批/SSE/多租户，已有定向单测）、`FE-K02/K04/K05`（确认框/设计器/多表焦点，已有定向单测与键盘基础流程覆盖）及 `FE-V01`（旧租户失败不覆盖新租户错误态，已有定向单测）。这些项保留为待继续验收，不按通过统计。

## 2. 本轮修复的测试漂移（前端 `#531`）

- `e2e/console-navigation-run-filters.spec.ts`：隐藏子路由（窗口/队列）侧栏高亮改为当前可见父入口 `/governance/calendars`；无独立 `PageHeader` 的调度/治理页改用 URL + 顶栏面包屑断言；命令面板同名候选使用 `.first()`。
- `e2e/keyboard-flow.spec.ts`：`新建队列` 限定到页头 `.hub-tabs-shell__actions`，避免与空态操作按钮重名触发 strict mode。
- `e2e/cross-navigation.spec.ts`：指标卡跳转改为当前「我的待办」`.attention__item` / `.baseline__item` 与最新指标名称；返回按钮改测全局顶栏 `.layout-header .nav-arrow` 并先做页内导航；作业运行状态预填改查 `el-tabs` 选中页签，告警级别预填改查筛选区 MetaSelect 译文。
- `e2e/navigation.spec.ts`：业务引导中心适配内嵌抽屉形态，关闭抽屉后通过 `?onboarding=1` 重新打开。

## 3. 文档站清理与权限

- 内部站构建将指向仓库源码、脚本、e2e 或 `.docsignore` 排除资料的相对链接按来源仓库改写为 GitHub blob/tree 链接，已发布文档与静态资源保留站内相对链接（前端 `#530`）。
- 本机临时 Nginx 四角色/未登录矩阵与浏览器导航可见性已通过；目标环境仍需复核代理 Cookie、导航清单、检索索引及目标 Nginx 配置。

## 4. 已知问题与未验证项

- **E2E 清理端点已修复**：根因是清理 `job_definition` 前未删除引用它的 `job_dependency`（`fk_job_dependency_upstream`），后端 `#1642`（`0ea882b3e`）按 `JOB_DEPENDENCY → JOB_DEFINITION` 顺序清理并同步授权清单；本地重启 orchestrator 后 smoke teardown 清理成功，不再出现 HTTP 500。
- **E2E 遗留学生测试漂移**：批次 1 的 `approval-ops`（自审批用例/确认按钮名）、`mobile-ops`（旧移动 mock 响应形状）、`i18n-critical-pages`/`system-pages`/`error-recovery`/`monitor-ops`/`user-account-ops`/`sprint-list-controls` 仍是旧选择器或旧夹具；批次 2 的 `reports-ops`（旧 `.rp-tab` 与卡片数量）、`alert-routing-*`（列头名变更）、`data-fidelity`、`workflow-designer-controls` 亦为旧 UI 漂移。它们不代表本次改动引入的产品失败，但需后续单独维护 E2E 选择器/夹具后再声称全量 E2E 通过。全页面零告警巡检中的 19 项 Vue 告警是真实产品告警，已由前端 `#532` 修复并复跑 34/34 通过。
- **未在本地签收**：iOS Safari / Android Chrome 真机与物理软键盘、真实外部 AI Provider 并发/429/账单/合规签审、真实企业 IdP、真实 Excel 下载/上传人工复核、目标 Kubernetes/Nginx/PITR/HA 与真人跨班演练。
- 前端 42 项（FE-H01–H18、FE-D01–D16、FE-K01–K06）均有实现与定向单测/构建证据，但仍需按第二阶段联合验收逐项记录真实浏览器、真实数据与目标环境结果；本记录不将自动化通过与逐项业务签收等同。

## 5. 关联记录与 PR

- 前端复核报告更新：`pinpols/batch-console#529`
- 文档站死链清理：`pinpols/batch-console#530`
- E2E 测试漂移修复：`pinpols/batch-console#531`
- 前端 AI 排查按钮属性透传修复：`pinpols/batch-console#532`（`122a9ddd6`）
- 待办与验收总表更新：`pinpols/file-batch-system#1641`
- 后端测试数据清理依赖顺序修复：`pinpols/file-batch-system#1642`（`0ea882b3e`）
