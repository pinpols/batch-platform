# MinIO 替代方案 · RustFS 与 SeaweedFS 同条件验证

2026-12-30 · BE-S3-1230 · **已完成选型、默认后端切换与基础设施层 `minio`→`oss` 纯重命名及 `mc`→`awscli` 解耦**：选定 **RustFS 1.1.0** 为默认自建 S3 兼容存储后端（实测证据见 [s3-backend-selection-2026-12-30.md](../verifications/s3-backend-selection-2026-12-30.md)）。批次 1（`#1710`）已切换 `docker-compose.yml`、`.env.example`、`setup-build-env` CI 预拉取、Testcontainers 默认实现（`TestObjectStoreContainers` 仅支持 `-Dbatch.test.storage.provider=rustfs|external`，默认 `rustfs`，已移除 `MinioObjectStoreContainer`；外部 MinIO/S3 端点通过 `external` 接入）、`deploy/ha/40-oss-rustfs.yaml` 与 `S3ObjectStoreTest` / `PreprocessStepObjectLoadIntegrationTest`；批次 2 已完成基础设施层 `minio`→`oss` 纯重命名（Compose 服务 `oss`/`oss-init`/`oss-volume-init`、HA 叠层 `docker-compose.oss-ha.yml`、环境变量 `OSS_*`、脚本目录 `scripts/oss/`、`scripts/data/init-oss.sh`、`scripts/lib/oss-cli.sh`、`scripts/local/oss-distributed-ha-drill.sh`）并彻底移除 `bitnamilegacy/minio` 与 `mc` 运行时依赖，统一切换至官方 `amazon/aws-cli:2.44.10`（Apache-2.0，非 root `10001:10001`）与标准 S3 Lifecycle JSON。多宿主生产 MNMD 纠删码与灾备演练（S3 生产候选）仍留待目标 Staging 环境补验。

## 决策范围

选出一个自建 S3 默认实现，保留 `BatchObjectStore`、AWS SDK Java v2、文件系统后端与外部 S3 配置。两个候选同等入围。若两者在可靠性和性能上相当，优先选择日常恢复与升级更省事的一方。RustFS 的部署简洁性是待验证假设。三项基础设施升级与存储切换分开，试验中固定 PostgreSQL、Kafka、Valkey 版本。

