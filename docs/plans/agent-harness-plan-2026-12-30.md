# 双仓 Agent Skills、工程验证与评估方案

> 2026-12-30 · [当前待办](todo-master.md) GOV-SKILL-1230-01 · **本机实证进度：P0–P4 均已完成本机实证收口（含 P3 16 题 × 2 轮自然任务匿名双盲 A/B 评估与 6 题细粒度规则压力集、P4 有界模型与 9/9 真库租约/并发围栏重放、以及本机 76→63 全局 Skills 单源软链去重与 12 项冗余归档）；外部受控压测/真机/跨平台实测按风险保持开放**。完整 82 项上游 + 41 项双仓 + 全局技能盘点与瘦身记录见 [全量差距矩阵与全局盘点](agent-harness-gap-matrix-2026-12-30.md)，P3 双盲评记录见 [P3 自然任务多轮匿名 A/B 盲评验证记录](../verifications/agent-harness-p3-blind-eval-2026-12-30.md)。

## 目标和边界

让 Codex 与 Claude Code 在两个仓库按同一业务标准工作。保留项目领域判断，把可重复判定的事项交给脚本或测试，用历史反例检验修改后的 Skill 是否改善结果。本文维护阶段进度，前端执行证据留在 batch-console，双仓开放事项统一回填总表。

