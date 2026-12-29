# Java 25 LTS 平台升级与兼容改造本地验证记录（2026-12-30）

- **日期**：2026-12-30
- **代码基线**：`main` `f3e6f8881` + 本地工作树未提交改造（按用户要求未提交、未建 PR）
- **关联方案与待办**：[Java 25 LTS 平台升级方案](../plans/jdk25-upgrade-plan-2026-12-30.md) · [当前待办](../plans/todo-master.md) `BE-JDK-1230-01`
- **本地验证环境**：
  - 平台 JDK：`OpenJDK 25.0.2+10-69`（arm64，macOS 15.7.3）
  - SDK 兼容对照 JDK：`Eclipse Temurin 21.0.12.1+1-LTS`（arm64）
  - 构建工具：`./mvnw`（Apache Maven `3.10.0`，wrapper `3.3.4`）
  - 容器运行时：OrbStack Docker Engine `29.10.2`（API `1.57`）

---

## 一、核心升级与同步兼容修复清单

| 维度 | 变更前 | 变更后 | 说明与回退基线 |
|---|---|---|---|
| 根 POM 编译目标 | `java.version=21`、`maven.compiler.release=21` | `java.version=25`、`maven.compiler.release=25` | 平台 11 个主模块产出 `major 69` 字节码；Enforcer `requireJavaVersion` 保留 `[21,)` 以放行 JDK 21 独立构建 SDK，平台模块由 `javac --release 25` 快速失败拦截 JDK 21 |
| Java SDK 三模块 | 仅属性 `<maven.compiler.release>21</maven.compiler.release>` | 额外在 `maven-compiler-plugin` 硬锁 `<release>21</release>` | 防御外部 `-Dmaven.compiler.release=25` 覆盖；实测全部类文件严格为 `major 65` |
| `load-tests` 模块 | `release=21` | `release=25` | 与平台基线对齐，Gatling 3.15.1 编译通过 |
| Docker 构建/运行镜像 | `maven:3.9.16-eclipse-temurin-21@sha256:a972570be789ee5c9fa23446a8914ac7327560b5c022f662cfa9452aef829f18`<br>`eclipse-temurin:21-jre-jammy@sha256:bce52ea7da1f72e6bf5bec505e63b6eb55ba79ad1226903579f77eab1a80139a` | `maven:3.9.16-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976`<br>`eclipse-temurin:25-jre-jammy@sha256:61902da0fe68cdaaf5f17c467b2caefad3fe5c82c8de7bc5a994b6d3cb32c9d0` | 均核验 Docker Hub 多架构 manifest（含 `linux/amd64` + `linux/arm64`）；保留 Jammy 基底避免混入 OS 升级变量，旧 digest 保留于此用于回退 |
| CI 共享构建与 Sonar | `setup-build-env` 默认 `21`、`sonar-gate.yml` `21` | 切至 Temurin `25`（保留 `verify-signature: true`） | `sdk-contract-parity.yml`、`sdk-release-validation.yml`、`sdk-orchestrator-e2e.yml` 保持 JDK `21`，持续验证 JDK 21 SDK ↔ JDK 25 平台兼容 |
| `.mvn/jvm.config` | 无 JDK 23+ 专有参数 | 保持原样不加 `--sun-misc-unsafe-memory-access` | 避免复发 #698 事故（JDK 21 下 SDK 构建会因未知 flag 直接启动失败） |
| PITest `@{argLine}` 兼容 | 根 POM 未定义 `<argLine/>` 默认值，独立运行 `pitest:mutationCoverage` 报 `NoSuchFileException: {argLine}` | 根 POM `<properties>` 补充 `<argLine/>` 空默认值 | 独立运行 `pitest:mutationCoverage` 通过（变异杀死率 83%） |

---

## 二、同步落地的 JDK 25 高价值技术改造