| 候选 | 公开依据 | 需要本项目验证的风险 |
|---|---|---|
| [RustFS 1.1.0](https://github.com/rustfs/rustfs/releases/tag/1.1.0) | [NVIDIA Nsight Operator](https://docs.nvidia.com/nsight-operator/UserGuide/index.html) 默认存储分析报告 | 发布说明披露特定集群千键批删超时。重测分布式 CopyObject、逐键错误、修复期间读写和升级回退 |
| [SeaweedFS 4.59](https://github.com/seaweedfs/seaweedfs/releases/tag/4.59) | [NVIDIA RAG Blueprint 2.6](https://docs.nvidia.com/rag/2.6.0/release-notes.html) 从 MinIO 改为 SeaweedFS | 验证 Filer 元数据与卷的一致恢复、故障切换、版本对应的生命周期能力和管理面隔离 |

两者项目均为 Apache-2.0，实施前核对实际镜像、附带组件许可、可用架构和维护公告。产品采用案例不能代替本项目的恢复证据。

## 已有证据与缺口

[9 月同条件验证](../verifications/s3-compatible-backend-comparison-2026-09-25.md)中 RustFS 1.0.0 和 SeaweedFS 4.47 均通过 3 项活体检查、8 MiB 重启读回和 32 对象迁移。120 秒单轮烟测有固定键覆盖和缓存效应，不能据此排名。历史 RustFS 分布式探针共用物理盘并绕过安全检查，出现的 CopyObject 500 需在合规拓扑复测。SeaweedFS 单进程结果也不能证明多节点可用性。

### S0 · 试验隔离与基线复现（平台工程）

- 先冻结候选完整镜像引用和摘要、机器架构、CPU 与内存限制、磁盘及可用空间、网络、JDK、SDK、超时和重试参数。每轮使用独立项目名、临时凭据、新卷、随机桶和 run ID。管理面只允许隔离网络访问。日志隐藏凭据和签名 URL。
- 复用 [RustFS 入口](../../scripts/local/rustfs-poc.sh) 和 [SeaweedFS 入口](../../scripts/local/seaweedfs-poc.sh)。用 `RUSTFS_POC_IMAGE`、`SEAWEEDFS_POC_IMAGE` 覆盖旧版本。两脚本末尾均调用[迁移脚本](../../scripts/local/s3-compatible-minio-migration.sh)，会加载本机环境并写入源端。实施时先拆出显式启用的迁移步骤，源端只允许专建的临时 MinIO，缺少明确隔离源则停止该步骤。禁止直接运行原脚本触碰日常服务。
- 纯契约可直接对隔离实例设置 `S3_COMPAT_POC_ENDPOINT`、`S3_COMPAT_POC_ACCESS_KEY`、`S3_COMPAT_POC_SECRET_KEY` 后执行下列命令。测试账户需要临时建桶权限，应用最小权限另测。检查当轮 Surefire XML，全部六个契约与负载方法都必须执行，零发现或条件跳过均不算通过。

```bash
./mvnw -B -pl batch-test-support -am -Dtest=S3CompatibleObjectStorePocTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

### S1 · 兼容与业务闭环（存储、Worker、Console）

| 必测项 | 验收与反例 |
|---|---|
| 接口和内容 | 同一数据清单验证空对象、中文、空格、加号、分隔符、metadata、Content-Type、Range、覆盖后立即读取、复制与跨页列举。逐项比长度、SHA-256 和键集合，禁止用 ETag 代替内容摘要 |
| 分片 | 现有 POC 强制 8 MiB 阈值、5 MiB 分片。补跑[应用默认值](../../batch-common/src/main/resources/batch-defaults.yml) 64 MiB 阈值和 16 MiB 分片。覆盖阈值前后各 1 字节、恰好阈值、长度不符、传输中断及中止后残留，确认实际请求路径 |
| 清理 | 0、1、999、1000、1001 键，含重复键、缺失键和无权限键。验证 HTTP 200 内逐项错误、超时后重新列举与幂等重试。仅在明确不支持批删时使用现有逐键回退。核对前缀外对象不变 |
| 身份和生命周期 | 错凭据拒绝、跨租户越权拒绝、TLS、密钥轮换。通过浏览器外部地址验证预签名 GET/PUT、CORS、过期拒绝。业务桶各前缀与 AI 附件整桶规则分别读回，并以隔离短周期样本证明到期删除和未到期保留 |
| 业务路径 | 真实 Console 上传 → 导入 → 处理 → 导出 → 分发 → 下载。按租户、批次和请求 ID 关联作业终态、数据库引用、回执、对象与 .chk。先确认内容再发布完成信号。中断重试无重复交付，失败不发布成功标记 |
| 降级 | 复用[对象存储故障演练](../verifications/object-store-fault-drill-2026-11-29.md)检查超时与 404 区分、readiness 摘流和恢复。保留 FilesystemObjectStoreTest 与加密、命名空间测试；原有 MinIO 专属测试逐项确认实际连接目标 |

### S2 · 可比性能（性能验证）

以下为建议试验参数。先测同机隔离 MinIO 基线，确认实际批量窗口、峰值与磁盘预算后锁定参数。负载端独立计量，候选串行运行，每轮轮换顺序。单机与集群分别出表，同档采用相同硬件预算、可用容量目标和容错目标，计入所有元数据服务消耗。

| 负载 | 到达方式与数据 | 指标 |
|---|---|---|
| 小文件 | 64 KiB 独立键，闭环并发 4、16、32，写入与回读各半 | 成功对象数/秒，PUT、GET 的 p95/p99 |
| 批量文件 | 1 MiB 与 128 MiB 分开，闭环并发 4、8；1 GiB 并发 1，按磁盘预算限制在途对象 | 有效 MiB/s、首字节延迟、分片重试、峰值内存 |
| 清理与真实作业 | 1000 与 1001 键各连续 30 批；相同 Worker 作业按固定到达率回放一轮峰值和一轮 1.5 倍峰值 | 批删逐项错误、积压排空时间、作业端到端 p95、重试与重复结果 |

每档预热 60 秒，稳定采样 300 秒，至少 3 轮。批删按固定批次计，作业跑至终态。使用固定种子生成不同内容，区分热键与新键，统计投递、接收、完成、失败、重试和残留。磁盘不足、负载机饱和或其他服务抢占时停测并重做。按轮保存原始分位数、CPU、RSS、磁盘与网络，三轮取中位数；吞吐极差超过中位数 15% 时查因重测。

建议入围线为正常负载零最终失败、批量窗口内完成、关键吞吐不低于对照的 90%、关键 p95 不高于对照的 120%。这些是试验建议值，须在开测前确认。无可比基线或未定义业务峰值时仅报告观测值，不宣布容量达标。

### S3 · 生产候选演练（存储与运维）

采用各版本支持的独立主机及磁盘拓扑，禁止绕过磁盘保护。先确定故障域、允许损失窗口及恢复时限。单机仅能获开发候选资格。目标环境不足则本阶段保持待验。

1. 分别在上传、复制和清理进行中，演练进程重启、单盘故障、单节点离线、网络中断，逐个恢复至健康再做下一项。记录恢复期间读写、修复进度、告警与解除。设计容错范围内已确认写入零丢失，超出范围必须明确失败。
2. RustFS 验证纠删码修复和千键批删；SeaweedFS 验证 Master 切换、Filer 元数据恢复与 Volume 副本一致。两端都要核对对象清单、业务索引和完成标记，记录人工步骤、耗时与额外磁盘成本。
3. 从独立备份恢复到空集群，校验桶策略、生命周期、加密密钥可用性、元数据及内容。计算实际 RPO、RTO；以事先确认的对象存储目标验收。另做一次版本更新与恢复旧环境演练，不假定磁盘格式可降级。

### S4 · 决策、切换与回退（平台负责人）

- **先淘汰再比较。** 错删、内容损坏、越权、虚假成功、确认写入丢失均阻断。缺证据记待验。仅一方通过 S0–S3 则选该方。两方通过时按恢复时间、人工步骤、同等可靠性下的资源成本、批量窗口余量依次比较。差异落在波动范围且运维成本相当时，优先 RustFS，并记录取舍。两方均未通过则维持现状，评估已有 Ceph RGW 或托管 S3。
- **交付批次。** 第一批仅补隔离入口与通用契约，第二批提交同条件结果和选型决定，第三批只切胜出方。同步 Compose、初始化和生命周期、健康探针、环境模板、Testcontainers、CI 预拉取、SIM、运维工具箱与[接入手册](../runbook/object-storage-s3-backends.md)。验证 PR Gate、Full Gate、存储 E2E 实际镜像。保留通用 S3 入口，移除对旧产品 CLI 和管理端口的默认依赖。
- **数据保护。** 清点需要保留的测试文件、AI 附件、历史版本和未完成上传。停写、排空、记录源清单，经 S3 复制，核对键、大小、哈希、版本映射和数据库引用。先禁用目标自动过期，按原保留期限处理复制后时间变化，再启用策略。应用、Worker 和签名地址同窗切换，旧链接按 TTL 排空或重新签发。
- **回退。** 校验不符或冒烟失败时立即暂停写入和自动清理，核对切换后的新增、覆盖、删除及业务回执，先回补差异再恢复旧端点和凭据。复验上传、处理、下载、清理及租户隔离。旧卷保留至回退窗口结束，另行确认清理。

## 验收记录

在[验证目录](../verifications/README.md)按轮记录 SHA、镜像摘要、拓扑、参数、命令、退出码、脱敏日志、清单差异、指标与中断清理结果。禁止写入密钥、签名链接和真实业务文件。结论分别给出开发可用、生产候选、正式切换三种状态。

| 阶段 | RustFS | SeaweedFS | 下一份证据 |
|---|---|---|---|
| S0 隔离 | ✅ 通过（`rustfs/rustfs:1.1.0@sha256:2b7ab5...`） | ✅ 通过（`chrislusf/seaweedfs:4.59@sha256:99e4fa...`） | [选型验证报告](../verifications/s3-backend-selection-2026-12-30.md) |
| S1 契约与业务 | ✅ 6/6 通过（25.38s，1001 批删 7.83s） | ✅ 6/6 通过（30.82s，1001 批删 12.65s） | 同上（Surefire 实测记录） |
| S2 性能 | ✅ 胜出（启动 1.07s / 内存 90 MiB / 读 117.9 MiB/s） | ✅ 通过（启动 4.47s / 内存 371 MiB / 读 75.6 MiB/s） | 同上（单机同条件对照） |
| S3 恢复 | ✅ 单机重启与迁移通过 / ⏳ 多节点 MNMD 待 Staging | ✅ 单机重启与迁移通过 / ⏳ 多节点待 Staging | 多宿主 Staging 故障演练 |
| S4 选型与切换 | ✅ **已切为默认自建 S3 后端并完成 `minio`→`oss` 纯重命名与 `awscli` 解耦**（Compose / Testcontainers / CI / SIM / Ops） | 备选归档 | 远端 PR/Full CI 与 Staging 演练 |
