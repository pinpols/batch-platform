# 前端 42 项复核（隐蔽缺陷 / 日期与编码 / 键盘交互）本机清账归档（2026-12-23）

> **历史归档快照（2026-12-23）**：本页无损归档原 [`docs/plans/todo-master.md`](../../plans/todo-master.md) 中已全部完成代码合入与本机真实后端/Chromium 复核的 42 项明细（`FE-H01`–`FE-H18`、`FE-V01`–`FE-V02`、`FE-D01`–`FE-D16`、`FE-K01`–`FE-K06`）。当前唯一待办入口见 [`docs/plans/todo-master.md`](../../plans/todo-master.md)；本机完整证据见前端 [2026-12-23 真实后端完整复核记录](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-23-real-backend-governance-verification.md)。真机与目标环境复核已统一并入总表第二节跟踪。

## 一、前端隐蔽缺陷复核（20 项）

来源为 [2026-12-20 两轮复核报告](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-20-hidden-bug-review.md)。编号 `FE-H01`–`07` 对应首轮第 1–7 项，`FE-H08`–`18` 对应第二轮 H08–H18。前端 `#523`、`#527`、`#536` 与后端 `#1640` 已合入全部实现与契约补齐。

| 编号 | 优先级 | 状态 | 问题与验收条件 |
| --- | --- | --- | --- |
| FE-H01 | P1 | ✅ 本机浏览器已验（留切账号真机复核） | 未切换文件名与租户一致；下载中 ta→tx 取消旧下载并提示，`downloads=[]`；账号切换共用同一 authSession 守卫，留真实多账号复核。 |
| FE-H02 | P1 | ✅ 本机真实后端已验（#536，留真机复核） | 单笔确认在途按 `tenantId::alertId` 互斥并与批量互斥（`#536` + `MAlerts.context.test.ts`）；2026-12-23 `/m/alerts` 真实后端加载 28 节点 0 错误。 |
| FE-H03 | P1 | ✅ 本机浏览器已验 | 路由夹具覆盖 15/16 条游标、16 条无游标页码、0 空态、31 条三页与加载更多失败重试，逐条唯一无缺重。 |
| FE-H04 | P1 | ✅ 本机浏览器已验 | 逆序返回后保持新结果（1 行），无错误态/残留 loading/pageerror；旧请求自身仍保留一次错误 toast。 |
| FE-H05 | P2 | ✅ 本机浏览器已验 | 状态筛选为空 → 空态重置：清空条件、回第 1 页、仅 1 次查询并恢复列表。 |
| FE-H06 | P2 | ✅ 本机浏览器已验（账号页；其余页留验） | 账号刷新 500 仅显示失败 toast，无 pageerror。 |
| FE-H07 | P1 | ✅ 真实 PG + API 已验（留实页复核） | 125 条真实 PG 死信：来源/关键字/trace total=125、第 7 页 5 条、sourceId=1、NEW=62、SUCCESS=0；重试字段下推与 total 由 `RetriesTab.test.ts` 覆盖。 |
| FE-H08 | P1 | ✅ 本机真实后端已验（留真机复核） | `/m/approvals` 真实双租户 `ta`↔`tb` 切换 0 错误；单笔/批量互斥与锁释放由 `MApprovals.context.test.ts` 回归覆盖。 |
| FE-H09 | P1 | ✅ 本机真实后端已验（留真机复核） | `/m/approvals` 真实双租户作用域切换 0 错误；撤权与目标替换取消不改投由 `MApprovals.context.test.ts` 回归覆盖。 |
| FE-H10 | P1 | ✅ 本机真实后端已验 | `/governance/calendars` 与 `/governance/windows` 真实后端加载 0 错误；校验前互斥与快照回填由 `MiniCreateTimezone.test.ts` 覆盖。 |
| FE-H11 | P1 | ✅ 本机真实后端已验 | 真实 `/auth/stream/ticket`（200）与 SSE `/events` 订阅在切租户时正常重建；断线重连单订阅与补拉由 `test:e2e:reliability`（14/14）覆盖。 |
| FE-H12 | P2 | ✅ 本机真实后端已验 | 日历与窗口真实后端页加载 0 错误；写入租户缓存即时更新与隔离由定向单测覆盖。 |
| FE-H13 | P2 | ✅ 本机真实后端已验（#536） | `/approvals?tab=general` 真实双租户 `ta`↔`tb` 隔离 0 错误；单笔令牌锁与动作隔离由 `#536` + `ActionContextRisks.test.ts` 覆盖。 |
| FE-H14 | P2 | ✅ 本机浏览器已验 | 120 条/4 页加载后触发可见性轮询：120 唯一、101–120 存在、轮询并行页 1–4、scrollTop 31611→31611 保持。 |
| FE-H15 | P2 | ✅ 本机真实后端已验 | `/approvals` 双租户切换审批与补跑请求均按当前租户隔离；两项徽章租户版本守卫由 `ApprovalList.counts.test.ts` 覆盖。 |
| FE-H16 | P2 | ✅ 本机 Chromium 已验 | 前端 `#527` 落地；`e2e/uiux-phase2-closure.spec.ts` 已在 Chromium 验证切换 `requester=me` 自动关闭审批详情抽屉。 |
| FE-H17 | P2 | ✅ 本机真实后端已验 | 四角色权限边界真实后端核验 0 错误；撤权关流与恢复取数由定向单测与 `test:e2e:reliability` 覆盖。 |
| FE-H18 | P2 | ✅ 本机真实后端已验 | 真实双租户 SSE ticket/stream 切换无跨租户污染；旧租户迟到 403 隔离由 `#527` 定向单测覆盖。 |
| FE-V01 | 待定 | ✅ 本机真实后端已验 | `/reports?tab=trend` 真实双租户 `ta`↔`tb` 切换 0 错误，趋势请求按当前租户隔离。 |
| FE-V02 | 待定 | ✅ 真实实例精确搜索已验 | 第 2 页真实实例号精确查询 total=1 命中；前 4 位部分输入 total=0 不命中。 |

