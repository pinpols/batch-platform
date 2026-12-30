# MinIO 替代选型与同条件验证报告（RustFS 1.1.0 vs SeaweedFS 4.59）

- **验证日期**：2026-12-30
- **关联方案**：[MinIO 替代方案 · RustFS 与 SeaweedFS 同条件验证](../plans/s3-backend-selection-2026-12-30.md)（`BE-S3-1230`）
- **验证环境**：macOS `aarch64` / 8 vCPU / Docker 29.10.2 / Eclipse Temurin JDK 25.0.5.1 / AWS SDK for Java v2（`S3ObjectStore`）；所有候选容器统一限定 `--cpus=2 --memory=2g`、独立卷、随机临时凭据与 `127.0.0.1` 随机端口映射，未触碰日常 `batch-minio`。

## 一、冻结镜像基线（S0）

| 角色 | 镜像与不可变摘要 | 架构 | 许可证 |
| --- | --- | --- | --- |
| 基线对照 | `bitnamilegacy/minio:2025.7.23-debian-12-r1@sha256:ba958aa5e12c8b1426dd95de61d8f1ed14741efa0ec730019ed57086930a4299` | `arm64` / `amd64` | AGPL-3.0（遗留停更镜像） |
| 候选 A | `rustfs/rustfs:1.1.0@sha256:2b7ab5b97481d4670de29826b09999ec809ad94e1825cec39642023477742620` | `arm64` / `amd64` | Apache-2.0 |
| 候选 B | `chrislusf/seaweedfs:4.59@sha256:99e4fa17c0e5e449e75faa67957a6216b4c342f9c5ab868474c25d5f028c3aef` | `arm64` / `amd64` | Apache-2.0 |

S0 隔离整改已落地：
- [s3-compatible-minio-migration.sh](../../scripts/local/s3-compatible-minio-migration.sh) 移除默认加载 `.env.local`，改为强制要求显式传入隔离源端 `S3_MIGRATION_SOURCE_*`（缺失则以退出码 2 中止）。
- [rustfs-poc.sh](../../scripts/local/rustfs-poc.sh) 与 [seaweedfs-poc.sh](../../scripts/local/seaweedfs-poc.sh) 固定上述 1.1.0 / 4.59 摘要，迁移演练改为显式 `S3_POC_RUN_MIGRATION=1` 开启。

## 二、S1 应用层 S3 契约实测（`S3CompatibleObjectStorePocTest`）

