# 双仓 Agent Skills 全量差距矩阵与全局盘点（2026-12-30）

> 归属任务：[当前待办](todo-master.md) `GOV-SKILL-1230-01` · 主实施方案：[双仓 Agent Skills、工程验证与评估方案](agent-harness-plan-2026-12-30.md)
> 上游固定基线：`cursor/plugins@af458a9b16b38f5777f6961c27cd628910380dfa/pstack`（82 项全量逐项已读：24 项工程原则 + 36 项其他技能 + 22 项任务工作流；零未读项）
> 双仓快照：`batch-platform` HEAD `8c17a9936`（`origin/main` `469dcb6df`，28 个项目技能） · `batch-console` HEAD `8b2aee4f`（`origin/main` `b6e14f33`，13 个项目技能）

---

## 一、上游 `pstack` 24 项工程原则逐项对照（24/24）

| # | 上游相对路径 | 触发场景 | 双仓现有路径与调用方 | 实际证据 | 差距 | 处置 | 负责入口 | 验收反例 |
|---|---|---|---|---|---|---|---|---|
| 1 | `skills/principle-attack-the-premise/SKILL.md` | 同一前提两次修复仍未通过同一门禁 | `code-review-and-gates`、`frontend-quality-review` | 此前只有“查根因”，未明确“两次失败后证伪共同前提”闸门 | 缺少显式两次失败止损与前提检验规则 | 增强 | `code-review-and-gates`、`frontend-quality-review` | 两次调整超时仍失败时，须先核实任务/请求是否实际投递 |
| 2 | `skills/principle-boundary-discipline/SKILL.md` | 系统边界校验与内部信任边界 | 双仓 `AGENTS.md`、`coding-conventions.md`、`code-review-and-gates` | 后端 `AGENTS.md` 已明文规定“外部输入入口校验、内部传已确认值” | 基本对齐，无新增技能需求 | 保留 | 双仓 `AGENTS.md` | 内部私有方法重复做空泛校验或跨进程边界漏校验 |
| 3 | `skills/principle-build-the-lever/SKILL.md` | 非琐碎重复检查或批量改造 | `scripts/ci/`、`scripts/local/`、`ci-governance` | 双仓已有大量可重跑 Python/MJS 守卫脚本 | 已有充分落地 | 保留 | `ci-governance`、`script-sql-governance` | 手工反复核对可通过脚本固化的契约项 |
| 4 | `skills/principle-encode-lessons-in-structure/SKILL.md` | 重复纠偏规则下沉至代码/门禁 | 双仓 `AGENTS.md`（三层防线对齐）、`ci-governance` | 后端 `pre-commit` 52 项 + PR/Full Gate、前端 `verify-governance.sh` | 已有强闭环 | 保留 | `ci-governance`、`frontend-engineering-governance` | 新增阻断规约只写文档未同步本地钩子与远端 CI |
| 5 | `skills/principle-exhaust-the-design-space/SKILL.md` | 无先例的新交互或架构选型 | `docs/standards/agent-skills-guide.md`（方案闸门）、`frontend-ui-ia-review` | 方案闸门已要求多实质方案对比后再裁定 | 无需独立技能 | 保留 | `agent-skills-guide.md`、`project-engineering-review` | 跨模块契约有实质分歧却未列对比选项直接单边改造 |
| 6 | `skills/principle-experience-first/SKILL.md` | 产品/UX/功能范围取舍 | `batch-console/AGENTS.md`（前端八项核心原则）、`frontend-ui-ia-review` | 前端八项核心原则已高于上游通用文案 | 已有更具体业务规则 | 保留 | `batch-console/AGENTS.md`、`frontend-ui-ia-review` | 为实现省事破坏租户上下文连续性或隐藏影响范围 |
| 7 | `skills/principle-explain-the-number/SKILL.md` | 性能/压测/评估数字汇报前校验 | `performance-validation`、`frontend-testing-ci` | 原 `performance-validation` 强调重复测量，但未要求“开跑前写决策阈值与噪声下界” | 缺少噪声下界与单变量止损判据 | 增强 | `performance-validation` | 波动大于收益或将取消任务计入吞吐提速 |
| 8 | `skills/principle-fix-root-causes/SKILL.md` | 排障与缺陷修复 | `code-review-and-gates`、`frontend-quality-review` | 已明确区分根因与表面防御代码 | 已充分覆盖 | 保留 | `code-review-and-gates`、`frontend-quality-review` | 用 `try/catch` 吞错或加 `sleep` 掩盖并发竞态 |
| 9 | `skills/principle-foundational-thinking/SKILL.md` | 逻辑编码前先定核心数据结构 | `project-engineering-review`、`batch-scheduling-engineering` | 已有数据模型、状态机与边界先审机制 | 已覆盖 | 保留 | `project-engineering-review` | 跨类散落 `Map<String,Object>` 代替领域 DTO/record |
| 10 | `skills/principle-guard-the-context-window/SKILL.md` | 长任务上下文膨胀控制 | `agent-skills-guide.md`（任务状态卡、长任务检查点） | 已有状态卡与只读观察者纠偏协议 | 客户端调度细节不硬编码进业务 Skill | 保留 | `agent-skills-guide.md` | 长任务因上下文压缩悄悄改写原始目标 |
| 11 | `skills/principle-laziness-protocol/SKILL.md` | 评估 diff 规模与拒绝过度抽象 | 双仓 `AGENTS.md`（最小完整改动、单一事实源） | 已明文禁止为假设需求引入抽象与多层封装 | 已充分覆盖 | 保留 | 双仓 `AGENTS.md` | 为单次简单表达式抽无语义包装壳 |
| 12 | `skills/principle-make-operations-idempotent/SKILL.md` | 崩溃/重启/重试下的幂等收敛 | `batch-scheduling-engineering`、`worker-pipeline-review`、`scheduler-correctness` | 已覆盖业务幂等，但 SIM 清理二次幂等与跨版本归属曾出故障 | 补充 SIM 二次幂等清理与跨版本归属校验 | 增强 | `scheduler-correctness` | SIM 清理跑两次后误删人工接管 v2 或 Quartz 调度 |
| 13 | `skills/principle-migrate-callers-then-delete-legacy-apis/SKILL.md` | 内部 API 迁移与清旧 | `project-engineering-review`、`code-review-and-gates` | 已要求清理死代码，但对外契约/滚动升级需受控兼容期 | 保留兼容边界，不机械照搬“一律同波删除” | 保留 | `frontend-backend-contract`、`sdk-contract-governance` | 破坏滚动升级或双仓未同步即删除对外字段 |
| 14 | `skills/principle-minimize-reader-load/SKILL.md` | 可读性审查与控制流简化 | `code-review-and-gates`、`frontend-engineering-governance` | 双仓均有可读性清单与三层嵌套调用门禁 | 已充分覆盖 | 保留 | `code-review-and-gates` | 复杂嵌套实参/隐式可变状态增加阅读负担 |
| 15 | `skills/principle-model-the-domain/SKILL.md` | 用类型/状态机消除散落分支 | `batch-scheduling-engineering`、`code-review-and-gates` | 已有枚举与领域类型约定及 `JobInstanceStatus` SQL 契约测试 | 已覆盖 | 保留 | `batch-scheduling-engineering` | 裸字符串散落分支导致非法状态可构造 |
| 16 | `skills/principle-never-block-on-the-human/SKILL.md` | 可逆步骤自主推进 vs 不可逆授权 | `agent-skills-guide.md`（需求/方案闸门与必须授权表） | 冲突点：上游偏向无阻断推进；本项目对提交/推送/建 PR/合并/删分支/环境写入坚持逐项显式授权 | 保留项目授权分层，不采用上游自动推进外部动作 | 舍弃（冲突单列） | `agent-skills-guide.md` | 未获授权即自动提交、合并或改全局配置 |
| 17 | `skills/principle-outcome-oriented-execution/SKILL.md` | 阶段迁移直达目标态 | `database-migration-safety`、`release-deployment` | 数据库与发布需遵守向前兼容与回滚安全，不得跳过中间可回滚态 | 仅适用于纯内部无状态重构，数据库/发布禁照搬 | 保留 | `database-migration-safety` | 迁移未保兼容导致灰度回滚失败 |
| 18 | `skills/principle-prove-it-works/SKILL.md` | 交付前核验真实产物而非代理信号 | `acceptance-validation`、`code-review-and-gates`、`frontend-testing-ci` | 原有规则未显式点名“旧缓存存在/仅 toast 提示不等于通过” | 强化端到端真实产物核验（请求→执行→落库→回读） | 增强 | `acceptance-validation`、`code-review-and-gates`、`frontend-testing-ci` | 历史 AOT 缓存残留或前端 toast 成功即宣称通过 |
| 19 | `skills/principle-redesign-from-first-principles/SKILL.md` | 重大新需求融入既有设计 | `project-engineering-review` | 须与兼容边界平衡，已在架构评审中体现 | 无需另建技能 | 保留 | `project-engineering-review` | 简单增量需求被借口全面重写破坏既有契约 |
| 20 | `skills/principle-separate-before-serializing-shared-state/SKILL.md` | 多并发写入共享状态/文件/分支 | `worker-pipeline-review`、`scheduler-correctness`、`frontend-state-data-flow` | 原有规则强调锁和 CAS，未强调“先画归属与共享写入点、先隔离再串行化” | 补强状态归属先行、锁序与迟到回报/过期响应反例 | 增强 | `worker-pipeline-review`、`scheduler-correctness`、`frontend-state-data-flow` | 锁序反转致死锁或旧租约/旧页面请求覆写新状态 |
| 21 | `skills/principle-sequence-verifiable-units/SKILL.md` | 多步骤/堆叠 PR 拆分验证 | `git-pr-workflow`（双仓） | 已有连续 PR 基线、堆叠拆分与逐步门禁 | 已充分覆盖 | 保留 | 双仓 `git-pr-workflow` | 大改未分阶段直接混入无关变更导致无法归因 |
| 22 | `skills/principle-subtract-before-you-add/SKILL.md` | 重构/新增前先清理冗余 | `project-engineering-review`、`code-review-and-gates` | 已含死代码与重复逻辑审查 | 已覆盖 | 保留 | `project-engineering-review` | 叠加新兜底层而不删除冲突旧路径 |
| 23 | `skills/principle-test-behavior-not-implementation/SKILL.md` | 编写/重构测试断言外部可观察行为 | 双仓 `AGENTS.md`、`backend-testing-governance`、`frontend-testing-ci` | 已明文规定测外部行为、严禁测试假绿 | 已充分覆盖 | 保留 | `backend-testing-governance`、`frontend-testing-ci` | 复制实现计算预期或弱化断言凑绿 |
| 24 | `skills/principle-type-system-discipline/SKILL.md` | 强类型与非法状态不可表示 | `code-review-and-gates`、`batch-console/AGENTS.md`（禁 `any`/`!.`） | Java DTO/record 与 TS strict + ESLint 已强制 | 已覆盖 | 保留 | 双仓 `AGENTS.md` | 引入 `any`、裸 Map 或无类型返回 |

