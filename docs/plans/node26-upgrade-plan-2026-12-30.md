# batch-platform 工程工具与 TypeScript SDK 升级方案

2026-12-30 · 实施分支基于最新 `origin/main`（`5e1be2c11`）。BE1/BE2 已落地并通过本地 Node 22/24/26 验证，待双仓 PR 连续合入、远端 CI/E2E 与回滚演练（BE3）验收。跟踪项见[待办总表](todo-master.md) BE-NODE-1230。

**决策**：工程工具与 batch-console 同步从 24.21.0 切到同一个 Node 26 LTS 补丁。TypeScript SDK 先增加 26，保留租户 22、24。按[官方周期](https://github.com/nodejs/Release/blob/main/schedule.json)，在 2027-04-30 前单独评审 Node 22 退场与租户通知。平台 JDK 25、Java SDK 和 Spark 子进程 JDK 21 均保持原边界。

## 先证明兼容，再切工程版本

| 批次 | 变更范围 | 放行条件 |
|---|---|---|
| BE1 · SDK 维护者 | 在候选分支将 `sdk/typescript` 与 `examples/self-hosted-sdk/sample-tenant-worker-typescript` 的 engines 同步为 `^22 \|\| ^24 \|\| ^26`，更新两份锁文件的根元数据。扩展 `sdk-contract-parity.yml` 的测试矩阵和对应守卫。暂留根版本 24 | 三条线分别从干净依赖安装、编译、测试、校验示例并验证打包产物。保留最低运行时测试，避免仅靠高版本类型声明引入新 API |
| BE2 · 平台工程 | 与前端 FE1 选定同一补丁，候选为 26.15.1。核实官方制品、前端 Alpine 多架构镜像摘要及 npm 版本。同步根目录两个版本文件、`.github/ci-tools` 安装验证、`sdk-orchestrator-e2e.yml`、契约聚合任务及 [运行时兼容约束](../architecture/runtime-compatibility-contract.md) | 根工具安装、真实编排 E2E、配对前端构建通过。逐项确认 `sdk-release-validation.yml` 的 22 是最低兼容测试还是发布工具，前者保留，后者单独验证 |
| BE3 · 双仓维护者 | 按下述配对流程切换，复核 `full-ci-gate.yml`、`compose-cd.yml` 实际检出的前端版本，更新工程说明和版本日志 | 两仓合入后的 SHA 再跑配对检查，旧环境回滚演练通过才调整开发机默认值 |

## 双仓切换与反例

[运行时守卫](../../scripts/ci/check-sdk-runtime-alignment.py) 同时固定 SDK 声明、CI 矩阵、根版本、前端 engines、Docker 标签与摘要格式。BE1 仅改 SDK 对应断言。BE2 与 FE1 使用两个相邻的临时检出目录，分别命名为 batch-platform 和 batch-console。记录两个 SHA，确认脚本实际发现前端。只有后端检出的通过结果不计双仓验收。

- [ ] 用旧旧、候选候选两组检出分别运行各自的守卫。候选守卫要求工程基线为精确 26.x.y，保留 `engine-strict`、同补丁与镜像摘要校验。
- [ ] 在临时副本验证旧新混搭、仅修改前端补丁、缺少 Docker 摘要、SDK 少一条运行线均失败。禁止通过放宽正则或移除前端检出来消除红灯。
- [ ] 两个候选 PR 互记 SHA。发布窗口暂停配对发布，验证候选组合后连续合入，再用主干组合复验。若必需检查只能读对仓旧主干，先解决配对检出能力，保持两仓旧默认值。
- [ ] 若 26 不接受现有 `--experimental-strip-types` 参数，分别验证 SDK test、示例 start/check 的替代调用在三个版本上都可用。保留 22 支持范围，不能仅在 26 上删除参数后宣布兼容。

## 验收与回滚

在每条 Node 测试线上从仓库根目录执行，记录 Node、npm、OS、锁文件摘要和结果。示例真正启动与 Kafka 消费在隔离集成环境另验。

```sh
(cd sdk/typescript && npm ci --ignore-scripts && npm run format:check && npm run build && npm test && npm pack --dry-run)
(cd examples/self-hosted-sdk/sample-tenant-worker-typescript && npm ci --ignore-scripts && npm run check)
(cd .github/ci-tools && npm ci --ignore-scripts)
python3 scripts/ci/check-sdk-runtime-alignment.py
```

编排验证追踪同一任务的下发、Worker 处理、回报与最终状态。出现重复消费、契约差异、版本偏移或回滚失败即停止发布。BE2/BE3 失败时前后端一起恢复 24.21.0 的版本文件、镜像摘要、守卫和工作流，重跑旧旧组合。BE1 可独立保留，若已发布的 SDK 回归则让消费者回锁上个验证版本，另发修复版，禁止覆盖已发制品。