| 改造项 | 对应 JEP | 落点 | 收益与回退边界 |
|---|---|---|---|
| 移除已废弃 `-XX:+ZGenerational` + 防回归门禁 | JEP 490 | `helm/batch-platform/values.yaml`、`templates/orchestrator.yaml`、`scripts/ci/check-production-overlay-safety.py` + 单测 | 消除 JDK 25 启动告警 `Ignoring option ZGenerational; support was removed in 24.0`，`-XX:+UseZGC` 即默认且唯一分代 ZGC；门禁拦截再次回流 |
| 启用紧凑对象头（Compact Object Headers） | JEP 519 | `helm/batch-platform/values.yaml`、`helm/values-prod.yaml`、`deploy/docker/compose/app.yml`、`scripts/local/{start-all,restart}.sh` | JDK 25 正式特性，对象头 12–16B → 8B，已实测兼容 G1GC 与 ZGC；异常时移除单参 `-XX:+UseCompactObjectHeaders` 即可回退 |
| `RlsTenantContextHolder` 升级为 `ScopedValue` | JEP 506 | `batch-common/.../RlsTenantContextHolder.java` + 新增 `RlsTenantContextHolderTest.java` | 全仓 100% 生产调用方均走 `runWithTenant(...)` 词法作用域；切换为不可变 `ScopedValue` 绑定 + 空值哨兵遮蔽外层租户，异常自动解绑且虚拟线程友好，同时保留 `set`/`clear` 兼容层给既有测试 |
| 本地脚本升级支持 AOT Cache | JEP 514/515 | `scripts/local/start-all.sh`、`scripts/local/restart.sh` | 从旧版 `.jsa` 升级为 `-XX:AOTCacheOutput` / `-XX:AOTCache`（`.aot`），默认 `SKIP_AOT=1`/`SKIP_CDS=1` 关闭零侵入，按需开启 |
| JFR Method Timing & Tracing 手册启用 | JEP 520 | `docs/runbook/jvm-tuning-and-profiling.md` | 正式启用 `jdk.MethodTiming` 诊断示例，移除“当前 JDK 21 不可用”限制 |

**明确暂不激进改造（留待独立对照实验）**：
- `BATCH_CONSOLE_VIRTUAL_THREADS_ENABLED` 保持默认 `false`（JEP 491 虽已消除 `synchronized` pinning，生产开启仍须独立 A/B 压测验证 Hikari 等待与 SSE 稳定性）；
- 严禁 `--enable-preview`（Structured Concurrency JEP 505 / Stable Values JEP 502 仍为 Preview，继续由 `check-no-enable-preview.sh` 全仓阻断）；
- 固定 Spring Boot `4.2.0`、Spring AI `2.1.0`、MyBatis Starter `4.1.0` 不跨版本升级。

---

## 三、工具链与兼容性实测矩阵（OpenJDK 25.0.2 + major 69）

| 工具 / 插件 | 版本 | 状态 | 实测证据 |
|---|---|---|---|
| `javac` + `maven-compiler-plugin` | JDK 25.0.2 / `3.16.0` | `PASS` | 全 17 模块 `clean test-compile` 零错误零告警（`failOnWarning=true` + `-Xlint:deprecation,unchecked`） |
| Lombok | `1.18.48` | `PASS` | 全 17 模块注解处理通过；仅打印 JEP 498 `sun.misc.Unsafe::objectFieldOffset` 告警（无阻塞） |
| Spotless + Palantir | `2.44.5` / `2.92.0` | `PASS` | 全 17 模块 `spotless:check` 全部通过（`spotless-lib 3.1.2` 打印 `Unsafe::staticFieldBase` 告警，无阻塞） |
| PMD | `3.28.0` (PMD `7.17.0`) | `PASS` | `./mvnw -pl '!batch-e2e-tests' pmd:check` 全 16 模块通过 |
| SpotBugs | `4.10.5.0` (core `4.10.5`) | `PASS` | 实测 `batch-common` Pass 2 完整扫描 439/439 类、`batch-orchestrator` 检出 3 条 `NP_*` 存量告警，`errors=0`、`missingClasses=0`（注：带 `includeFilterFile` 时 XML 汇总属性 `total_classes` 显示 0，以 debug Pass 2 实际扫描计数与缺陷检出确认已解析 major 69） |
| ErrorProne + NullAway | `2.51.0` / `0.12.3` | `PASS` | `./mvnw -Pnullaway -pl batch-common compile`（`release=25`）编译通过 |
| ArchUnit | `1.5.1` | `PASS` | `batch-common`、`batch-orchestrator`、`batch-console-api` 全套 `*ArchTest` / `*ConventionTest` 在 major 69 上全过 |
| JaCoCo | `0.8.16` | `PASS` | major 69 字节码插桩与 `jacoco:report` 通过 |
| Mockito / Byte Buddy | `5.24.0`（Boot 4.2 管理） | `PASS` | `-javaagent` + `--enable-native-access=ALL-UNNAMED` 全量单测无故障 |
| PITest | `1.30.1` | `PASS` | 修复根 POM `<argLine/>` 后独立运行 `pitest:mutationCoverage` 通过（`RlsTenantContextHolder` 12 变异体杀 10 = 83%，行覆盖 89%） |
| Jazzer | `0.30.0` | `PASS` | `SecurityBoundaryFuzzTest` 在 JDK 25 上插桩并 1/1 通过 |
| Gatling (`load-tests`) | `3.15.1` | `PASS` | `load-tests/pom.xml` `release=25` 编译 10 份模拟脚本通过 |

---

## 四、实际执行命令与结果