---

## 二、上游 `pstack` 36 项其他技能逐项对照（36/36）

| # | 上游相对路径 | 触发场景 | 双仓现有路径与调用方 | 实际证据 | 差距 | 处置 | 负责入口 | 验收反例 |
|---|---|---|---|---|---|---|---|---|
| 1 | `skills/architect/SKILL.md` | 编码前勾勒类型/边界/模块结构 | `project-engineering-review`、`module-config-boundaries` | 双仓已有完整模块边界与架构评估入口 | 无差距 | 保留 | `project-engineering-review` | 跳过模块边界核对直接跨层依赖 |
| 2 | `skills/arena/SKILL.md` | 派发多候选并行方案并嫁接 | 无（可选多 Agent 能力） | 依赖多模型/并行客户端能力，开销高且易引入越权写入 | 仅作 P4 可选能力评估，不纳日常流程 | 舍弃 | `agent-harness-plan-2026-12-30.md`（P4） | 常规修改盲目多开候选浪费预算 |
| 3 | `skills/automate-me/SKILL.md` | 把个人偏好转成 `-mode` 技能 | `agent-skills-guide.md` 明确禁止复制个人偏好 | 与团队仓库权威约定冲突 | 明确不引入 | 舍弃 | `agent-skills-guide.md` | 个人风格技能覆盖仓库 `AGENTS.md` |
| 4 | `skills/benchmark-checklist/SKILL.md` | 性能数字汇报前 7 项质检 | `performance-validation`、`batch-toolkit/docs/PSTACK_PILOT.md`、`dev-kit/docs/pstack-pilot.md` | 后端性能 Skill 缺少“噪声下界、单变量、取消不计提速”清单 | 吸收关键判据进 `performance-validation`；工具仓用于试点 | 增强 | `performance-validation` | 单次门禁耗时被夸大成吞吐优化 |
| 5 | `skills/blast-radius/SKILL.md` | 发布前实跑定位变更影响半径 | `code-review-and-gates`、`ci-governance`（高风险选测器） | 后端已通过 `select-high-risk-integration-tests.py` 自动化覆盖高风险 IT 影响面 | 门禁已覆盖核心场景，人工审 diff 追消费者 | 保留 | `code-review-and-gates`、`ci-governance` | 改迁移/Mapper 未跑关联集成测试 |
| 6 | `skills/bro/SKILL.md` | 用通俗人话复述上条消息 | 客户端对话风格，非工程治理 | 与仓库工程规范无关 | 不纳入仓库技能 | 舍弃 | 无 | 无 |
| 7 | `skills/correct/SKILL.md` | 将重复犯错下沉架构→类型→lint→测试→文档 | 双仓 `AGENTS.md`（三层防线对齐）、`ci-governance` | 双仓已固化防回归守卫体系 | 已覆盖 | 保留 | `ci-governance` | 只口头提醒而不补守卫测试 |
| 8 | `skills/create-formal-verification-skill/SKILL.md` | 高危状态机有界模型验证 | `worker-pipeline-review`、`agent-harness-plan` P4 | 此前无独立有界模型验证试点 | 在 P4 针对 Claim/Lease/Report 做有界模型 + 真库并发重放试点，暂不单设新技能 | 增强（P4 试点） | `worker-pipeline-review` | 移除 invocation 围栏时能否检出 A 失联→B 接管→A 迟到反例 |
| 9 | `skills/create-verification-skill/SKILL.md` | 建立用户路径驱动的端到端验证映射 | `acceptance-validation`、`frontend-testing-ci`、`local-console-demo` | 双仓已有 E2E/SIM/Harness，但功能→用例→维护触发映射曾散落 | 强化现有验证入口的端到端证据链与功能映射，不另造重复控制面 | 增强 | `acceptance-validation`、`frontend-testing-ci` | 仅有页面 toast 或单测过却未回读落库状态 |
| 10 | `skills/figure-it-out/SKILL.md` | 无现成流程时先设计可审计计划 | `agent-skills-guide.md`（长任务计划与观察者纠偏） | 已有任务状态卡、检查点与观察者复核 | 已覆盖 | 保留 | `agent-skills-guide.md` | 复杂跨仓改造无计划与检查点直接动手 |
| 11 | `skills/how/SKILL.md` | 代码导读与模块归属问答 | `module-config-boundaries`、`project-engineering-review` | 常规代码阅读无需独立技能 | 不另建 | 舍弃 | `module-config-boundaries` | 无 |
| 12 | `skills/in-your-own-words/SKILL.md` | 用自己的话复述目标 | `agent-skills-guide.md`（需求闸门） | 需求闸门已覆盖目标澄清 | 无需独立技能 | 舍弃 | `agent-skills-guide.md` | 无 |
| 13 | `skills/interrogate/SKILL.md` | 对抗式审查（须实跑证明且不自动改代码） | `adversarial-system-review` | 后端已有专门对抗式安全与故障组合审查技能 | 已覆盖 | 保留 | `adversarial-system-review` | 无复现证据的猜测被写入 P0 报告 |
| 14 | `skills/ketchup-video/SKILL.md` | 生成带字幕的进度短视频 | 无 | 与后端/前端工程治理无关 | 不纳入 | 舍弃 | 无 | 无 |
| 15 | `skills/ketchup/SKILL.md` | 汇报会话进度与待决策项 | `agent-skills-guide.md`（统一结果格式） | 已有标准结构化汇报协议 | 无需独立技能 | 舍弃 | `agent-skills-guide.md` | 无 |
| 16 | `skills/maintain-formal-verification-skill/SKILL.md` | 代码变更后同步维护形式化模型 | `worker-pipeline-review`（P4 试点） | P4 试点阶段随状态机变更同步复跑有界模型与真库并发测试 | 暂不单建独立技能，并入状态机验证边界 | 合并（入 P4 试点） | `worker-pipeline-review` | 代码改租约校验后旧模型仍假绿 |
| 17 | `skills/maintain-verification-skill/SKILL.md` | 定期保持验证清单与功能映射不过期 | `cross-repo-governance-review`、`frontend-testing-ci`、`acceptance-validation` | 前端 `FE-02/03` 与后端 P2 明确在路由/权限/字段变更时复核映射 | 吸收“变更触发映射复核”条款至现有测试/验收技能 | 增强 | `frontend-testing-ci`、`acceptance-validation` | 页面入口或请求字段已变，旧 E2E/验收映射未同步 |
| 18 | `skills/make-bot-ui/SKILL.md` | 构建唤醒 Grok Bot 的 Webhook UI | 无 | 外部特定产品，与本项目无关 | 不纳入 | 舍弃 | 无 | 无 |
| 19 | `skills/no-comments/SKILL.md` | 清理冗余注释并将约束编码化 | `code-review-and-gates`、`check-comment-language.py` | 仓库要求 WHY 注释且拦截新增纯英文注释 | 已覆盖且更贴合仓库规范 | 保留 | `code-review-and-gates` | 无意义复述代码的注释或违规英文注释 |
| 20 | `skills/no-prose/SKILL.md` | 审计 Agent 文档并将可执行的规则转代码/测试 | `documentation-governance`、`ci-governance` | 理念已体现在 P0–P3（把可机械判断项下沉脚本/测试） | 吸收思路，不引入上游盲消融插件依赖 | 合并（入 P2/P3） | `documentation-governance` | 把可静态校验的约束留在长篇散文里 |
| 21 | `skills/poteto-help/SKILL.md` | pstack 插件使用帮助 | 双仓 `agent-skills-guide.md` | 双仓已有完整中文技能选择树与路由表 | 不引入上游帮助入口 | 舍弃 | 双仓 `agent-skills-guide.md` | 无 |
| 22 | `skills/poteto-mode/SKILL.md` | 上游作者个人风格总控 | 双仓 `AGENTS.md` + `agent-skills-guide.md` | 冲突：依赖 `~/.cursor/rules`、自动流转与个人偏好 | 明确舍弃，坚持仓库级 `AGENTS.md` 权威 | 舍弃（冲突单列） | 双仓 `AGENTS.md` | 上游个人模式覆盖仓库规范与授权边界 |
| 23 | `skills/recall/SKILL.md` | 冷启动重建近期工作上下文与共享记录 | `agent-skills-guide.md`、`git-pr-workflow` | 跨会话恢复易遗漏最新 `HEAD`/未提交差异/过期历史绿灯 | 增强 `git-pr-workflow` 恢复前事实重检条款 | 增强 | `git-pr-workflow` | 恢复任务时沿用旧 SHA 绿灯跳过复检 |
| 24 | `skills/reflect/SKILL.md` | 从对话提炼持久经验回写现有技能 | `documentation-governance`、`agent-skills-guide.md` | 本仓库维护规则要求同步权威文档/技能并防漂移 | 保留，按需手动沉淀不自动写技能 | 保留 | `documentation-governance` | 同一类故障重复出现未沉淀到既有入口 |
| 25 | `skills/reframe/SKILL.md` | 用专业术语重述用户需求 | 无 | 对话教学类，非工程门禁 | 不纳入 | 舍弃 | 无 | 无 |
| 26 | `skills/setup-pstack/SKILL.md` | 写 `~/.cursor/rules/pstack-models.mdc` 绑定模型 | 禁止改全局客户端配置 | 冲突：修改全局用户目录与特定客户端绑定 | 明确舍弃 | 舍弃（冲突单列） | `agent-skills-guide.md` | 未获授权改写 `~/.cursor/` 或全局配置 |
| 27 | `skills/sharpen/SKILL.md` | 深化任务提示词 | 无 | 交互提示词技巧，非仓库技能 | 不纳入 | 舍弃 | 无 | 无 |
| 28 | `skills/show-me-your-work/SKILL.md` | 长任务 TSV 决策日志 | `agent-skills-guide.md`（任务状态卡）、`docs/plans/`、`docs/verifications/` | 双仓已有 Markdown 权威计划与验证日志体系，无需再造 TSV 轨 | 保留既有文档治理体系 | 舍弃 | `documentation-governance` | 双轨记录造成方案与日志漂移 |
| 29 | `skills/statechart/SKILL.md` | 可视化 TLA+/Lean 4 状态迁移为 Mermaid | `documentation-governance`（`mermaid-diagram-style.md`） | 当前项目未使用 TLA+/Lean 4 强依赖，P4 用轻量 Python 有界模型即可 | 暂不引入重工具链 | 舍弃 | `documentation-governance` | 无 |
| 30 | `skills/swarm/SKILL.md` | 并发扇出多 Worker 执行 | 客户端内建并发能力 | 与本项目授权边界冲突（不得因上游建议强制并行） | 舍弃，按客户端能力与任务隔离性自行决定 | 舍弃（冲突单列） | `agent-skills-guide.md` | 共享本地数据库/端口被强制并行污染 |
| 31 | `skills/tdd/SKILL.md` | 廉价本地复现缺陷先写失败测试 | 双仓 `AGENTS.md`（风险分层测试先行）、`backend-testing-governance` | 双仓 `AGENTS.md` 已有更精细的风险分层测试先行规则 | 已覆盖 | 保留 | `backend-testing-governance` | 状态机/并发缺陷未先写复现反例测试 |
| 32 | `skills/teach/SKILL.md` | 通俗讲解系统原理 | 无 | 通用教学能力，非仓库治理技能 | 不纳入 | 舍弃 | 无 | 无 |
| 33 | `skills/technical-writing/SKILL.md` | Diátaxis / 英文技术文档规范 | `documentation-governance`、`frontend-docs-release-governance` | 本项目主文档为中文并遵循 `docs/standards/document-governance.md` | 保留仓库中文文档治理规范 | 舍弃 | `documentation-governance` | 无 |
| 34 | `skills/typescript-best-practices/SKILL.md` | TypeScript 通用最佳实践 | `batch-console/AGENTS.md`、`batch-toolkit/AGENTS.md`、`dev-kit/AGENTS.md` | 各仓已有更严格且由 ESLint/Biome/TS 强制执行的规则 | 已由代码门禁覆盖 | 保留（转门禁） | 各仓 `AGENTS.md` | 依赖口头提示而非 `tsc`/`eslint`/`biome` 门禁 |
| 35 | `skills/unslop/SKILL.md` | 去除 AI 八股套话 | 通用写作习惯 | 无需在仓库维护独立技能 | 不纳入 | 舍弃 | 无 | 无 |
| 36 | `skills/why/SKILL.md` | 从提交与 PR 历史追溯设计决策 | `documentation-governance`（ADR）、`git-pr-workflow` | 本仓库已有完整 ADR 与执行日志追溯链路 | 已覆盖 | 保留 | `documentation-governance` | 脱离历史 ADR/R11 契约误改既有并发设计 |

