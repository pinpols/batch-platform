# 基础设施升级本地隔离验证（BE-INFRA-1230）

日期：2026-12-30。基线：`batch-platform` `main` `4aa774545`（Node 26 升级后）。范围：PostgreSQL `17.11 → 19.0`、Kafka `4.1.2 → 4.4.0`、Valkey `8.1.10 → 9.2.2`；MinIO 镜像、初始化与卷保持原状。验证环境：macOS Darwin 24.6.0 arm64、Docker 29.10.2（OrbStack）、OpenJDK 25.0.2、Maven Wrapper 3.10.0。旧运行栈（`batch-postgres-primary` 等）未停止、未迁移、未删除旧卷；以下均在独立 Compose project/新卷/临时端口和 Testcontainers 中执行。

## 镜像与进程版本

| 组件 | 镜像/实际版本 | 镜像摘要（Docker Hub index/RepoDigest） |
|---|---|---|
| PostgreSQL | `postgres:19.0`；`PostgreSQL 19.0 (Debian 19.0-2.pgdg13+1) aarch64`；`PGDATA=/var/lib/postgresql/19/docker` | `sha256:a3b48114862b375a73475637947e96ac529f8833eb805f85e9b3c7257e5f03e8` |
| Kafka | `apache/kafka:4.4.0`；`kafka-topics.sh --version` 输出 `4.4.0` | `sha256:833b867a9585a141da455dc2b57431c65cbccb27f11c91f694444cca9f777e0f` |
| Valkey | `valkey/valkey:9.2.2`；`valkey-server --version` 输出 `v=9.2.2` | `sha256:4f4df4329a2987d49cc51196136f523cbba2f8bd331cca23a7d85ca058e2d28d` |
| MinIO | 保持 `bitnamilegacy/minio:2025.7.23-debian-12-r1` | 未修改 |

## 静态与配置门禁

- `docker compose --env-file .env.example -f docker-compose.yml config`、叠加 `docker-compose.kafka-ha.yml`、`docker-compose.redis-sentinel-ha.yml`、`deploy/docker/compose/pg-failover-rejoin.yml`、`--profile replica --profile biz-shard` 全部解析成功。
- `bash scripts/ci/check-version-alignment.sh`：全部对齐；`python3 scripts/ci/check-infrastructure-utf8.py`、`check-production-capacity-governance.py`、`check-script-governance.py`、`check-docs-structure.py`、`check-changelog-sync.py`、`check-github-action-pinning.py` 全部通过。
- `test_compose_release.py`、`test_init_kafka_topics.py`、`test_check_github_action_pinning.py` 通过（27 项）；`check-production-capacity-governance.py` 等静态检查通过。

## PostgreSQL 19.0

- 独立 Compose project `infra-verify` 使用新卷 `postgres-primary-data-v19` / `postgres-replica-data-v19`，按官方目录约定挂载 `/var/lib/postgresql`；空卷初始化生成 `batch_platform`、`batch_business`、`postgres`、`template0/1`，`show data_directory` 为 `/var/lib/postgresql/19/docker`，非 root `postgres` 用户可写。
- 写入 `public.infra_verify_marker` 后重启主库，标记行仍为 `persist-v19`；启动副本后 `pg_is_in_recovery()=t`、`pg_stat_wal_receiver.status=streaming`、标记行已复制。
- `bash scripts/local/pg-replica-failover-drill.sh`（隔离 project、新卷）通过：流复制追平、停止主库并提升 standby 后可写、旧主以独立空卷重新 `pg_basebackup` 后追平；演练退出清理临时 project/卷。
- `RlsTenantIsolationIntegrationTest` 6/6 通过（Testcontainers `postgres:19.0`）；`LocalFlywayPlatformMigrationsIntegrationTest` 13/13 通过（空库全量迁移/重复迁移/关键迁移边界/种子与目录清单；407 个迁移 validate 通过）。
- PostgreSQL 19 将 `NOT NULL` 约束作为独立 `pg_constraint` 目录对象，平台目录清单由 1910 条变为 5170 条、业务目录清单由 122 条变为 393 条（仅 `CONSTRAINT` 行计数/摘要变化；列/索引/分区/策略/关系/例程/序列/触发器行均保持不变），已审阅后更新清单；V371 与 V376→V379 的对象变化断言同步允许对应 NOT NULL 约束。
- PostgreSQL 19 按 SQL 标准将 `ON DELETE RESTRICT` 拒绝返回 SQLSTATE `23001`（此前为 `23503`）；`PipelineProgressArchiveIntegrationTest` 的父实例删除断言已按 PG19 语义改为 `23001`，并单独复跑 17/17 通过。
- 已知边界：Flyway `12.11.0` 日志提示 PostgreSQL 19 高于其已验证版本 18，但全量迁移/校验通过，未为消除提示强行升级 Flyway 大版本；目标环境需继续观察 Flyway 对 19 的正式支持。