执行命令（三方均执行同一 6 项测试，无跳过）：

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 25) \
S3_COMPAT_POC_ENDPOINT="<isolated-endpoint>" \
S3_COMPAT_POC_ACCESS_KEY="<ephemeral-ak>" \
S3_COMPAT_POC_SECRET_KEY="<ephemeral-sk>" \
S3_COMPAT_POC_LOAD_SECONDS=15 \
./mvnw -B -pl batch-test-support -Dtest=S3CompatibleObjectStorePocTest -Dsurefire.failIfNoSpecifiedTests=false test
```

| 测试用例 | MinIO 2025.7.23 | RustFS 1.1.0 | SeaweedFS 4.59 |
| --- | ---: | ---: | ---: |
| `shouldRejectInvalidCredentials`（非法凭证 403） | ✅ 0.026 s | ✅ 0.040 s | ✅ 0.030 s |
| `shouldExerciseApplicationS3Contract`（上传/下载/Range/Copy/分页/预签名 PUT+GET/分片/批删） | ✅ 1.365 s | ✅ 1.347 s | ✅ 1.456 s |
| `shouldHandleSpecialKeysEmptyObjectOverwriteAndContentType`（0B 空对象、中文/空格/`+` 键、覆盖读回 SHA-256、Metadata/Content-Type、长度不符拒写） | ✅ 0.095 s | ✅ 0.062 s | ✅ 0.104 s |
| `shouldHandleBatchDeleteBoundariesAndPreserveUnrelatedPrefix`（0/1/1001 键含重复与缺失键、前缀外保护） | ✅ 9.395 s | ✅ 7.829 s | ✅ 12.649 s |
| `shouldSupportBucketLifecycleRoundtrip`（前缀 + 整桶生命周期规则写入/读回/删除） | ✅ 0.044 s | ✅ 0.043 s | ✅ 0.058 s |
| `shouldRunComparableThirtySecondMixedLoad`（4 并发 1 MiB 混合读写 15s） | ✅ 15.036 s | ✅ 15.017 s | ✅ 15.501 s |
| **合计（6 项，0 失败 / 0 跳过）** | **27.27 s** | **25.38 s** | **30.82 s** |

## 三、S2 同条件性能与 S3 本地恢复/迁移实测

统一在 `--cpus=2 --memory=2g` 隔离容器与独立卷上串行执行（65 MiB 大对象分片读写、16 MiB 重启持久化 SHA-256 核对、32 对象 / 589,824 B 隔离 MinIO 迁移核对）：

| 指标 | MinIO 2025.7.23 | RustFS 1.1.0 | SeaweedFS 4.59 |
| --- | ---: | ---: | ---: |
| 冷启动至 S3 端口就绪 | 1.51 s | **1.07 s** | 4.47 s（Master 就绪后 S3 网关仍异步启动，无独立 S3 ready 探针） |
| 空载 / 负载内存 RSS | 201.7 MiB / 231.2 MiB | **21.86 MiB / 90.29 MiB** | 67.26 MiB / 371 MiB |
| 65 MiB 分片 PUT / GET 吞吐 | 53.0 / 34.5 MiB/s | **54.1 / 117.9 MiB/s** | 43.0 / 75.6 MiB/s |
| 16 MiB 容器重启后 SHA-256 读回 | ✅ PASS | ✅ PASS | ✅ PASS |
| 隔离 MinIO → 目标 32 对象迁移 | N/A（源端） | ✅ PASS（589,824 B SHA-256 一致） | ✅ PASS（589,824 B SHA-256 一致） |
| 运维与端口兼容性 | 9000 API / 9001 Console | **9000 API / 9001 Console，单二进制，独立 `/health`** | 8333 S3 / 9333 Master / 23646 Admin，生产需四角色拓扑 |

## 四、选型结论与 S4 切换状态

- **最终选型**：已选定并切换至 **RustFS 1.1.0（`rustfs/rustfs:1.1.0@sha256:2b7ab5b97481d4670de29826b09999ec809ad94e1825cec39642023477742620`）** 作为默认自建 S3 兼容存储后端。
- **决策依据**：双方均完整通过 S1 6 项扩展契约、重启持久化与隔离 MinIO 迁移；RustFS 1.1.0 在冷启动（1.07s vs 4.47s）、负载内存（90.29 MiB vs 371 MiB）、65 MiB 读取吞吐（117.9 vs 75.6 MiB/s）、1001 键批删（7.83s vs 12.65s）、独立 `/health` 探针与单二进制运维简洁性上全面占优，且原生兼容 9000/9001 端口约定。
- **S4 切换范围与边界**：
  - **已切换**：`docker-compose.yml`（`minio` 服务切至 `rustfs/rustfs:1.1.0`、非 root `10001:10001`、`/data` 与 `/health` 探针）、`.env.example`、`.github/actions/setup-build-env/action.yml` CI 预拉取、`TestContainerImages.RUSTFS`、`RustFsObjectStoreContainer`、`TestObjectStoreContainers` 默认 provider、`S3ObjectStoreTest`、`PreprocessStepObjectLoadIntegrationTest`、`health-check-infra.sh` 与 `inspect-dependencies.sh`（优先 `awscli` `s3api head-bucket`，回退 `mc`）；保留 `BatchObjectStore`、AWS SDK Java v2、文件系统后端与外部 S3 配置（`TestObjectStoreContainers` 支持 `-Dbatch.test.storage.provider=rustfs|external`，默认 `rustfs`，外部 MinIO 或其他 S3 兼容端点通过 `external` 配合 `batch.test.storage.endpoint` / `access-key` / `secret-key` 接入）。
  - **多节点生产 HA / 纠删码（S3 生产候选）**：⏳ **待目标多宿主 Staging 环境补验**（单机 Docker 不具备独立多盘/多主机故障域，不以单机结果替代多节点 MNMD 纠删码修复与备份 RTO/RPO 验收）。