| 检查项 | 命令摘要 | 结果 |
|---|---|---|
| 全 17 模块 Spotless + `clean test-compile` | `JAVA_HOME=$JDK25 ./mvnw -B -ntp -o spotless:check && ./mvnw -B -ntp -o -T 1C clean test-compile` | `PASS` |
| 全仓字节码 major 版本全扫 | Python `struct` 校验 11 个平台模块与 3 个 SDK 模块全量 `.class` | `PASS`（11 平台模块全部 `69`，3 SDK 模块全部 `65`） |
| 全平台 PMD 检查 | `JAVA_HOME=$JDK25 ./mvnw -B -ntp -o -pl '!batch-e2e-tests' pmd:check` | `PASS` |
| 全平台非 IT 单元/架构/规约测试（JDK 25） | `JAVA_HOME=$JDK25 ./mvnw -B -ntp -o -pl '!batch-e2e-tests' -Dtest='!*IntegrationTest,!*LiveTest,!*E2ETest,!*ChaosTest,!*Toxiproxy*,!ArchiveDiagnosticCadenceProbeIT' test` | `PASS`（**8,917** 用例，0 失败、0 错误、17 条件跳过） |
| `ScopedValue` + `COH` + `G1GC/ZGC` 定向测试 | `RlsTenantContextHolderTest,RlsTenantSessionSupportTest` 分别在 `-XX:+UseCompactObjectHeaders -XX:+UseG1GC` 与 `-XX:+UseCompactObjectHeaders -XX:+UseZGC` 下运行 | `PASS`（各 10/10，无 `ZGenerational` 告警） |
| 真实 PostgreSQL 17 RLS 集成测试（JDK 25） | `JAVA_HOME=$JDK25 ./mvnw -B -ntp -o -pl batch-test-support -Dtest='RlsTenantIsolationIntegrationTest,RlsStrictModePreflightIntegrationTest' test` | `PASS`（**13/13**，`postgres:17.11`） |
| 真实 PostgreSQL 17 Flyway 405 迁移集成测试（JDK 25 + ZGC + COH） | `JAVA_HOME=$JDK25 ./mvnw -B -ntp -o -pl batch-orchestrator -Dtest='WorkflowSingleJobPromotionMigrationIntegrationTest' -DargLine='-XX:+UseCompactObjectHeaders -XX:+UseZGC' test` | `PASS`（**1/1**，405 迁移全量成功） |
| JDK 25 构建 SDK + 真实 JDK 21 全量 SDK 测试 | JDK 25 带 `-Dmaven.compiler.release=25` 构建 SDK → 校验全为 `major 65` → `JAVA_HOME=$JDK21 ./mvnw -pl sdk/java/core,sdk/java/spring,sdk/java/testkit -am test` | `PASS`（core 569 + spring 7 + testkit 8 = **584** 用例，0 失败） |
| 外部独立 JDK 21 消费工程冒烟 | 独立临时 Maven 工程（JDK 21）消费 JDK 25 构建的 `batch-worker-sdk` + `spring-boot-starter` 并启动 Spring Boot 4.2.0 上下文 | `PASS`（1/1，`Runtime.version().feature()==21`） |
| JDK 21 平台编译快速失败反例 | `JAVA_HOME=$JDK21 ./mvnw -pl batch-common clean compile` | `PASS`（预期拒绝：`不支持发行版本 25`） |
| 治理、安全与配置门禁 | `check-production-overlay-safety.py` + 单测 2/2、`check-no-enable-preview.sh`（298 文件）、`check-version-alignment.sh`、`check-script-governance.py`（93 项）、`check-github-action-pinning.py`（29 文件）、`check-pr-full-gate-parity.py`、`check-shell-portability.py` & `check-shell-scripts.sh`（226 文件）、`test_pmd_parameter_policy.py`、`actionlint`、`zizmor v1.30.1`、`helm template` 渲染核验 | `PASS`（全部 0 错误、`zizmor` 0 findings） |

---

## 五、未运行 / 待后续环境验收边界

以下项目超出本机单机离线验收范围，不得视为已通过：
1. **GitHub Actions 实跑**：PR Gate、Full CI Gate（含全量 20 分片 E2E）、CodeQL manual build、SonarQube Gate、Docker Bake 构建与 Trivy 扫描，以及 SDK 三条 JDK 21 工作流实跑；
2. **Toxiproxy 混沌集成测试**：本机网络拉取 `ghcr.io/shopify/toxiproxy:2.5.0` 超时未执行，须在 CI / 具备镜像可达性的环境复跑；
3. **三轮性能与观测对照基准**（吞吐、任务 P95、峰值 RSS、GC 暂停、启动耗时与 Trace 连续性）：须在固定数据集与容器限额的隔离环境对 JDK 21 vs JDK 25（及 COH 开关）完成三轮采样对照；
4. **隔离环境混跑、灰度放量与回退演练**：须经发布授权后按方案灰度顺序执行，并使用本文第一节记录的 JDK 21 镜像 digest 验证回退路径。