## Kafka 4.4.0

- 单节点隔离 Compose：`kafka-init` 创建 17 个 Topic，`batch.task.dispatch.import` 为 3 分区/RF=1/min.insync.replicas=1；重启 broker 后 Topic 保留；`kafka-init` 重跑成功且幂等。
- 三节点叠加层（独立 project、3 个新 `kafka-data-*-v44` 卷）：3 个 broker 就绪，Topic `batch.task.dispatch.import` 为 RF=3、ISR=1,2,3、`min.insync.replicas=2`、`unclean.leader.election.enable=false`；停止 `kafka-2` 后 ISR 降为 `1,3`，重启后恢复 `1,2,3`。
- `QuartzMisfireRecoveryIntegrationTest` 9/9 通过（Testcontainers Kafka 4.4.0，真实 PG19/MinIO/Valkey），覆盖 Quartz misfire 恢复与 outbox。

## Valkey 9.2.2

- 单节点隔离 Compose：`valkey-server` 9.2.2 启动健康；SET/GET 成功；重启后 AOF 键 `infra:verify:key=valkey-9.2.2` 保留。
- `redis-sentinel-ha-drill.sh`（`COMPOSE_ENV_FILE=.env.example`，隔离 project）通过：1 主 2 从 3 Sentinel、`WAIT 2` 复制确认、停止主节点后自动切主、切换前数据可读、切换后可写、旧主重新加入并追平；退出清理临时 project/卷。
- `ShedLockConfigurationIntegrationTest` 5/5 通过（真实 PG19/Kafka4.4/MinIO/Valkey9.2，RedisLockProvider 命名空间与互斥）；`QuotaRuntimeStateIntegrationTest` 12/12 通过（真实数据库/Redis 配额状态）；`ConsoleQueryCacheRedisFaultIntegrationTest` 1/1 通过（`valkey/valkey:9.2.2-alpine`）。
- 测试隔离备注：`ShedLockConfigurationIntegrationTest` 与 `QuotaRuntimeStateIntegrationTest` 在同一个 Maven 调用共享容器数据库时，后者登记的 `quota-runtime-state=database` 会触发 stateful backend guard 拒绝前者加载上下文；分别单独运行均通过，本轮未改动生产逻辑。
- ACL：本地 Compose 未配置自定义 Valkey ACL（使用镜像默认用户）；未验证自定义 ACL/ACL 文件，保留为目标环境配置项。

## 完整任务链路

- `ImportPipelineE2eIT#shouldImportAndPersistBusinessRecords_whenJobDispatchedAndClaimed` 1/1 通过：真实 PostgreSQL 19.0、Kafka 4.4.0、Valkey 9.2.2、MinIO（旧镜像保持）下完成派发→Worker 认领执行→回执汇聚→JobInstance/Task 成功终态与业务结果落库。因本机 Testcontainers Ryuk 容器启动间歇超时，本次本地运行使用 `TESTCONTAINERS_RYUK_DISABLED=true`；测试容器退出后已清理，无残留。

## 未覆盖与切换边界

- 未切换现有运行中的旧开发栈、未停止旧容器、未迁移/删除旧卷；旧 `.env.local` / `.env.test` / `.env.prod` 仍保留旧版本值，切换默认开发环境前需按方案步骤同步并确认旧卷保留。
- 未构建/运行 `deploy/docker/Dockerfile.ops-toolbox` 镜像（其中 PostgreSQL 客户端 major 与 Kafka 镜像 digest 已同步，仍待镜像构建环境验证）；未运行 SIM 全链路与生产级容量/长稳。PR #1707 的 PR Gate 通过；合并后 Full CI 在 `Unit & IT / 01 Orchestration & Core` 暴露上述 PG19 `23001` 断言差异，已由后续修复 PR 更新断言并复跑该测试类通过，Full CI 需在修复合并后复核。
- 未验证目标集群/生产部署、MinIO 替换、Valkey 自定义 ACL、Kafka 与 PG 的跨版本原地迁移（本方案采用新卷初始化）。