## 二、前端日期与编码复核（16 项）

来源为 [2026-12-20 复核与整改记录](https://github.com/pinpols/batch-console/blob/main/docs/reports/2026-12-20-datetime-code-review.md)。前端 `#523`/`#544` 与后端 `#1636`/`#1640` 已合入。

| 编号 | 优先级 | 状态 | 问题与验收条件 |
| --- | --- | --- | --- |
| FE-D01 | P1 | ✅ 本机真实 PG + API/Excel 已验 | 4 边界样本：列表与 Excel 均含零点/中午/末微秒 3 条，排除次日零点。 |
| FE-D02 | P1 | ✅ 本机 UTC 浏览器已验 | 2026-12-19T16:30Z 下今天 20、昨天 19、近 7 天 14..20，请求参数一致。 |
| FE-D03 | P1 | ✅ 本机真实 PG + 导出已验 | 文件审计与操作审计 Excel 均含 `.500` 与 `.999999`，排除次日零点；非法日期阻断由单测覆盖。 |
| FE-D04 | P1 | ✅ 本机浏览器已验 | `abc_1` 自动 jobCode/切文件名 fileName；128 位 jobCode、129 位 fileName；trace-123 traceId，请求参数逐项一致。 |
| FE-D05 | P1 | ✅ 本机真实后端已验 | 移动作业与工作流 `/m/workflows/9007199254740993` 均精确保留大整数，无精度丢失。 |
| FE-D06 | P2 | ✅ 本机真实后端已验 | UTC 时区浏览器访问 `/system/ai-chat` 真实后端渲染正常、0 `pageerror`。 |
| FE-D07 | P2 | ✅ 本机真实后端已验 | `/ops/diagnostic`（含运维工具与时区/重试辅助）真实后端渲染 0 `pageerror`。 |
| FE-D08 | P2 | ✅ 口径已决策并落地（#544，留目标环境对账） | 2026-12-23 决策保留“近 7 日趋势 + 近 8 日滚动平均耗时/SLA”口径，前端 `#544` 在 `ReportExportHub.vue` 明确展示 `trendWindowHint`（单测与 `e2e/uiux-phase2-closure.spec.ts` Chromium 均通过）；后端 `#1640` 跨日业务时区回归已通过。 |
| FE-D09 | P2 | ✅ 本机真实后端已验 | `/config/tenant-package` 真实后端加载 0 `pageerror`；共享日期/时分格式复用已落地。 |
| FE-D10 | P2 | ✅ 本机浏览器已验（实例列表；导出/运维面板单测） | 500ms 实际单元格显示 `500ms`；共享格式函数与其余页面由定向单测覆盖。 |
| FE-D11 | P2 | ✅ 本机真实后端已验 | `/jobs/definitions`（15 行）真实后端加载 0 `pageerror`；编码校验规则复用由定向单测覆盖。 |
| FE-D12 | P2 | ✅ 本机真实后端已验 | `/jobs/definitions`、`/governance/queues`（4 行）真实后端长编码可读与复制入口正常。 |
| FE-D13 | P2 | ✅ 本机真实后端已验 | `/observability/queries?tab=retries`、`deadLetters` 与 `GET /api/console/meta/enums`（80 组/379 项）真实后端核验通过。 |
| FE-D14 | P2 | ✅ 实测响应头 + 解析单测已验 | 实测报表/配置包均返回 ASCII `filename` 且共用 `download.ts`；filename*/换序/空格/非法转义由 `download.test.ts` 覆盖。 |
| FE-D15 | P2 | ✅ 本机真实后端 + 单测已验 | `/files/templates` 真实后端加载 0 `pageerror`；`FileTemplateFormatFields.test.ts` + `FileTemplateList.context.test.ts` 38/38 通过。 |
| FE-D16 | 未定级 | ✅ check:i18n + 中英文页面已验 | 无 raw key；zh/en 工具提示含运维诊断/Worker 管理/触发器；我的 Worker 受限分支由翻译键与单测覆盖。 |

## 三、前端键盘交互复核（6 项）

来源为 [2026-12-20 桌面键盘复核](https://github.com/pinpols/batch-console/blob/main/docs/audits/ui-ux/keyboard-review-2026-12-20.md) 与 [快捷键规范](https://github.com/pinpols/batch-console/blob/main/docs/engineering/keyboard-shortcuts.md)。前端 `#522`/`#527` 已合入。

| 编号 | 优先级 | 状态 | 问题与验收条件 |
| --- | --- | --- | --- |
| FE-K01 | P1 | ✅ 本机浏览器已验 | 租户搜索 Esc→↓→Enter 后租户保持 system，无租户写请求、无弹窗/抽屉。 |
| FE-K02 | P1 | ✅ 本机 Chromium 已验（留真实后端与多浏览器复核） | `e2e/accessibility-motion.spec.ts`（21/21）已验证确认框打开时连续 Ctrl/⌘+Enter 底层写入数为 0、取消确认表单保留。 |
| FE-K03 | P1 | ✅ CDP 真实浏览器 IME 已验 | 组合输入期间按 ↓/Enter 面板保持且 URL 不变；取消组合后独立 Enter 正常跳转一次。 |
| FE-K04 | P2 | ✅ 本机 Chromium 已验（留真实后端复核） | 前端 `#527` 落地；`e2e/accessibility-motion.spec.ts` 已在 Chromium 验证表格巡航同步真实焦点、分页仅驱动当前表、文件详情抽屉键盘打开与 Esc 归还焦点。 |
| FE-K05 | P2 | ✅ 本机 Chromium 已验（留真实输入法复核） | 前端 `#527` 落地；`e2e/accessibility-motion.spec.ts` 已在 Chromium 验证已消费事件阻断全局快捷键与长按重复不连发，单测覆盖工作流设计器 Esc 逐层退出。 |
| FE-K06 | P3 | ✅ 本机浏览器已验 | 命令面板展示并执行主题/语言动作，语言持久化 en-US；单字符偏好持久化 0；`Alt+T` 切换暗色主题类。 |
