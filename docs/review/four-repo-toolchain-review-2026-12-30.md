# 四仓工具链升级复核

2026-12-30 · 以 GitHub main 和同树本地工作树为准。复核前一轮运行时、构建工具和相关 CI，不含待实施的[基础设施升级](../plans/infra-upgrade-plan-2026-12-30.md)。四仓主线均含预期变更，建议保留版本。后端 SDK 编排验证和双仓版本门禁仍需收口。

## 发现与验收条件

1. **P1 · SDK 编排验收未完成。** [运行 52700544100](https://github.com/pinpols/batch-platform/actions/runs/52700544100) 第一次在 [Maven 镜像层预热](https://github.com/pinpols/batch-platform/actions/runs/52700544100/job/163098616223) 超过 30 分钟，检查注解确认超时。[工作流第 61–88 行](https://github.com/pinpols/batch-platform/blob/4aa774545/.github/workflows/sdk-orchestrator-e2e.yml#L61-L88) 将语言矩阵依赖于此任务，第一次未执行。复核时第二次仍在预热。检查两个 Bake 目标的耗时、缓存命中和依赖下载，保留冷启动记录，待五语言下发、处理与回执均通过再关闭。不据此认定 Node 或 JDK 有兼容缺陷。
2. **P2 · 配对版本漂移可漏检。** [守卫第 14、69–95 行](https://github.com/pinpols/batch-platform/blob/4aa774545/scripts/ci/check-sdk-runtime-alignment.py#L69-L95) 只检查相邻 batch-console。[PR](https://github.com/pinpols/batch-platform/blob/4aa774545/.github/workflows/pr-gate.yml#L251) 和 [Full](https://github.com/pinpols/batch-platform/blob/4aa774545/.github/workflows/full-ci-gate.yml#L131) 在契约任务检出 batch-console-frontend，版本守卫另行执行。临时目录实测同级 26.15.1 对 26.15.1 退出 0，前端版本文件和 Docker 标签改成 26.15.0 后退出 1，移至 CI 子目录后同一错配退出 0。建议在已有双仓检出的任务显式传入前端目录并要求存在，回归同版、错版、缺检出三例。当前两个主线补丁实际一致。

## 主线快照

| 仓库与提交 | 已核实 | 剩余边界 |
|---|---|---|
| batch-platform 4aa774545 | #1698、#1699、#1702、#1705，#1700 先合入 #1699 分支。平台 JDK 25、Boot 4.2.1、Java SDK 和 Spark 子进程保留 21，启动与重启缓存标识均为 v5。Node 26.15.1，PR 的 TypeScript 契约 22/24/26 通过。[Full Gate](https://github.com/pinpols/batch-platform/actions/runs/52700544349) 成功，含 Spark E2E | 独立 SDK E2E 见上。Full 中 Java Arch & Conventions 和 flaky quarantine and mutation 跳过 |
| batch-console d50a9303a | #604、#605，Node 26.15.1、Vite 8.4.6、Vitest 5.1.2。[Full Gate](https://github.com/pinpols/batch-console/actions/runs/52701350696) 和[镜像构建](https://github.com/pinpols/batch-console/actions/runs/52701350597)成功 | 未验证旧页面、PWA 缓存与静态资源回退。本机默认 Node 24.21.0，严格安装应使用仓库指定的 26 |
| batch-toolkit f9ebff889 | #24、#25、#26，Node 26.15.1、Rust 1.101.0、Edition 2024。#24 的 Windows 检查失败后由 #25 修复，最新[手动 CI](https://github.com/pinpols/batch-toolkit/actions/runs/52703173230)含 Windows 通过，TS 6 主线、TS 7 并行验证 | 安装包签名、公证、DMG 与真机冷启动未在本轮验证 |
| dev-kit bd66ed3a5 | #14 保留 Bun 1.4.5、TypeScript 7.0.2 和 Biome 2.6.11，完成隔离评估。[手动 CLI](https://github.com/pinpols/dev-kit/actions/runs/52703189846) Ubuntu、Windows 通过 | 未见同 SHA 的主线 macOS 运行，未复测三平台单文件 |

## 证据范围

用 gh api、gh pr view 查询主线、检查和任务注解，git diff --exit-code origin/main HEAD 核对四个升级工作树。执行 python3 -B scripts/ci/check-sdk-runtime-alignment.py 及临时配对反例、cargo fmt --all -- --check、cargo fmt --manifest-path src-tauri/Cargo.toml -- --check、bun run typecheck、bun run golden:check。远端结果来自既有运行，未触发重跑。本轮未做整仓重建或生产环境验证。

## 16:56 补核 · 版本一致性和升级优先级

GitHub 四个 main SHA 未变。日常目录 HEAD 依次为平台 8c17a9936、控制台 8b2aee4f、工具箱 3a154c7、DevKit 236c897，均有本地修改。本轮使用与主线同树的升级工作树核查，不覆盖日常目录。

- 优先处理开发环境。三个 Node 工程的 .node-version 和 .nvmrc 均为 26.15.1，控制台 Docker builder 同版。本机 node -v 为 24.21.0，控制台有 engine-strict，建议按仓选择 26.15.1。本机 java -version 为 25.0.2，建议更新至 [25.0.5](https://www.oracle.com/java/technologies/javase/25-0-5-relnotes.html)。镜像实际 JDK 补丁未实测。
- 四仓开放 Dependabot 告警查询仅返回[控制台 #41](https://github.com/pinpols/batch-console/security/dependabot/41)。npm ls minimatch --package-lock-only --all 和 package-lock.json 第 10603 行确认开发依赖 11.0.10，公告修复下限 11.0.25。工具箱已锁定 11.0.28，可作为候选，先验干净安装、Lint、测试与构建。
- 后端 pom.xml 第 10 行为 Boot 4.2.1，运行时兼容约束第 12 行仍写 4.2.0。Wrapper 3.10.0 与 Dockerfile.app 第 20 行 Maven 3.9.16 分开维护，需核对构建一致性。未证明此差异导致预热超时。
- 两个 UI 工程锁定 Vite 8.4.6、Vitest 5.1.2、TypeScript 6.0.3。工具箱 CI 与 Release 使用 Rust 1.101.0，平台 Rust SDK 工程与 E2E 用 1.96.0，核心最低兼容 1.85 单独测试。DevKit 的 Bun、Biome 和 TypeScript 锁文件符合保留方案。以上不强求跨项目统一。
- python3 -B -m unittest scripts.ci.tests.test_check_sdk_runtime_alignment 通过 7 项。未重装依赖、替换工具链或执行新构建。开放告警查询不代表全依赖漏洞扫描。