---

## 三、上游 `pstack` 22 项任务工作流逐项对照（22/22）

| # | 上游相对路径 | 触发场景 | 双仓现有路径与调用方 | 实际证据 | 差距 | 处置 | 负责入口 | 验收反例 |
|---|---|---|---|---|---|---|---|---|
| 1 | `skills/poteto-mode/playbooks/authoring-a-skill.md` | 编写或修改技能 | 双仓 `agent-skills-guide.md`（维护规则） | 已规范目录结构、中英文命名与同步索引 | 已覆盖 | 保留 | `agent-skills-guide.md` | 改 Skill 后漏同步 `AGENTS.md` 或索引 |
| 2 | `skills/poteto-mode/playbooks/autonomous-run.md` | 定义完成条件后自主推进到终态 | `agent-skills-guide.md`（任务阶段与授权边界） | 冲突：不可跨越提交/推送/合并/环境写入的显式授权 | 舍弃无授权自动流转 | 舍弃（冲突单列） | `agent-skills-guide.md` | 自主推进中擅自提交、合并或删分支 |
| 3 | `skills/poteto-mode/playbooks/autopilot-full.md` | 全自动构建到合并 | 双仓 `git-pr-workflow`、`ci-governance` | 冲突：与本项目合并授权边界和 Draft/审查策略冲突 | 明确不采用 | 舍弃（冲突单列） | `git-pr-workflow` | 未获合并授权自动合入 PR |
| 4 | `skills/poteto-mode/playbooks/autopilot-stack.md` | 堆叠 PR 自动推进但不合并 | 双仓 `git-pr-workflow`（连续 PR 基线） | 已有连续 PR 基线与依赖拓扑核验规则 | 已覆盖 | 保留 | `git-pr-workflow` | 堆叠 PR 未核对前置 head 变化直接推送 |
| 5 | `skills/poteto-mode/playbooks/babysit.md` | 盯 PR 合并前沿 | 双仓 `git-pr-workflow`、`ci-governance` | 上游 `watch-pr/policy.ts` 将全 `SKIPPED/NEUTRAL` 判 `ci-clean`，存在假绿风险 | 增强 `ci-governance` 显式拒绝 `SKIPPED/NEUTRAL` 冒充通过 | 增强 | `ci-governance`、`git-pr-workflow` | Sonar 或必需分片 `SKIPPED` 被误报 `ci-clean` |
| 6 | `skills/poteto-mode/playbooks/bug-fix.md` | Bug 修复标准流 | `code-review-and-gates`、`frontend-quality-review` | 已有复现→根因→最小修复→验证闭环，补强连续失败前提反查 | 增强前提检验 | 增强 | `code-review-and-gates`、`frontend-quality-review` | 同一前提修两次失败仍继续猜修 |
| 7 | `skills/poteto-mode/playbooks/eval.md` | 变更/技能对照实验 | `agent-harness-plan` P3（8 风险样本 + 正常对照） | 原技能体系缺 Skill 回归评估口径 | 在 P3 落地确定性对照与采用门槛 | 增强（P3） | `agent-harness-plan-2026-12-30.md` | 改 Skill 后未做改前改后对照即采用 |
| 8 | `skills/poteto-mode/playbooks/feature.md` | 新功能设计→实现→验证 | `agent-skills-guide.md` + 领域专项 + `git-pr-workflow` | 已有需求/方案/实施三闸门 | 已覆盖 | 保留 | `agent-skills-guide.md` | 未核对前后端契约直接开发 |
| 9 | `skills/poteto-mode/playbooks/hillclimb.md` | 单指标迭代爬坡优化 | `performance-validation`、`sql-query-performance` | 吸收单变量实验与原始测量保留原则 | 合并入 `performance-validation` | 合并 | `performance-validation` | 多变量同改导致无法归因性能波动 |
| 10 | `skills/poteto-mode/playbooks/investigation.md` | 只读问题调查 | `operations-analysis`、`code-review-and-gates` | 已有严格只读运维分析与 Bug 调查闸门 | 已覆盖 | 保留 | `operations-analysis` | 调查请求夹带未授权代码修改 |
| 11 | `skills/poteto-mode/playbooks/multi-phase-plan.md` | 多阶段方案只出计划不实施 | `agent-skills-guide.md`（评估/审查阶段边界） | 已明文规定评估/方案阶段不自动授权实施 | 已覆盖 | 保留 | `agent-skills-guide.md` | 仅要求出方案却擅自改业务代码 |
| 12 | `skills/poteto-mode/playbooks/opening-a-pr.md` | 开 PR 收尾检查 | 双仓 `git-pr-workflow` | 已有完整 `pre-commit`/`pre-push`/PR 描述/diff 人工复核流程 | 已覆盖 | 保留 | `git-pr-workflow` | PR 描述漏列未运行项与真实命令结果 |
| 13 | `skills/poteto-mode/playbooks/pause-safely.md` | 显式暂停留下冷启动检查点 | `agent-skills-guide.md`（任务状态卡） | 任务状态卡已定义冷启动续接字段 | 已覆盖 | 保留 | `agent-skills-guide.md` | 中断任务未记录当前 SHA 与剩余步骤 |
| 14 | `skills/poteto-mode/playbooks/perf-issue.md` | 性能问题先测再改 | `performance-validation`、`sql-query-performance` | 已有真实查询计划与受控负载要求，P1 补齐噪声下界 | 增强 | 增强 | `performance-validation`、`sql-query-performance` | 无 `EXPLAIN ANALYZE` 或基线测量盲改索引/代码 |
| 15 | `skills/poteto-mode/playbooks/prototype.md` | 一次性原型验证设计 | `project-engineering-review` | 低频场景，常规架构评审按需采用 | 无需独立技能 | 舍弃 | `project-engineering-review` | 无 |
| 16 | `skills/poteto-mode/playbooks/refactoring.md` | 保持外部契约的纯结构重构 | `project-engineering-review`、`code-review-and-gates` | 已明文要求现有测试保护行为且不夹带行为变化 | 已覆盖 | 保留 | `code-review-and-gates` | 重构顺带改变事务边界或异常码 |
| 17 | `skills/poteto-mode/playbooks/runtime-forensics.md` | 运行态取证不靠猜源码 | `operations-analysis`、`observability-governance` | 已有只读日志/指标/trace 运行态取证规范 | 已覆盖 | 保留 | `operations-analysis` | 仅读源码猜测线上症状而未查真实日志/状态 |
| 18 | `skills/poteto-mode/playbooks/session-pickup.md` | 续接上一会话工作 | `git-pr-workflow`、`agent-skills-guide.md` | P1 增强恢复前必须重检当前 `HEAD`/差异/已过期证据 | 增强 | 增强 | `git-pr-workflow` | 沿用跨日陈旧绿灯当作当前工作区通过 |
| 19 | `skills/poteto-mode/playbooks/shipping.md` | 独立核验后逐一合入 | 双仓 `git-pr-workflow`、`release-deployment` | 本项目合并与发版均须显式授权且核验 `mergeCommit` 与 `main` Full Gate | 已覆盖且更严格 | 保留 | `git-pr-workflow`、`release-deployment` | 合并命令返回即报已合入，未验 `origin/main` 祖先 |
| 20 | `skills/poteto-mode/playbooks/trace-forensics.md` | 从日志/Trace 产物定位根因 | `observability-governance`、`operations-analysis` | 已有 MDC/TraceId/指标联动排障规范 | 已覆盖 | 保留 | `operations-analysis` | 脱离 Trace/产物臆断调用链 |
| 21 | `skills/poteto-mode/playbooks/visual-parity.md` | 像素级基线视觉比对 | `batch-console`：`frontend-ui-ia-review`、`frontend-testing-ci`（`test:e2e:visual`） | 前端已有固定视觉回归基线与禁止自动更新截图规则 | 保留既有规则，强化像素 diff 与窄屏可达性核对 | 保留 | `frontend-ui-ia-review`、`frontend-testing-ci` | 仅凭肉眼或自动覆写基线截图通过视觉回归 |
| 22 | `skills/poteto-mode/playbooks/worktree-cleanup.md` | 核实已合并后清理 worktree | `developer-workflow`（`worktree-lifecycle.md`）、`git-pr-workflow` | 已有 `git worktree list` 与 `mergeCommit` 前置核验红线 | 已覆盖 | 保留 | `developer-workflow`、`git-pr-workflow` | 删除含未合入提交或被其他 worktree 检出的分支 |

