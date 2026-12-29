# Java 25 LTS 平台升级方案

2026-12-30 · 本地实施与验证完成，待提交 PR 及 CI/隔离环境验收 · 后端基线 `f3e6f8881` · [当前待办](todo-master.md) BE-JDK-1230-01 · [本地验证记录](../verifications/jdk25-upgrade-verification-2026-12-30.md)

建议先验证 Temurin 25 运行现有 Java 21 产物。运行时切换与平台编译目标上调分别决策，后者需有明确的语言、API 或维护收益。两项均未实施。#698 曾因工具链兼容性和部署环境回到 21，不能沿用当时的扫描器结论，也没有本项目性能提升实测。

## 变更顺序与退出条件

| 阶段 | 工作与证据 | 继续条件 |
|---|---|---|
| 0 基线 | 固定同一提交、依赖、架构、容器限额和数据集。记录 JDK 补丁、镜像摘要、Maven Wrapper 版本、JVM 参数、现有 CI 结果及下述业务指标 | 21 环境可重复，已有失败单独归因 |
| 1 双版本验证 | 保持根 POM 的 java.version 和 maven.compiler.release 为 21。先用同一 21 构建的 JAR 分别在 21、25 运行，再用 25 构建 release 21 并在两种运行时验证。CI 保留 21 必需检查，新增 25 对照 | 构建、测试、扫描有效性及业务验收均满足，差异有解释 |
| 2 运行时迁移 | 在 deploy/docker/Dockerfile.app 分开替换运行和构建阶段，验证目标架构的镜像可用性、摘要、证书、时区、字体和原生库。固定 Maven 版本，保留旧镜像摘要。按下述顺序灰度 | 完整业务周期及回退演练通过后才调整默认运行环境 |
| 3 可选编译升级 | 独立变更平台 release 到 25，重跑全部检查，特别验证 major 69 字节码。复核根 Enforcer 对 SDK 构建的影响，禁止无差别提升下游最低 JDK | 若缺少明确收益或工具不兼容，停在 release 21 |

## 随迁清单

- 构建负责人核对 [根 POM](../../pom.xml)、.mvn/jvm.config、[共享构建动作](../../.github/actions/setup-build-env/action.yml)、显式指定 JDK 的 SDK 工作流、开发脚本和镜像。保留 JDK 签名校验。压测工具、外部示例和插件各自验证，避免改变对照负载。
- SDK 负责人保持 sdk/java 下 core、spring、testkit 三模块 release 21。检查发布 JAR 与传递依赖，使用独立 JDK 21 消费工程编译、启动示例并验证 claim、续租、report。只看 SDK 自身 class 版本不足以证明兼容。
- 固定 Spring Boot 4.2.0、Spring AI 2.1.0、MyBatis Starter 4.1.0 和数据库版本。优先验证 Lombok 注解处理、Mockito/Byte Buddy、JaCoCo、ArchUnit、PIT、Jazzer、OpenTelemetry 插桩及压缩库。仅对可复现阻塞单独升级，记录前后版本、失败样例和复测结果。
- 保持现有线程模型与 GC 配置。虚拟线程、ScopedValue、AOT 缓存和 GC 调优另做对照实验。实施时同步 README、[JVM 手册](../runbook/jvm-tuning-and-profiling.md)、[CI 手册](../runbook/ci.md)、开发基线和变更日志。

## 验证操作与判据

在隔离工作区分别选择 JDK 21 和 25，核对实际 Maven JVM，分别保留报告后再清理构建目录。以下为拟执行命令，另需运行仓库 PR、Full CI 与对应 SDK 契约测试。

```sh
java -version
./mvnw -version
./mvnw clean verify
./mvnw -Pspotbugs com.github.spotbugs:spotbugs-maven-plugin:spotbugs
```

SpotBugs 按 [过滤配置](../../config/quality/spotbugs-npe-filter.xml) 对 CORRECTNESS 下 NP、RCN、UWF 做人工复核。对有生产类的模块比对 target/spotbugsXml.xml 的分析类数、缺失类、解析错误和新增告警。空报告或无法解析须标记验证缺口，不能按零缺陷计。保留 [现有报告策略](../governance/soft-gates.json)，不新增全仓阻断规则。release 21 的结果不能替代 release 25 的扫描。

| 场景 | 验收证据 |
|---|---|
| Console、编排、Quartz | 真实 PostgreSQL 与 Kafka 环境，核对权限及租户隔离、事务回滚、跨业务日触发、misfire、暂停恢复与并发取消，逐笔比对触发和终态 |
| import、export、process、dispatch、atomic | 同批输入比对记录数、校验和与业务结果。覆盖超时、重试、租约失效、重复消息、Outbox 补发和新旧 Worker 混跑，要求无漏跑、重复业务副作用或跨租户读写 |
| 性能与观测 | 相同预热、并发和数据规模下每组至少三轮，保存吞吐、任务 P95、启动耗时、CPU、峰值 RSS、GC 暂停、连接池等待、Kafka lag 和 Trace 连续性。记录每轮值和中位数 |

建议评审阈值为吞吐中位数下降不超过 5%，任务 P95 和峰值 RSS 各增长不超过 10%，且满足既有 SLA 与资源上限。若基线波动超过阈值，扩大样本再判断。阈值待确认，不能视为已测结果。

## 灰度与撤回

经发布授权后，先在隔离环境完成混跑与回退。选试点租户的独立 Worker Pool，逐类放量，再验证 Console 和编排调度节点。确保只有既定调度集群负责触发。每步核对在途实例、租约、积压与审计，覆盖完整批次和跨日边界后再扩大。

出现业务不一致、持续积压、进程崩溃或超出验收阈值时停止放量。停止新版本接单并排空在途工作，核对租约后按发布清单恢复旧镜像与 JVM 参数。若已生成 Java 25 字节码，必须同时恢复旧 JAR。核对 Quartz 触发、Kafka 消费位置、Outbox 和终态，未经对账不批量重放。此次不引入数据库迁移或消息格式变化。

每阶段在 docs/verifications 下按实际日期记录提交、镜像摘要、环境、命令、报告、异常、回退结果和放行决定，回填本方案及待办。

## 实施进度回填（2026-12-30）

- **已完成（本地工作区，未建 PR）**：平台编译与运行目标升级至 JDK 25（`pom.xml`、`load-tests/pom.xml`、`Dockerfile.app` 固定 `maven:3.9.16-eclipse-temurin-25` 与 `eclipse-temurin:25-jre-jammy` 多架构 digest，CI `setup-build-env` / `sonar-gate` 切至 Temurin 25）；`sdk/java/{core,spring,testkit}` 硬锁 `<release>21</release>` 并经真实 JDK 21（584 用例 + 独立外部消费工程）验证；修复独立 PITest `@{argLine}` 兼容；同步落地移除 `-XX:+ZGenerational` + 防回归门禁（JEP 490）、Compact Object Headers（JEP 519）、`RlsTenantContextHolder` `ScopedValue` 升级（JEP 506）、本地脚本 AOT Cache 支持（JEP 514/515）及 JFR Method Timing 手册更新（JEP 520）。详见证据：[jdk25-upgrade-verification-2026-12-30.md](../verifications/jdk25-upgrade-verification-2026-12-30.md)。
- **待完成**：PR 提交与 GitHub Actions 全量 CI/E2E/Docker/SDK 工作流实跑、隔离环境三轮性能对照基准、以及发布授权后的混跑灰度与回退演练（保留旧 JDK 21 镜像 digest 记录于验证文档第一节）。
