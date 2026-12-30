# 开发与测试环境基础设施一次升级方案

2026-12-30 · BE-INFRA-1230 · 已实施并完成本机隔离验证（见[验证记录](../verifications/infra-upgrade-2026-12-30.md)）；待切换默认开发环境、远端 CI/PR 与回滚演练验收。基线为后端 `8c17a9936` 的 [.env.example](../../.env.example)、[Compose](../../docker-compose.yml) 和本机容器镜像。项目尚未投产，允许安排一次开发停机。一个 PR 交付三个版本，先在隔离环境逐项验证，再一起切换默认配置。MinIO 服务、初始化、镜像和卷全部保持原状。

## 目标与工程改动

| 组件 | 当前 → 目标 | 实施要点 |
|---|---|---|
| [PostgreSQL](https://www.postgresql.org/support/versioning/) | 17.11 → 19.0 | 新卷初始化平台库和业务库，沿用仓库初始化脚本与 Flyway。先验证 JDBC、Flyway PostgreSQL 模块及 Testcontainers 对 19 的支持，遇到不兼容时只升级必要依赖。 |
| [Kafka](https://kafka.apache.org/44/getting-started/upgrade/) | 4.1.2 → 4.4.0 | 新建 KRaft 数据卷，验证单节点和三节点控制器配置、监听地址、集群 ID 与存储格式化。由 kafka-init 重建 Topic，核对分区、副本和保留策略。 |
| [Valkey](https://valkey.io/download/) | 8.1.10 → 9.2.2 | 新卷启动，核实 Sentinel、ACL、持久化和客户端兼容性。同步 VALKEY_IMAGE_TAG 与兼容变量 REDIS_IMAGE_TAG。 |

- PG 主库、副本、业务分片和故障重入覆盖统一按[官方镜像目录约定](https://github.com/docker-library/docs/blob/master/postgres/README.md)挂载到 `/var/lib/postgresql`，核实 19 的实际 PGDATA、非 root 写权限和卷内持久化。同步副本入口、容量检查、Sim 临时客户端及运维工具箱的 19 版客户端。副本从新主库重新执行 pg_basebackup。
- 对齐环境模板与开发、测试覆盖值，排查本机旧 .env 遮蔽。同步 Compose 及 HA 叠层、Docker Bake、Dockerfile.ops-toolbox、TestContainerImages、独立缓存故障测试镜像、CI setup-build-env 预拉取和运行手册。应用客户端版本由依赖管理和兼容测试决定。
- 只切开发与隔离测试环境。保留现有 JDK、Node 和对象存储配置。无需生产滚动发布、双写或跨版本复制。

## 一次切换步骤

1. **确认数据范围。** 记录现有镜像、卷名、端口、配置来源和可用空间。检查手工配置、待处理作业、Outbox、Kafka 消费积压和 Valkey 持久状态。默认用可重建的测试数据。需要保留的数据库先逻辑备份并试恢复，涉及在途消息或幂等状态时先排空或制定一致恢复方案，未核清前保留现状。
2. **隔离试装。** 独立项目名、容器名、端口和新卷，核对渲染后的挂载与网络。只启动目标三项及必要初始化任务，不运行全栈重置。逐项验证后使用同一套配置联跑，确认不会连接旧实例。对象存储相关测试限隔离测试资源，禁止清理既有桶。
3. **切换默认环境。** 暂停提交和调度，等待执行中任务、消息及回执处理完毕，再停消费者和旧依赖。按 PG → Kafka → Valkey 顺序启用验收通过的配置与新卷，完成初始化再启动应用。用独立批次号冒烟，通过后再恢复正常开发写入。保留旧配置和旧卷，禁止 down -v。
4. **失败回退。** 任一初始化、持久化或业务断言失败即停止放行。停新应用和新依赖，恢复三项旧镜像、原挂载路径与原卷，核对库表、消费位点和业务状态后重跑冒烟。若已产生需保留的新写入，先导出并对账，禁止直接切回造成数据丢失。旧卷清理另行确认。

## 验收与退出条件

| 范围 | 必须取得的证据 |
|---|---|
| 版本和配置 | docker compose config 核对默认及 HA 配置，运行 scripts/ci/check-version-alignment.sh 和 check-infrastructure-utf8.py，记录实际镜像摘要与进程版本。 |
| PG | 空库迁移、再次启动无重复迁移，平台与业务库读写、Quartz 定时触发、分区 SQL、租户隔离通过。重建容器后标记行保留，副本可流复制。 |
| Kafka | Topic 初始化重复执行成功，生产消费、重启续读、消费者再均衡、重试与死信均有断言。三节点模式验证单节点故障恢复。 |
| Valkey | 验证缓存失效、Lua、锁续租与释放、配额计数、持久化重启及 Sentinel 切主后重连。 |
| 联合 | 跑通定时触发 → Outbox → Kafka → Worker → 回执 → 数据库终态，按请求 ID 核对无漏处理和重复业务结果。完成一次回退演练，记录 PR Gate 和 Full Gate 各自结果。 |

下一步先验证 PG 19 新卷初始化与 Flyway 全量迁移，再验证 Kafka 和 Valkey。后续将实际命令、版本、结果及未覆盖项记录到 [验证目录](../verifications/README.md)。本方案未执行切换或兼容性验收。