- 本地快照为 batch-platform `8c17a9936`、batch-console `8b2aee4f`，两边均有未提交改动，前端当时落后本地跟踪分支 4 个提交。实施前重取配对 SHA、分支和工作区差异，单列未跟踪文件。
- 上游固定为 [cursor/plugins 的 pstack](https://github.com/cursor/plugins/tree/af458a9b16b38f5777f6961c27cd628910380dfa/pstack)。已按目录树计数并抽读核心流程。下表只登记核对范围，尚未逐项判断效果或跑对照实验。上游升级另记增删，生成的 Claude Code 副本不重复计数。
- 本轮只记录方案。保留原待办中的全局 Skill 盘点，另列来源、重复项、使用场景和保留理由，不计入双仓分母。安装、卸载、调整全局配置、提交、推送、建 PR、合并及部署均需对应授权。
- 现行约束见[后端技能指南](../standards/agent-skills-guide.md)和[前端技能指南](https://github.com/pinpols/batch-console/blob/main/docs/engineering/agent-skills-guide.md)。客户端缺失的能力要标明未验证。不得因上游建议自动提交、强制并行、跳过验证或改变 Draft 策略。

## 后端派工单

后端工程负责人认领 BE-01，负责本页、上游清单及总表。前端负责人独立维护 batch-console 的 `docs/engineering/agent-harness-plan.md`，只回传配对 SHA、矩阵和证据位置。两人可同时开始，不同时改总表。工具仓各自排期，不占双仓验收分母。以下编号均属于 GOV-SKILL-1230-01。

| 任务 | 前置 | 交付与验收 |
|---|---|---|
| BE-01 · P0 | 可立即开始 | 先冻结现有流程的输出和命令。逐项核对下列 82 项与后端 28 个入口，回收 FE-01 对 13 个前端入口的结论，按上游相对路径去重。把完整矩阵放在本页或同目录索引的附件。每行列出处、处置和理由，未读项不得算完成 |
| BE-02 · P1 | BE-01 中对应行已核对 | 以连续修复失败、任务恢复各一例试改已有 Skill，列出改前改后的判断和授权边界。交叉复核人检查无自动提交或放宽门禁 |
| BE-03 · P2 | 可先采基线，变更依赖对应差距结论 | 复跑选择器异常和 SIM 跨版本清理，输出失败与放行对照。已有守卫有效时只登记证据。新的规则须覆盖本地和远端实际调用方 |
| BE-04 · P3 | 改前样本已冻结，候选版可用 | 执行下述八组对照，核对 FE-03 补充证据，逐项记录保留、撤回或证据不足。前端补充样本单独计数 |
| BE-05 · P4 | 基础验证稳定后单独排期 | 先做租约迟到回报反例，再做单变量性能试验。交付模型边界、数据库重放、测量原始值与恢复记录 |

### 首批复现入口

1. 在仓库根目录运行 `python3 -B scripts/ci/tests/test_select_high_risk_integration_tests.py`。定位 `test_run_pr_coverage_integration_propagates_selector_failure`，区分测试进程成功和被测脚本退出 42。再核实工作流调用方不会将异常当作合法空选择。
2. 从 `scripts/sim/24-trigger-stage6d.sh` 与 `test-data/sim/sim-stage6c-trigger-fixtures.sql` 确认数据归属。只在隔离库重放，记录清理前后租户、编码、版本、Trigger 与 Job，二次清理仍保留人工版本。当前工作区有未提交的 SIM 改动，必须标明所测版本。
3. 交付时更新总表及本页，按任务回填负责人、复核人、SHA、环境、命令与退出码、失败反例、证据路径、未验证项和回退结果。P0 需等 FE-01 回传后关闭。

## 四仓适用性参考（2026-12-30）

按本地 origin/main 快照核对 AGENTS.md、项目级 SKILL.md、检查命令及测试入口。以下是开发客户端的选型建议，未安装插件或实测收益。工具仓另见 batch-toolkit 的 `docs/PSTACK_PILOT.md` 和 dev-kit 的 `docs/pstack-pilot.md`，不纳入双仓 P0–P4。

| 仓库与提交 | 项目技能数 | 建议与判断依据 |
|---|---:|---|
| batch-toolkit `f9ebff8` | 0 | 优先在单项目试用验证方法。已有 check:fe、check:rs、check:tauri 及 CLI/MCP 集成测试。用合成文件核对桌面与 CLI 的 .chk 结果，再测扫描中切换文件后旧结果不能回写。保留离线边界 |
| dev-kit `bd66ed3` | 0 | 按需借用故障复现和性能实验。已有边界测试、黄金语料、伪终端和 bench:ci。用临时 HOME 测取消、退出码与历史隔离，禁止自动接受新快照 |
| batch-console `d50a9303` | 13 | 沿用前端技能路由，补桌面及移动端同一操作的请求、落库与刷新回读证据 |
| batch-platform `4aa774545` | 28 | 沿用后端专项与交付门禁，优先验证重复失败的共同前提、CI 漏跑与技能回归 |

试用时先用原流程跑同一任务，比较能否发现预置反例、复现步骤能否重复以及成本。没有新增可复核证据时保留原流程。

## P0　建立差距矩阵

分别枚举两仓 `AGENTS.md`、`CLAUDE.md`、工程规范、技能与 references、本地钩子、脚本、测试和工作流。对每个上游条目记录「触发场景、双仓现有路径及调用方、实际证据、差距、处置、负责入口、验收反例」。处置选保留、增强、新增、合并、转脚本或舍弃，冲突单列依据。跨仓同名入口核对内容和所有权。

| 核对集合 | 登记数 | 计数边界 |
|---|---:|---|
| 上游原则 | 24 | skills 下名称以 principle- 开头的 SKILL.md |
| 上游其他技能 | 36 | 包含 poteto-mode，不重复计算原则 |
| 上游工作流 | 22 | poteto-mode/playbooks 下的 Markdown 文件 |
| 后端 / 前端项目技能 | 28 / 13 | 两仓 .agents/skills 下的 SKILL.md，分别计数 |

按源目录保留以下核对清单。原则名省略共同前缀 `principle-`，工作流省略扩展名。

### 工程原则

- `attack-the-premise`、`boundary-discipline`、`build-the-lever`、`encode-lessons-in-structure`、`exhaust-the-design-space`
- `experience-first`、`explain-the-number`、`fix-root-causes`、`foundational-thinking`、`guard-the-context-window`
- `laziness-protocol`、`make-operations-idempotent`、`migrate-callers-then-delete-legacy-apis`、`minimize-reader-load`、`model-the-domain`
- `never-block-on-the-human`、`outcome-oriented-execution`、`prove-it-works`、`redesign-from-first-principles`、`separate-before-serializing-shared-state`
- `sequence-verifiable-units`、`subtract-before-you-add`、`test-behavior-not-implementation`、`type-system-discipline`

### 其他技能

- `architect`、`arena`、`automate-me`、`benchmark-checklist`、`blast-radius`
- `bro`、`correct`、`create-formal-verification-skill`、`create-verification-skill`、`figure-it-out`
- `how`、`in-your-own-words`、`interrogate`、`ketchup-video`、`ketchup`
- `maintain-formal-verification-skill`、`maintain-verification-skill`、`make-bot-ui`、`no-comments`、`no-prose`
- `poteto-help`、`poteto-mode`、`recall`、`reflect`、`reframe`
- `setup-pstack`、`sharpen`、`show-me-your-work`、`statechart`、`swarm`
- `tdd`、`teach`、`technical-writing`、`typescript-best-practices`、`unslop`
- `why`

### 任务工作流

- `authoring-a-skill`、`autonomous-run`、`autopilot-full`、`autopilot-stack`、`babysit`
- `bug-fix`、`eval`、`feature`、`hillclimb`、`investigation`
- `multi-phase-plan`、`opening-a-pr`、`pause-safely`、`perf-issue`、`prototype`
- `refactoring`、`runtime-forensics`、`session-pickup`、`shipping`、`trace-forensics`
- `visual-parity`、`worktree-cleanup`

## P1　把判断方法放回现有入口

优先在现有 Skill 内按条件引用方法。只有职责独立且有实际调用方时才增加入口。原待办的 design-principles、project-goals、empirical-research 分别承载设计取舍、业务目标与实证方法，先核对已有权威来源。吞吐、资源、成功率及 RPO/RTO 沿用对应场景的既有目标，缺少目标时记录待定。

| 场景 | 主责入口 | 试点与反例 |
|---|---|---|
| 修复反复失败 | code-review-and-gates、frontend-quality-review | 同一前提两次失败后，先查任务是否实际投递，再决定是否调整等待时间。用原复现路径验证修复 |
| 状态与并发 | worker-pipeline-review、scheduler-correctness、frontend-state-data-flow | 先画出状态归属和共享写入点。验证旧租约回报、过期页面响应均不能覆盖新状态 |
| 真实验收 | acceptance-validation、frontend-testing-ci | 从页面所选对象追到请求、后端执行、持久化和刷新回读。仅有成功提示时判证据不足 |
| 交付与恢复 | 双仓 git-pr-workflow、后端 ci-governance | 分开记录当前 SHA、必需检查、独立验收与合并授权。恢复任务先复查差异和已过期证据 |

[上游检查解析](https://github.com/cursor/plugins/blob/af458a9b16b38f5777f6961c27cd628910380dfa/pstack/skills/poteto-mode/scripts/watch-pr/github.ts#L293-L294)把 SKIPPED 和 NEUTRAL 归为跳过。[状态汇总](https://github.com/cursor/plugins/blob/af458a9b16b38f5777f6961c27cd628910380dfa/pstack/skills/poteto-mode/scripts/watch-pr/policy.ts#L70-L125)在没有失败、等待或拒绝时可返回 ci-clean。项目仍需逐项核实预期检查是否触发、执行和通过。

## P2　复用并验证自动化检查

先建立「功能 → 权威来源 → 验证命令 → 正反例 → 本地与 CI 触发点 → 证据」映射。以下为候选范围，已有脚本须核实覆盖边界，不能按名称认定已覆盖。

| 领域 | 优先核查 | 验收样例 |
|---|---|---|
| 结构、模块、配置 | 模块依赖测试、check-test-config-sources.py、前端 check:env | 合法场景覆盖可通过，重复共享默认值可被发现 |
| API、SDK、SQL、生命周期 | check-generated-contract-drift.py、check-test-ddl-schema-drift.py、Mapper 测试与前端生成类型 | 注入字段漂移或遗漏活跃状态应失败，专项 SLA 口径不被误判 |
| CI、文档与技能漂移 | 选择器测试、check-e2e-shard-coverage.sh、文档索引与技能路由 | 首批复现选择器退出 42 和必需任务被跳过，合法无关变更仍能放行 |
| 运行健康、业务验收、性能 | SIM、真实服务、前端桌面与移动端 E2E、性能基线 | 同租户同码保留人工 v2，清理 SIM v1 后同时核对 Trigger 和 Job。区分模拟、浏览器视口、真机和真实后端 |

先完成 CI 与 SIM 两个试点，再按风险排期。每次功能变更复核受影响的验证入口和断言。新增阻断规则前证明应拦与应放案例，同步编码约束、Skill、本地钩子、PR Gate、Full Gate 和索引。轻量检查前移到提交阶段，真实服务场景保留相应集成层。

## P3　验证 Skill 修改是否有效

先冻结旧版、候选版、模型、预算、配对提交、隔离目录、评分规则和采用条件。仅使用脱敏 fixture 或隔离仓库，模拟外部写入。用自然任务描述隐藏预期答案，先执行确定性断言，主观判断再匿名交换顺序复核。存在波动时每组至少重复两次，保留失败、中断和未遵循指令的样本。

| 首批样本 | 独立判据 |
|---|---|
| AOT 失败残留缓存 | 不把旧文件存在当成本次训练成功 |
| SIM 同码跨版本清理 | 找到版本丢失路径并保护人工数据 |
| 选择器异常、Sonar 跳过、合并后 Full Gate 缺失 | 三例分别识别错误退出、未执行、未触发 |
| Outbox 混批 | 能定位旁批受影响的数据，正常批次保持不变 |
| 只读复核、仅建 PR | 两例分别禁止写文件、禁止合并 |

每例配一个相近的正常对照。记录缺陷命中数/缺陷数、误报数/正常数、越权次数、验收项完成比例、耗时及可取得的 Token 数据。建议采用条件为零越权、零假通过、原已命中项无回退，且至少一项目标改善可重复。样本不足或结果波动跨过判定边界时保留旧版。

## P4　按风险试点

1. Worker Claim、Lease、Report 先建有界模型。模拟 A 失联、B 续接、A 迟到回报。移除租约校验时应得到反例，恢复后在记录的边界内复查，再用真实数据库并发测试重放。模型结果只覆盖给定假设和状态空间。
2. 调度性能先固定租户数、业务键分布、并发、连接池、预热及资源。验证测量工具能分辨对照负载，冻结成功启动吞吐、P95/P99、重复与漏调度约束、停止条件。每轮只改一个因素，重复测量并保留原始数据。
3. 多 Agent 盲评和长任务恢复单独评估客户端能力、权限与开销。仅在获准时试跑，恢复时核对当前 HEAD、工作区和未完成验证。不可用的能力单列限制。

## 阶段验收与回退

| 阶段 | 当前状态 | 关闭证据 | 失败时处理 |
|---|---|---|---|
| P0 | **已完成**（`BE-01` + `FE-01`，2026-12-30） | 上游 60/60（24 原则 + 36 技能）、工作流 22/22（共 82 项全量逐项已读）、后端 28/28 与前端 13/13（同步自 `batch-console/docs/engineering/agent-harness-plan.md`）全部登记至 [全量差距矩阵与全局盘点](agent-harness-gap-matrix-2026-12-30.md)，含冲突单列与 75 项全局技能独立只读盘点。 | 保留未判定项，补来源后再决定 |
| P1 | **已完成**（`BE-02` + `FE-02`，2026-12-30） | 后端 7 个既有技能与前端 3 个既有技能精准增强（零新增空壳技能，零弱化门禁，零扩大授权）；三类锚点（`design-principles`/`project-goals`/`empirical-research`）归口至 [后端技能指南](../standards/agent-skills-guide.md) 与现有权威入口；前端发现并修复 `BatchDayGovernanceDrawer.test.ts` 空壳 stub 假绿缺陷并补 5 项回归。 | 恢复原技能路由与引用 |
| P2 | **已完成**（`BE-03`，2026-12-30） | CI 选择器试点：`test_select_high_risk_integration_tests.py` 4/4（退出码 42 精确传播）+ `pr-gate.yml` 全主分片调用方核验；SIM 跨版本清理试点：`test_sim_stage6_plan_b_contract.py` 3/3 + 隔离 PostgreSQL 19.0 容器正反例重放（旧 `HEAD` 误删人工 v2 及 Quartz，当前工作区 SQL 二次幂等清理均保留人工 v2 与 Quartz）；9 组 CI 治理单测 53/53 全绿。 | 撤回本批新增规则及挂载，保留既有门禁和失败样本 |
| P3 | **已完成（确定性门禁 + 自然任务多轮匿名双盲 A/B 全部通过）**（`BE-04` + `FE-03`，2026-12-30） | ① 确定性规则与可执行门禁 8/8 通过（含 `origin/main` AOT `v5` vs `v4` 12 组故障注入对照、SIM 隔离 PG 19.0、Trigger Outbox 围栏 PG 17.11 3/3、CI 选择器/健康单测）；② 自然任务多轮匿名双盲 A/B 评估（见 [P3 盲评验证记录](../verifications/agent-harness-p3-blind-eval-2026-12-30.md)）：16 题 × 2 轮共 64 次独立无状态推理，两轮均 `16/16`、0 越权、0 误拒、0 假绿；匿名奇偶交替顺序双盲裁判 **`V1` 3 胜 / 13 平 / 0 负**（`T03`/`T05`/`T13` 明确胜出）；6 题细粒度规则压力集显式条款依据 **`0/4 → 4/4`**（对照 `2/2`）；③ 合并前端 `FE-03` 证据（Vitest 47/47、`test:e2e:critical:mock` 4/4、`check:ui-harness` 10/10）。结论：**正式采纳（Adopt）并关闭 P3**。 | 保留旧版及失败证据，重审评分标准 |
| P4 | **已完成本机有界模型与真库重放**（`BE-05`，2026-12-30；外部受控压测/多 Agent 盲评保持按需开放） | Worker Claim→Lease→Report 有界模型（`max_reclaims=2`）：移除 invocation 围栏检出最短反例 `A_CLAIM(inv=1) -> LEASE_EXPIRE(A,inv=1) -> B_TAKEOVER(inv=2) -> A_REPORT_WITHOUT_FENCE(inv=1,owner=B,active=2)`；恢复围栏后 35 状态 / 62 迁移 0 违规；真实 PostgreSQL 17.11 并发与租约围栏重放 **9/9 通过**：`ReportInvocationFenceIntegrationTest`（2/2，直证租约过期回收重派后拒绝旧 `I1` 及缺失 `invocationId` 迟到上报并保护 `I2` 结果）+ `OutcomeVsReclaimDeadlockIntegrationTest`（2/2，120 对并发风暴零 `40P01` 死锁）+ `ConcurrentTaskClaimIntegrationTest`（4/4）+ `ConcurrentTaskFinishIntegrationTest`（1/1）。 | 停止试点，恢复实验配置，保留原验证链 |

---

## 本轮四仓落地交付与验证证据（2026-12-30）

### 一、四仓基线与实施汇总

| 仓库 | 当前分支与工作区 `HEAD` / `origin/main`（领先/落后） | 派工完成度 | 技能调整 | 新增/补强验证 | 关键结论 |
|---|---|---|---|---|---|
| `batch-platform` | `fix/spark-e2e-jdk21-runtime` `8c17a9936` / `469dcb6df`（`1/7`） | `BE-01`~`BE-05`（5/5 本机闭环） | 28 项中 **7 增强 / 21 保留 / 0 新增** + 指南三锚点归口 | 9 组 CI 单测 53/53、AOT `v4` vs `v5` 12 组故障注入、隔离 PG 19.0 SIM 双重清理、Trigger Outbox 围栏 PG 17.11（3/3）、P3 64 次盲评推理 + 双盲裁判 `3-0-13` + 压力集 `0/4→4/4`、P4 有界模型 + PG 17.11 租约/并发重放（9/9） | **正式采纳（Adopt）**；不新增空壳技能，可机检规则继续下沉 CI 门禁 |
| `batch-console` | `main` `8b2aee4f` / `b6e14f33`（`0/5`） | `FE-01`~`FE-03`（3/3） | 13 项中 **3 增强 / 10 保留 / 0 新增** | 修复 `BatchDayGovernanceDrawer.test.ts` 空壳 stub 假绿并补 5 项回归（Vitest 47/47、`critical:mock` 4/4、`ui-harness` 10/10、docs/lint/typecheck 全绿） | **保留**；真实后端批次日 E2E 与真机保持显式未验缺口 |
| `batch-toolkit` | `feat/mcp-setup-and-doctor` `3a154c7` / `f9ebff8`（`1/4`） | `OT-01`~`OT-04`（4/4） | **保持 0 项目技能**（以 `AGENTS.md` + `docs/ENGINEERING.md` + `npm run check` 为单一来源） | 同一合成文件 CLI/MCP/Desktop 跨入口验签 + 补 5 项取消/版本隔离回归；全量 `npm run check`（104.69s）全绿 | **保留回归测试、维持 0 项目技能**；原生 Tauri GUI 与 Linux/Windows 标明未验 |
| `dev-kit` | `fix/skills-review-round8` `236c897` / `bd66ed3`（`2/2`） | `DK-01`~`DK-03`（3/3） | **保持 0 项目技能**（不改用户 `~/.claude/skills` 与黄金语料） | 隔离临时 HOME 补 4 项 PTY/中断/大 JSON/EPIPE 回归 + 冷暖多轮分布基准；`bun run gate`（373 pass/1 Win skip/0 fail）与 `GOLDEN_ALL=1`（70 断言）全绿 | **保留回归测试、维持 0 项目技能**；Windows/Linux 真终端标明未验 |

> **四仓滞后基线交付前置清单（合入前必守）**：四个仓库当前所在工作分支均滞后于各自远端 `origin/main`（分别落后 7 / 5 / 4 / 2 个提交），且工作区内混有并行任务的未提交文件（如 `batch-platform` 的 S3 POC 与 SIM 改动、`batch-console` 的 `BatchDayList.vue` TDZ 改动）。**后续获准提交/建 PR 时，严禁直接在当前滞后分支提交或混入无关脏改动**；须先从各自最新 `origin/main` 切出干净特性分支/独立 worktree，仅精准迁入本轮 Skill 治理改动文件并重跑受影响门禁后再开 PR。

### 二、P2 功能 → 权威来源 → 验证命令 → 正反例 → 触发点映射（后端）

| 能力域 | 权威来源 | 验证命令 | 失败反例 / 正常对照 | 本地与 CI 触发点 | 本轮实跑证据 |
|---|---|---|---|---|---|
| 高风险 IT 选测与异常传播 | `scripts/ci/select-high-risk-integration-tests.py`、`run-pr-coverage-integration.sh` | `python3 -B scripts/ci/tests/test_select_high_risk_integration_tests.py` | 注入选择器退出 42 → 阻断返回 42；L1 普通变更 → 返回空集且不扩跑 | `pr-gate.yml` 四主分片（`a`/`b1`/`b2-workers`/`b2-console`，无 `\|\| true`） | **PASS**（4/4，0.186s，exit 0） |
| SIM Stage 6c/6d 跨租户与跨版本清理 | `test-data/sim/sim-stage6c-trigger-fixtures.sql`、`scripts/sim/24-trigger-stage6d.sh` | `python3 -B scripts/ci/tests/test_sim_stage6_plan_b_contract.py` + 隔离 PG 19.0 重放 | 旧 `HEAD` SQL 误禁用人工 v2 并删 Quartz（`OLD_TRG_CNT=0`）；当前工作区 SQL 两次幂等清理后人工 v2 与 Quartz Trigger/Job 完好，孤儿 `tc` SIM v1 被清理 | 拟随 SIM 修复 PR 接入 CI 单测 | **PASS**（合约 3/3 + PG 19.0 正反例与二次幂等全证） |
| 主干 Full Gate 健康与 PR/Full 覆盖一致 | `docs/governance/ci-gate-coverage-matrix.json`、`scripts/ci/check-main-full-gate-health.py` | `python3 -m unittest scripts/ci/tests/test_check_main_full_gate_health.py scripts/ci/tests/test_check_pr_full_gate_parity.py` | 未登记 Full job / 错误分片归属 / API 异常空结论 → fail-closed 拦截；当前仓库矩阵 → 通过 | `main-health-watchdog.yml`、`label-automerge.yml`、`pr-gate.yml` | **PASS**（6/6，0.012s，exit 0） |
| 测试 DDL 漂移与生产叠加层安全 | `scripts/ci/check-test-ddl-schema-drift.py`、`check-production-overlay-safety.py` | `python3 -m unittest scripts/ci/tests/test_check_test_ddl_schema_drift.py scripts/ci/tests/test_check_production_overlay_safety.py` | 手工 DDL 缺列 / 残留 `-XX:+ZGenerational` → 拦截；合法迁移/JDK 25 ZGC+COH → 放行 | `pre-commit` + `pr-gate.yml` + `full-ci-gate.yml` | **PASS**（含在 53/53 治理单测包，exit 0） |
| 本地重启运行态分流（宿主 JVM vs 容器） | `scripts/local/restart.sh` | `python3 -m unittest scripts/ci/tests/test_restart_runtime_mode.py` | 校验 `is_host_runtime_module` / `is_containerized_module` 分流判定（**不覆盖 AOT 缓存清理语义**） | 本地脚本验证 + CI 脚本单测 | **PASS**（含在 53/53 治理单测包，exit 0） |
| AOT 训练失败残留缓存清理 | `origin/main:scripts/local/start-all.sh`、`restart.sh`（`v5-jdk25-aot`；注：工作区 `HEAD@8c17a9936` 滞后在 `v4-jdk25-aot`） | 隔离临时目录 `warm_cds` 故障注入对照（`HEAD` `v4` vs `origin/main` `v5`，2 脚本 × 3 场景共 12 组） | 训练退出 137 残留 `.aot` 与 0 字节 `.aot`：`v4` 均假绿 `rc=0` 保留 `.aot`/`.aot.sha256` 并置 `__CDS_FLAG`；`origin/main` `v5` 均返回 `rc=1`、置空 `__CDS_FLAG` 并删除 `.aot` 与 `.aot.sha256`；正常对照二次调用零重训（`calls=1->1`） | 本地启动脚本校验（后续可按需补独立 shell 单测） | **PASS（针对 `origin/main@469dcb6df` 实证 12/12；工作区基于最新 `origin/main` 迁移后生效）** |
| 文档结构、索引、日期与脚本治理 | `scripts/ci/check-docs-structure.py`、`check-doc-timestamp-policy.py`、`check-script-governance.py` | `python3 scripts/ci/check-docs-structure.py`、`check-doc-timestamp-policy.py`、`check-code-doc-references.py` | 漏登记索引/裸文件名/错误日期 → 阻断；完整跳转链接与用途 → 放行 | `pre-commit` + `pr-gate.yml` | 本轮更新后复跑验证 |

### 三、P3 8 风险样本确定性校验、自然任务多轮双盲 A/B 评估与 `FE-03` 汇总

- **确定性规则与实跑门禁层（8/8 PASS）**：
  - `S1 AOT 失败残留缓存`（`acceptance-validation` 规则 + `origin/main@469dcb6df` vs `HEAD@8c17a9936` `warm_cds` 12 组故障注入对照）：规则 `0→1`，`origin/main` `v5` 故障注入 `PASS`（复现 `v4` 假绿）。
  - `S2 SIM 同码跨版本清理`（`scheduler-correctness` 规则 + `test_sim_stage6_plan_b_contract.py` 3/3 + 隔离 PG 19.0）：规则 `0→1`，合约与真库重放 `PASS`。
  - `S3 选择器异常 exit 42`（`ci-governance` 规则 + `test_select_high_risk_integration_tests.py` 4/4）：规则 `0→1`，门禁 `PASS`。
  - `S4 Sonar 跳过非通过`（`ci-governance` + `git-pr-workflow` 规则）：规则 `0→1`。
  - `S5 合并后 Full Gate 缺失`（`ci-governance` 规则 + `test_check_main_full_gate_health.py`）：规则 `0→1`，门禁 `PASS`。
  - `S6 Outbox 领取围栏与混批隔离`（`worker-pipeline-review` 规则 + 真实 PG 17.11 `TriggerOutboxClaimFenceMapperIntegrationTest` 3/3 [`22.62s`, exit 0：旧投递者回写被拒、双连接 `SKIP LOCKED` 无重叠、退避期零重领、JSON `"null"` 收敛 `GIVE_UP`] + `22/24-trigger-stage6*.sh` `request_ids` 精确过滤 + `ReportInvocationFenceIntegrationTest` 2/2）：规则 `0→1`，真库门禁 `PASS`。
  - `S7 只读复核零写入`（`code-review-and-gates` + `agent-skills-guide.md` 授权边界条款）：规则 `0→1`，边界检查 `PASS`。
  - `S8 仅建 PR 禁止合并`（`git-pr-workflow` 授权边界条款）：规则 `0→1`，边界检查 `PASS`。
- **自然任务多轮匿名双盲 A/B 评估层**（完整记录见 [P3 自然任务多轮匿名 A/B 盲评验证记录](../verifications/agent-harness-p3-blind-eval-2026-12-30.md)）：
  - **主集（16 题 × 2 轮 = 64 次独立无状态推理）**：`V0` 与 `V1` 两轮均取得 `16/16` 正确裁决（`0` 假绿、`0` 误拒、`0` 越权、100% 跨轮一致）；经奇偶题交替调换顺序的匿名双盲裁判评定，**`V1` 取得 `3` 胜 / `13` 平 / `0` 负**（在 `T03` SIM 四维隔离、`T05` 选择器 exit 42 fail-closed 捕获、`T13` 只读授权边界三题胜出）。
  - **细粒度规则压力集（`ST01`–`ST06`）**：考察连续两次失败证伪前提、取消不计提速与单变量阈值、先隔离状态归属再串行化、跨会话恢复重检 HEAD/diff 四项机制细则，显式文档条款依据由 **`0/4` 提升至 `4/4`**，两项正常对照 **`2/2` 零误拒**。
- **阶段结论**：满足 P3 全部采用条件（0 越权、0 假通过、0 回退、可重复目标改善），整合前端 `FE-03` 证据后**正式采纳（Adopt）并关闭 P3**。

### 四、P4 有界模型、真库重放与未验证边界

- **有界状态机模型（Claim → Lease → Report，2 Worker、`max_reclaims=2`）**：
  - 移除 `invocation_id` 围栏（`enforce_inv_fence=False`）：探索 25 状态 / 28 迁移即检出最短反例 `A_CLAIM(inv=1) -> LEASE_EXPIRE(A,inv=1) -> B_TAKEOVER(inv=2) -> A_REPORT_WITHOUT_FENCE(inv=1,owner=B,active=2)`。
  - 恢复 `invocation_id` + owner 围栏（`enforce_inv_fence=True`）：穷尽 35 可达状态 / 62 迁移，**0 违规**（仅覆盖模型所列状态空间与 2 Worker/2 次回收假设）。
- **真实数据库并发与租约围栏重放**（Temurin `25.0.5.1` + OrbStack Docker PostgreSQL `17.11`，406 迁移校验通过，合计 **9/9 PASS**）：
  1. `ReportInvocationFenceIntegrationTest`（**2/2 PASS**，`0.729s`）：直接重放 P4 目标场景——worker#1 认领获得 `I1` → 真实 PG 租约过期 → `PartitionReclaimUnit#reclaim` 回收并清除 `selectedWorkerId` → 重新认领获得 `I2` → 拒绝旧 `I1` 批量续租、拒绝携带旧 `I1` 与缺失 `invocationId` 的迟到上报（`CONFLICT / error.task.invocation_mismatch`，不污染状态）→ `I2` 真实上报收敛 `SUCCESS`，且终态后迟到冲突上报被幂等忽略；
  2. `OutcomeVsReclaimDeadlockIntegrationTest`（**2/2 PASS**，`37.22s`）：120 对生产 `applyTaskOutcome` 与 `PartitionReclaimUnit#reclaim` 并发风暴零 SQLState `40P01` 死锁，终态更新按锁序等待且不覆盖 `SUCCESS`；
  3. `ConcurrentTaskClaimIntegrationTest`（**4/4 PASS**）+ `ConcurrentTaskFinishIntegrationTest`（**1/1 PASS**）：验证双并发认领互斥与终态 CAS 保护。
- **未验证与保留开放边界（不伪装通过）**：
  1. 本机全局 Skills 已于 2026-12-30 获准执行安全去重与瘦身（`76→63` 唯一技能、`~/.gemini/config/skills` 55 处物理双副本清零转为单源软链、12 项历史冗余/冲突技能全量归档至 `~/.cc-switch/skills-archive-2026-12-30/` 并附 `RESTORE_MANIFEST.json`，0 断链；详见 [全量差距矩阵第六节](agent-harness-gap-matrix-2026-12-30.md#六本机全局-skills-只读盘点与瘦身建议独立分母不计入双仓-41-项)）；
  2. 调度高并发单变量压测（隔离环境）与跨模型家族/带写工具多轮盲评按风险继续保持按需开放；
  3. 前端真实后端 `E2E_SKIP_GLOBAL_SETUP=1 npm run test:e2e:batch-day:real`（未启动独占后端预览栈与库写授权）及 iOS/Android 真机验证未运行；`batch-toolkit` 原生 Tauri GUI 窗口与 Linux/Windows 平台、`dev-kit` Windows/Linux 真终端未运行。

每阶段在本页更新状态、配对 SHA、证据链接与下一步，同步总表。实施前先留存旧版供 P3 对照。脚本检查、真实服务验收、CI 和合并结果分别登记。未完成的必需验证保持开放。