---

## 四、`batch-platform` 后端 28 项项目技能逐项处置（28/28）

| # | 后端技能 | 行数 / 引用 | 核心职责与调用方 | 对应上游相对路径 | 本轮处置 | 理由与验证说明 |
|---|---|---|---|---|---|---|
| 1 | `acceptance-validation` | 35L / 2 refs | 后端多层级验收、三租户覆盖包与真实数据严格校验 | `create-verification-skill`、`maintain-verification-skill`、`principle-prove-it-works` | **增强** | 补齐端到端真实产物证据链（请求→执行→落库→回读），拒绝旧缓存/仅提示判通过 |
| 2 | `adversarial-system-review` | 59L / 0 | 攻击路径、信任边界绕过与多故障组合审查 | `interrogate` | 保留 | 与普通 Bug 审查边界清晰，已要求运行复现证明 |
| 3 | `backend-testing-governance` | 56L / 1 ref | Java 测试类设计、共享 fixture 与最小测试分层 | `principle-test-behavior-not-implementation`、`tdd` | 保留 | 已由 `check-test-conventions.py` 与 `check-test-config-sources.py` 双层守护 |
| 4 | `batch-scheduling-engineering` | 63L / 1 ref | 批量业务、业务日、状态一致性与容量语义总控 | `principle-model-the-domain`、`principle-foundational-thinking` | 保留 | 承载领域 `design-principles` 权威锚点 |
| 5 | `ci-governance` | 64L / 1 ref | GitHub Actions、PR/Full Gate、required checks、选测与自动合并 | `babysit`、`principle-encode-lessons-in-structure`、`blast-radius` | **增强** | 补齐“禁把全 `SKIPPED/NEUTRAL` 判 `ci-clean`”、“核实合入后 `full-ci-gate` 触发”与“选择器 fail-closed 退出码传播” |
| 6 | `code-review-and-gates` | 97L / 1 ref | Bug 专项扫描与 PR/diff 综合审查、可读性卫生 | `principle-attack-the-premise`、`principle-fix-root-causes`、`principle-prove-it-works`、`bug-fix` | **增强** | 补齐“同一前提连续两次修复失败先证伪前提”与“交付前核验真实产物非代理信号” |
| 7 | `configuration-governance` | 48L / 1 ref | 配置类、env、Compose/Helm、动态配置与密钥生命周期 | `principle-boundary-discipline` | 保留 | 已有 `check-config-governance.py` 与 `check-production-overlay-safety.py` 守护 |
| 8 | `cross-repo-governance-review` | 113L / 1 ref | 双仓 20 域周期治理、规范防退化与三维台账总控 | `maintain-verification-skill`、`correct` | 保留 | 与 `batch-console` 侧入口分工清晰（后端维护权威总控） |
| 9 | `database-migration-safety` | 39L / 2 refs | Flyway 迁移、锁、RLS、约束与回滚安全 | `principle-outcome-oriented-execution`（受控兼容边界） | 保留 | 已有 `check-migration-safety.py` 与 `check-test-ddl-schema-drift.py` 守护 |
| 10 | `developer-workflow` | 42L / 1 ref | 本地构建、Docker/Compose 开发部署与 worktree 生命周期 | `worktree-cleanup` | 保留 | 明确路由各领域专项，不扩大破坏性清理授权 |
| 11 | `disaster-recovery-validation` | 34L / 1 ref | 备份、PITR、故障恢复与 RPO/RTO 演练 | 无直接对应（领域专属 `project-goals` 锚点） | 保留 | 区分本地逻辑恢复与真实 staging 灾备 |
| 12 | `documentation-governance` | 76L / 2 refs | README、索引、Changelog、归档、日期策略与防漂移 | `no-prose`、`reflect`、`why` | 保留 | 已有 `check-docs-structure.py` 与 `check-doc-timestamp-policy.py` 守护 |
| 13 | `frontend-backend-contract` | 34L / 1 ref | Console API、OpenAPI、权限/导航与双仓联动契约 | `principle-migrate-callers-then-delete-legacy-apis` | 保留 | 后端 OpenAPI 为唯一权威，`check-console-openapi-paths.py` 守护 |
| 14 | `git-pr-workflow` | 83L / 0 | 分支、提交门禁、连续 PR 基线、合并核验与分支清理 | `session-pickup`、`recall`、`opening-a-pr`、`shipping` | **增强** | 补齐交付报告四要素分列与跨会话恢复前事实重检条款，严守合并授权边界 |
| 15 | `local-console-demo` | 33L / 0 | 本机 Console 演示租户合法造数与定向清理 | `create-verification-skill`（本机演示路径） | 保留 | 独立高频场景，入口与脚本清晰 |
| 16 | `module-config-boundaries` | 29L / 0 | 多模块所有权、依赖方向与配置漂移审查 | `architect`、`how` | 保留 | 与 ArchUnit / `check-dependency-boundaries.py` 互补 |
| 17 | `object-storage-governance` | 34L / 1 ref | 对象存储抽象、S3 选型、加密与 `.chk` 完整性契约 | 无直接对应（领域专属） | 保留 | 支撑当前 `BE-S3-1230` 选型与 OttoK `.chk` 跨仓契约 |
| 18 | `observability-governance` | 31L / 1 ref | 日志/MDC、指标、追踪、Collector 与告警闭环实施 | `trace-forensics` | 保留 | 与只读 `operations-analysis` 职责隔离明确 |
| 19 | `operations-analysis` | 37L / 1 ref | 严格只读的运行状态、日志、告警与容量分析 | `investigation`、`runtime-forensics`、`trace-forensics` | 保留 | 严格只读硬边界不可合并入写操作技能 |
| 20 | `performance-validation` | 29L / 1 ref | 受控负载/压测、容量基线与性能改动评估 | `benchmark-checklist`、`principle-explain-the-number`、`hillclimb`、`perf-issue` | **增强** | 补齐开跑前冻结阈值/噪声下界、单变量实验与取消不计提速规则 |
| 21 | `project-engineering-review` | 63L / 3 refs | 后端单仓架构评估、25 工作包全量规约与工程治理 | `architect`、`principle-subtract-before-you-add` | 保留 | 与 `code-review-and-gates`、双仓总控边界清晰 |
| 22 | `release-deployment` | 26L / 1 ref | 联合版本、Release Manifest、Compose 晋级与回滚 | `shipping` | 保留 | 与 Git/PR、SDK 发版授权分离明确 |
| 23 | `scheduler-correctness` | 40L / 1 ref | Trigger 时序、业务日历、misfire、补跑与 pause/resume | `principle-make-operations-idempotent`、`principle-separate-before-serializing-shared-state` | **增强** | 补齐状态归属与 SIM 跨租户/跨版本归属隔离及二次幂等清理核验 |
| 24 | `script-sql-governance` | 42L / 1 ref | Shell/Python 脚本与独立运维 SQL 质量与可发现性 | `principle-build-the-lever` | 保留 | 由 `check-script-governance.py` 与 `check-shell-portability.py` 强制守护 |
| 25 | `sdk-contract-governance` | 39L / 2 refs | 五语言 SDK 协议、fixture、transport 与发布兼容性 | 无直接对应（领域专属） | 保留 | 区分 fixture 通过与真实生产链路可用 |
| 26 | `security-scan-governance` | 30L / 0 | 本地安全扫描模式与 PR/Full Gate 覆盖核实 | 无直接对应（领域专属） | 保留 | 区分安全扫描工具与代码质量扫描（Sonar/PMD） |
| 27 | `sql-query-performance` | 38L / 1 ref | PostgreSQL 查询、索引、分页、JSONB 证据优化 | `perf-issue` | 保留 | 强制以真实查询计划和业务负载为依据 |
| 28 | `worker-pipeline-review` | 35L / 1 ref | 五类 Worker、dry-run、claim/report、lease、outbox 链路 | `principle-separate-before-serializing-shared-state`、`create-formal-verification-skill` | **增强** | 补齐“先画状态归属与共享写入点再串行化”及“旧 Worker 失联→新接管→迟到回报反例”规则 |

