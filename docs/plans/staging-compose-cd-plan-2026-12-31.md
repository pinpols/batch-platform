# Staging 环境建设与 CD 闭环实施方案

2026-12-31 · STG · 待实施，目标环境验收 **0/10**。排期归[统一待办](todo-master.md#platform-evolution)，发布机制见 [Compose CD 路线](../runbook/compose-cd-roadmap.md)、[发布解耦方案](release-decoupling-remediation-plan-2026-12-31.md)与[前端生产部署门禁方案（FE-REL-1231）](https://github.com/pinpols/batch-console/blob/main/docs/engineering/production-deploy-gates-and-optimization-plan.md)。

后端基线 `main@82c33c315`，前端基线 `main@126d3100`（已含 PR `#612`–`#614` 的 OCI/Compose 标签治理、`smoke-docker-image.sh` 容器冒烟、Nginx 协议透传/SSE 隔离/`=404`、Compose 只读根文件系统与 Provenance/SBOM）。两仓未提交修改均不计入候选。当前没有指定主机、域名、环境凭据或已验收版本。下文 A、B 代表相邻的两个独立发布版本，实际执行时填写各自的 releaseId、双仓完整 SHA 和逐服务 digest。

## 1. 选择一条主机路径

首次以尽快验证 CD 为目标时优先按量云主机。已有 Mac mini 或计划长期运行时直接走第二条。两条路径共用 Linux 发布包与验收表，结果按主机和架构分开记录。

| 路径 | 初始化顺序 | 接入前必须确认 |
|---|---|---|
| 云服务器 | Ubuntu 24.04 LTS amd64，起步 8C / 32 GB / 200 GB SSD。划分系统、数据和发布目录，配置私网、DNS、反向代理和 HTTPS | 部署通道有受控来源，公网仅开放必要的 Web 入口。确认磁盘告警、快照和异机备份，按量资源设费用上限与释放日期 |
| Mac mini | 建议 M4 32 GB / 512 GB。OrbStack 创建专用 Ubuntu 24.04 ARM64 机器，配置专用用户、SSH 和持久化目录，检查重启后机器及服务能否自动恢复 | 在非交互 SSH 会话确认 Docker daemon 所在主机、网络、挂载路径和资源上限。若共用 macOS Docker 或无法隔离开发环境，改用独立 Linux VM 或云主机。核实休眠、断电恢复和隧道重连 |

规格只用于起步。按空闲、全栈、业务峰值分别采集宿主机与容器内存、swap、磁盘增长、IO 等待和 Kafka lag。单机不验收 HA，暂不引入 K3s、自建制品平台或生产晋级。

## 2. 任务分工与依赖

| 编号 | 优先级 / 负责方 | 依赖 | 交付与退出条件 |
|---|---|---|---|
| STG-01 | P0 运维 | 选定路径 | 主机清单、部署用户、域名、外部网络与备份位置，完成第 3 节连通性检查 |
| STG-02 | P0 双仓发布维护者 | 可与 01 并行 | 双仓候选清单和镜像架构报告，核对前后端、迁移任务、数据与观测组件的目标平台，缺镜像即阻断 |
| STG-03 | P0 后端 / DBA | 可与 01 并行设计，联验依赖 01、02 | 对齐预迁移，分别提交空库、带历史数据升级、迁移失败阻断和旧应用兼容证据 |
| STG-04 | P1 运维 / 双仓 | 01–03 | 完成 A 首发和 B 升级，归档 01–07 验收证据 |
| STG-05 | P1 运维 / QA / DBA | 04 | 在隔离环境验证自动及手动回滚、重启恢复，归档 08–10；失败保留现场 |
| STG-06 | P2 性能 / 运维 | 05 | 在约定负载和时长下长稳运行，另做异机恢复，记录吞吐、积压、资源余量、实际 RPO/RTO，再决定扩容或多节点演练 |

## 3. 主机和环境接入清单

1. 在目标 Linux 上准备 Bash、Python 3、curl、tar、OpenSSH、Docker Engine 和支持 `!reset` 的 Compose v2。以部署用户经 SSH 运行下列只读检查，确认客户端与服务端架构、上下文和磁盘均符合清单。Docker 控制权按主机高权限管理，凭据独立于开发机。
   ```bash
   uname -m
   command -v bash python3 curl tar
   docker context show
   docker version
   docker compose version
   docker info --format '{{.Name}} {{.Architecture}} {{.DockerRootDir}}'
   df -h
   ```
2. 预建专属外部网络，独立启动或接入 PostgreSQL 平台库和隔离业务库、Kafka、Valkey、RustFS。按[外部依赖覆盖文件](../../deploy/docker/compose/app.external.deploy.yml)配置 `APP_EXTERNAL_NETWORK`、`BATCH_PLATFORM_DB_URL`、`BATCH_DATASOURCE_BUSINESS_URL`、`BATCH_KAFKA_BOOTSTRAP_SERVERS`、`COMPOSE_REDIS_HOST`、`COMPOSE_REDIS_PORT`、`BATCH_S3_ENDPOINT`。从应用网络验证解析、连接、授权、Kafka 广播地址和专属桶读写。当前 CD 使用 `external`，不会代建这些依赖。
3. 准备专用目录，例如 `DEPLOY_ROOT=/srv/batch-staging`，其下保留 incoming、releases 和 state；私有文件例如 `DEPLOY_ENV_FILE=/etc/batch/staging.env`，限部署用户读取，放在发布包外。按实际 Compose 渲染补齐数据库账号、内部认证、JWT、存储等独立凭据。使用只读拉取凭据验证 GHCR，保留 A、B 完整发布目录及配置版本。
4. 在 GitHub 的 `staging` Environment 设置上述两个路径变量和 `STAGING_URL`（HTTPS）。Secrets 为 `DEPLOY_SSH_HOST`、`DEPLOY_SSH_PORT`、`DEPLOY_SSH_USER`、`DEPLOY_SSH_PRIVATE_KEY`、`DEPLOY_SSH_KNOWN_HOSTS`、`STAGING_E2E_USERNAME`、`STAGING_E2E_PASSWORD`。通过独立渠道核对主机指纹。E2E 仅用隔离租户和测试数据，记录权限及清理范围，不记录凭据值。
5. 分别验证两条链路。Web 可走反向代理或 HTTPS Tunnel，须从验收 Runner 和手机验证证书、登录、SSE 持续连接及回调地址。部署和两种回滚均须能通过 SSH/SCP 到达同一主机。现有工作流使用 GitHub 托管 Runner，家宽仅打通 Web 时仍阻塞。可另行接入私网，或调整部署及回滚作业使用隔离的专用 Runner，禁止其处理不可信 PR；构建仍留在托管 Runner。完成前不开放任意来源 SSH 或 Docker API。

## 4. 发布顺序与停止条件

1. 从后端 main 手动触发 [Staging 工作流](../../.github/workflows/compose-cd.yml)，显式填前端 main 可达的完整 `frontend_sha`。先用 `deploy_staging=false` 仅构建，核对 manifest 的 `commits.backend`、`commits.frontend`、全部服务 digest 和目标架构。在解包后的 backend 目录执行 `bash scripts/deploy/compose-release.sh plan ../release-manifest.json` 检查发布计划。再次触发会重新构建，必须以实际部署 run 的清单重新核对，不能沿用试构建结论。
2. **迁移待对齐**。[发布脚本](../../scripts/deploy/compose-release.sh)默认 Staging 预迁移关闭、生产开启。拟在 Staging 远端部署命令显式传入 `BATCH_RELEASE_PRE_MIGRATE=1`，核实脚本进程实际取值，不能仅写入 Compose 环境文件。按[基线重整方案](flyway-baseline-consolidation-plan-2026-12-31.md)先判断历史库是否支持原地升级。禁止改写已应用校验和或清库制造通过。仅允许重建时单列空库证据，增量验收保持未完成。
3. 目标与恢复边界确认后，使用 `deploy_staging=true` 首发 A。核对远端 stable 清单和真实业务结果。首发失败无 previous 时停止流量、保留日志和数据，修复后重试；不得假定能自动回滚。升级 B 前备份并验证 A 能在升级后结构上运行。迁移失败需确认尚未替换业务容器并交 DBA 处置。
4. B 成功后核实 stable=B、previous=A。分别安排独立演练，每次先恢复并核对起始版本对。使用隔离候选验证容器启动失败、部署后 Playwright 失败两条路径，核查实际恢复目标和原运行失败状态。取消或跳过作业须单独查状态。人工回滚走[独立工作流](../../.github/workflows/compose-cd-rollback.yml)，选择 `staging`、填写 `ROLLBACK staging` 与 `expected_current_release_id`，核实数据库和外部影响后确认不可逆声明。
5. 镜像回退不撤销 Flyway、消息、业务写入和文件。旧应用不兼容时停止自动回退演练，隔离写入并评估前向修复或独立恢复。恢复失败保留 `RECOVERY_REQUIRED` 现场，停止重复发布，核对任务租约、消息、文件与业务账后再决定恢复。临时主机退出前先导出脱敏证据、确认备份可恢复，再按批准范围撤销凭据、隧道及释放资源。

## 5. 目标环境验收表

每轮在 [验证记录目录](../verifications/README.md) 按日期留档，记录环境、架构、run 链接、版本对、配置版本、命令、预期与实际、脱敏证据和责任人。每项标明通过、失败、阻塞或未执行，仅证据齐全才勾选。故障注入、重启和真实写入须先明确目标、影响和清理范围。

| 项 | 通过条件与证据 |
|---|---|
| [ ] 01 联合版本 | 对照实际运行的双仓 SHA、releaseId、manifest、制品及每个服务 digest |
| [ ] 02 架构 | 目标主机按 digest 拉取并运行全部所需镜像，核对平台索引、实际架构与健康结果 |
| [ ] 03 首发 | 新建隔离环境部署 A，逐波健康、stable、审计记录及前端版本均一致 |
| [ ] 04 迁移 | 空库建库、保留历史行的增量升级、失败阻断分别有 Flyway 历史、业务数据对账和容器版本证据 |
| [ ] 05 入口 | HTTPS、证书链、外层 `X-Forwarded-Proto` 透传、手机真机登录及 SSE 正常，按启用范围实测 PWA、Passkey 和 OIDC |
| [ ] 06 前端 | 同一 run 的部署、smoke、`check-security-headers.mjs`（含 `/version.json` `no-store` 与 `/sw.js` `no-cache`）、全量 E2E、视觉、跨浏览器和 Lighthouse 结果可追溯（对齐 `FE-REL-1231`） |
| [ ] 07 业务 | Import、Export、Process、Dispatch、Atomic 各跑真实样例，从页面到实例、任务、最终文件或业务库逐项对账，记录 requestId |
| [ ] 08 自动回滚 | 启动失败与验收失败分别留证，原发布仍失败，恢复后核实上一稳定 digest、读写与在途任务无重复副作用 |
| [ ] 09 手动回滚 | 核对 B → A 的审计、版本、健康和业务结果，错误当前版本应拒绝执行 |
| [ ] 10 重启 | 主机重启后验证网络、依赖、容器、隧道、任务续跑与终态，核查无漏处理、重复投递或重复出账 |

10/10 仅表示该环境完成本轮验收。生产另核对[晋级工作流](../../.github/workflows/compose-cd-production.yml)、有效的成功 Staging run、环境审批和恢复条件；故障演练 run 不作晋级来源。