**后端 28 项统计**：保留 21 项、增强 7 项（`acceptance-validation`、`ci-governance`、`code-review-and-gates`、`git-pr-workflow`、`performance-validation`、`scheduler-correctness`、`worker-pipeline-review`）、新增 0 项、删除 0 项。

---

## 五、`batch-console` 前端 13 项项目技能汇总（13/13，同步 `FE-01`）

> 详细逐项调用方、脚本清单与前端验收证据见配对仓库 `batch-console/docs/engineering/agent-harness-plan.md`。

| # | 前端技能 | 行数 / 引用 | 核心职责 | 对应上游相对路径 | 本轮处置 | 理由 |
|---|---|---|---|---|---|---|
| 1 | `cross-repo-governance-review` | 19L / 0 | 前端侧双仓治理路由入口（指向后端权威总控） | `maintain-verification-skill` | 保留 | 跨仓同名入口所有权清晰：后端主控、前端路由 |
| 2 | `frontend-api-contract` | 32L / 0 | API 客户端、OpenAPI 生成类型、认证与权限契约 | `principle-boundary-discipline` | 保留 | 以后端 OpenAPI 为权威，`gen:api:check` 守护 |
| 3 | `frontend-deploy-runtime` | 36L / 0 | Docker/Nginx、env、PWA 与发布兼容 | `shipping` | 保留 | 已有 `check:env`、`check:release-compat` 守护 |
| 4 | `frontend-docs-release-governance` | 63L / 0 | 前端文档索引、Changelog 与新鲜度治理 | `no-prose`、`documentation` | 保留 | 已有 `check:docs`、`check:docs-freshness` 守护 |
| 5 | `frontend-engineering-governance` | 63L / 0 | 架构、规约、供应链与治理门禁 | `correct`、`principle-encode-lessons-in-structure` | 保留 | 已有 `verify-governance.sh` 与三层防线对齐 |
| 6 | `frontend-governance-entry` | 73L / 0 | 前端任务总入口与 1–10 长期规范路由 | `poteto-help`（本地权威替代） | 保留 | 保持单一清晰前端入口 |
| 7 | `frontend-i18n-accessibility` | 42L / 0 | i18n、ARIA、键盘与安全 HTML 渲染 | `principle-experience-first` | 保留 | 已有 `check:i18n`、`check:css-tokens`、ESLint 守护 |
| 8 | `frontend-import-template-governance` | 45L / 0 | 租户配置包与 Excel 模板导入导出 | 无直接对应（领域专属） | 保留 | 以后端模板 schema 为权威 |
| 9 | `frontend-quality-review` | 82L / 0 | 前端代码 Bug 与跨领域质量审查 | `principle-attack-the-premise`、`bug-fix` | 保留 | 与后端 `code-review-and-gates` 共用前提反查与证据链口径 |
| 10 | `frontend-state-data-flow` | 62L / 0 | Vue/Pinia/TanStack Query、租户切换与异步状态 | `principle-separate-before-serializing-shared-state` | **增强**（`FE-02`） | 补齐多维读归属（租户+日历+日期）、`ref` 早于 `immediate` watch 防 TDZ 及回读失败禁弹成功 toast |
| 11 | `frontend-testing-ci` | 79L / 1 ref | Vitest、Playwright、bundle、API drift 与 CI 门禁 | `create-verification-skill`、`maintain-verification-skill`、`principle-prove-it-works` | **增强**（`FE-02`） | 补齐 4 环写证明链与取消/回读失败/迟到响应反例、路由/权限/字段变更触发映射复核及 5 层端/设备证据拆分（并已修复 `BatchDayGovernanceDrawer.test.ts` 空壳 stub 假绿） |
| 12 | `frontend-ui-ia-review` | 42L / 1 ref | 页面任务、IA、视觉一致性与窄屏/移动可用性 | `visual-parity`、`principle-experience-first` | **增强**（`FE-02`） | 补齐窄屏抽屉+确认弹窗可达性核验（`390×844`/`768×900`）与只读视觉基线防篡改条款 |
| 13 | `git-pr-workflow` | 71L / 0 | 前端分支、PR、堆叠基线与清理 | `opening-a-pr`、`shipping`、`session-pickup` | 保留 | 与后端交付授权边界保持一致 |

**前端 13 项统计（回收自 `FE-01`）**：保留 10 项、增强 3 项（`frontend-state-data-flow`、`frontend-testing-ci`、`frontend-ui-ia-review`）、新增 0 项、合并 0 项、转脚本 0 项、舍弃 0 项；另记录遗留风险 `BatchDayList.vue:load()`（L511–543）缺少请求序号/租户归属保护（本轮未越界改动该文件）。

---

## 六、本机全局 Skills 只读盘点与瘦身建议（独立分母，不计入双仓 41 项）

> **只读审计说明**：2026-12-30 扫描 `~/.gemini/config/skills`（74）、`~/.claude/skills`（72）、`~/.codex/skills`（64）、`~/.agents/skills`（72），合并去重后共 **75 个全局技能名**。本轮**未修改、卸载或覆盖任何全局配置**，仅输出来源、重复项与建议清单供后续显式授权处理。

| 分组 | 数量 | 代表技能 | 来源与重复现状 | 使用场景 | 处置建议 |
|---|---:|---|---|---|---|
| **ArkCLI / 火山方舟套件** | 33 | `arkcli-*`（30 个）、`byted-supabase`、`byted-util-ark-cua`、`byted-web-search` | 同时存在 `~/.gemini/config/skills` 实体副本与 `~/.agents/skills` 软链副本（`targets=2` 物理重复） | 火山方舟模型/评测/账单/搜索外部云服务 | **按需保留并去重副本**：若不高频操作方舟控制面，可统一保留单一物理源并通过按需启用降低开局上下文噪声 |
| **仓库历史遗留与跨仓定制** | 8 | `be-acceptance`、`fe-acceptance`、`convention-audit`、`refactor-audit`、`config-key-literal-convergence`、`mybatis-record-row-mapping`、`shared-worktree-isolation`、`github-repo-governance` | 均在 4 个 CLI 目录存在物理双副本（除 `github-repo-governance` 仅在 gemini）；其中 `be-acceptance`/`convention-audit` 仍引用旧仓名 `file-batch-system`，`fe-acceptance` 与项目内 `frontend-testing-ci` 重叠 | 本机多仓协作、MyBatis/配置收敛与 GitHub 治理 | **建议淘汰 3 项冗余**（`be-acceptance`、`fe-acceptance`、`convention-audit`，全面以项目内 `.agents/skills/` 为权威）；**保留 5 项高价值跨仓工具**（`github-repo-governance`、`shared-worktree-isolation`、`mybatis-record-row-mapping`、`config-key-literal-convergence`、`refactor-audit`） |
| **多宿主工作区编排工具** | 10 | `paseo*`（6 个）、`openkodo-cli`、`orchestration`、`orca-cli`、`orca-computer-use` | 4 个 CLI 目录物理双副本 | 分别对应 Paseo / OpenKodo / Orca 三套工作区编排器 | **按实际在用工具瘦身**：仅保留当前实际使用的宿主编排套件，卸载未用套件以减少路由冲突 |
| **通用 Java / Spring / PG** | 7 | `java-debugging`、`java-junit`、`java-springboot`、`java-testcontainers`、`spring-boot-testing`、`spring-observability`、`postgresql-code-review` | 4 个 CLI 目录物理双副本 | 通用 Java/Spring/PG 编码参考 | **精简保留**：保留 `postgresql-code-review` 与 `java-debugging`；其余通用 Spring/JUnit 技能与 `batch-platform` 规范（如禁 JPA）存在冲突风险，按需保留但明确项目 Skill 优先 |
| **UI / 浏览器 / 桌面自动化** | 8 | `agent-browser`、`agent-desktop`、`playwright`、`webapp-testing`、`apple-hig`、`apple-hig-ui`、`frontend-design`、`web-design-guidelines` | `apple-hig` 与 `apple-hig-ui` 功能重叠；`playwright`/`webapp-testing`/`agent-browser` 三者重叠 | 浏览器自动化与 UI 视觉规范 | **去重合并**：浏览器自动化收敛为单一主入口；`apple-hig` 与 `apple-hig-ui` 合并保留中文定制版或官方文档版其一 |
| **文档处理与元技能** | 9 | `docx`、`pdf`、`pptx`、`xlsx`、`find-docs`、`find-skills`、`skill-creator`、`claude-ban-clean`、`claude-cleanup` | 办公四件套为单源软链（`targets=1`）；`claude-ban-clean` 与 `claude-cleanup` 功能高度重叠 | Office 文档读写、文档检索、技能创作与本地清理 | **保留办公四件套 + `find-docs` + `skill-creator`**；合并 `claude-ban-clean`/`claude-cleanup` 二选一 |

> **2026-12-30 获准执行记录（单源软链去重 + 可逆归档瘦身）**：
> - **保留新版同步**：将 `~/.gemini/config/skills/` 中较新版本（`2026-12-28`）的 `orca-cli` 与 `orca-computer-use` 同步回 `~/.cc-switch/skills/`（原旧版先备份于归档目录）；将仅存在于 Gemini 的 `github-repo-governance` 迁入 `~/.cc-switch/skills/` 并同步软链至 `claude`/`codex`/`gemini`。
> - **消除全部物理双副本漂移**：将 `~/.gemini/config/skills/` 中全部 55 处保留技能物理副本替换为指向 `~/.cc-switch/skills/<name>` 的规范软链（`real_dirs: 65 → 0`，`broken_symlinks: 0`）。
> - **可逆归档 12 项历史冗余/重叠/冲突技能**（全量移动备份至 `~/.cc-switch/skills-archive-2026-12-30/` 并附 `RESTORE_MANIFEST.json`，未永久删除）：`be-acceptance`、`fe-acceptance`、`convention-audit`、`apple-hig`、`claude-ban-clean`、`webapp-testing`、`agent-browser`、`java-springboot`、`java-junit`、`java-testcontainers`、`spring-boot-testing`、`spring-observability`。
> - **收口结果**：全局活跃唯一技能由 76 降至 **63**（`cc-switch` 63 实体源、`claude` 62 软链、`gemini` 62 软链、`codex` 55 软链 + 1 内置运行态目录，0 断链、0 物理双副本）。`arkcli-*`/`paseo*`/`orca-*`/`openkodo-cli` 保留单源软链供按需使用。
