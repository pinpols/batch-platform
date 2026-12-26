# 后端代码与工程质量复核

2026-12-26，`main@90d38885d`，审查前工作区干净。按[架构约束](../agent-baseline.md)和[测试约定](../coding-conventions.md)抽查近期重试、测试隔离和更名变更。四项发现的状态统一维护在[待办总表](../plans/todo-master.md)。仅记录建议，未修改实现。

## 按风险排序的发现

### P2 · BUG-1226-01 · 旧候选可以提前重领刚失败的消息

[Relay](../../batch-trigger/src/main/java/io/github/pinpols/batch/trigger/application/TriggerOutboxRelay.java) 第 238、289–322、453–470 行与 [Mapper](../../batch-trigger/src/main/resources/mapper/TriggerOutboxEventMapper.xml) 第 49–68、83–93 行。查询和领取之间没有覆盖两者的事务。A 读出到期行后停顿，ShedLock 到期，B 领取、发送失败、递增次数并写入下次时间。A 恢复时只按 ID 和 NEW/FAILED 判断，能拿到新 token，之后仍用旧次数计算退避和放弃阈值。已有 token 能拦旧 ACK，无法拦这次新领取。

最小 PostgreSQL 验证按独立提交顺序执行 Mapper 的 selectPending 两次、B 领取、B 失败回写（次数 1→2，延后 4 秒）、重新查询、A 用旧 ID 领取。新查询返回 0 行，A 仍更新 1 行，状态为 PUBLISHING 且下次时间在未来。仅复现 SQL 交错，未实跑双实例锁失效。

建议用短事务内的一次候选选择与更新返回领取行，按返回的最新次数处理，Kafka 发送留在事务外。另一种小改法是领取时重验到期条件和候选次数。验收需覆盖退避期零发送、到期后使用最新次数、达到上限转 GIVE_UP，并保留旧 token 回写失败用例。

### P2 · BUG-1226-02 · 模拟重试会改到其他批次

[环境入口](../../scripts/sim/env-common.sh) 第 21 行接受自定义批次。[重试注入](../../test-data/sim/sim-stage6d-trigger-outbox-retry.sql) 第 4–13 行将批次拼入 LIKE 模式。以 sim_a-outbox- 为前缀，原 SQL 将 ta 下 sim_a-outbox-000 和 simXa-outbox-000 都从 PUBLISHED 改成 FAILED（UPDATE 2）。下划线匹配任意一个字符。清理使用更宽的批次前缀，还匹配 sim_ab-dedup。影响限于模拟环境同租户，未观察到生产数据变化。

建议复用 [Stage 6d](../../scripts/sim/24-trigger-stage6d.sh) 第 482–489 行的精确请求集合做注入与核对，校验受影响行数。清理也要按本轮身份限定。回归需覆盖下划线、共同前缀、另一租户及零命中，验证旁批状态和 token 原样保留。

### P2 · BUG-1226-03 · 有历史引用时重跑在准备阶段中断

Stage 6d 第 117–122 行以 ON_ERROR_STOP 顺序执行 [6c](../../test-data/sim/sim-stage6c-trigger-fixtures.sql) 第 251–253 行和 [6d](../../test-data/sim/sim-stage6d-trigger-fixtures.sql) 第 16–22 行所在脚本。6c 已先删请求，6d 同样先删父行。有 outbox 时，原 [V297](../../db/migration/V297__protect_trigger_outbox_request_reference.sql) 外键使 6c 删除报 23503，psql 退出 3。仅交换 6d 两条语句仍会失败。前序语句也可能已提交。

优先在停止 Trigger 和写入前拒绝复用已有批次，并明确提示换批次号。若要求原地重跑，复用受控清理流程，核对 Workflow、Job 和等待记录等引用后按依赖顺序事务清理。验收需覆盖新批次、残留 outbox、已有实例及中途失败，确保拒绝时无副作用，不放松外键。

### P3 · BUG-1226-04 · JSON 字面量 null 无法退出领取循环

Relay 第 334–336、366–380 行将空返回值视为已处理。JSONB NOT NULL 可存 JSON 字面量 null，反序列化返回空对象引用且不抛异常，未调用 markFailed，超时回收又不递增次数（Mapper 第 96–105 行）。[常规事件构造](../../batch-common/src/main/java/io/github/pinpols/batch/common/event/DomainEvent.java) 将空 payload 转为空 Map，未发现常规入口会写入该异常值，风险限于异常数据。

在 [Relay 单测](../../batch-trigger/src/test/java/io/github/pinpols/batch/trigger/application/TriggerOutboxRelayTest.java) 第 352–368 行的副本中仅替换输入为字符串 "null" 并改方法名，验证 GIVE_UP 的断言失败。建议明确区分解码成功与空值，沿用带 token 的 GIVE_UP 回写，补同批有效消息正常投递与超时后不再重领的断言。

## 工程控制与验证边界

| 领域与责任 | 当前证据 | 建议与未验证项 |
|---|---|---|
| Trigger 领取与回写 | [现有集成测试](../../batch-trigger/src/test/java/io/github/pinpols/batch/trigger/integration/TriggerOutboxClaimFenceMapperIntegrationTest.java) 第 76–105 行覆盖重领后旧 token | 补领取前停顿的双连接测试。此次未执行原集成套件 |
| SIM 验收脚本 | 6d 第 444–467 行统计已发布数和实例数，随后逐请求查成功 | 补注入实际命中集合断言，保留逐请求成功校验。未运行整套 SIM |
| Orchestrator 测试隔离 | WaitingLaunchIdentityIntegrationTest 第 75–91、153–158 行调用 destroy 停调度 | 未复现历史竞态。若后续复发，检查启动时已在执行的任务和共享上下文，暂不扩大改造 |
| 仓库更名与文档 | git grep 在 scripts、.github、Java 未命中旧仓名。文档结构和日期在 pre-commit、PR、Full 有入口 | 未核验远端配置或 CI 结果。未发现需单独立项的代码风格违规 |

本次为后端风险抽查，未逐项执行全量规约、前端、SDK、Worker、性能、预发布或生产验证。优先补对应失败用例，再做局部修复。没有依据新增通用静态门禁。

## 复核命令与证据层级

- 临时 git archive 副本，JDK 21，加入上述单个反例后执行 `./mvnw -o -pl batch-trigger -am -Dtest=TriggerOutboxRelayTest -Dsurefire.failIfNoSpecifiedTests=false test`。编译完成，原 22 项通过，新增 1 项失败，0 跳过，Maven BUILD FAILURE。
- 两个独立的 `docker run --rm -i --network none --pull never --user postgres --entrypoint bash postgres:17.11` 临时实例，以 initdb、pg_ctl 和 `psql -v ON_ERROR_STOP=1` 执行最小表验证。第一组使用原 V297、重试 SQL 和 6c 删除语句。第二组从 Mapper XML 展开单 ID 与绑定值执行上述顺序。未加载完整 Flyway、Spring 或 Kafka。
- `bash -n scripts/sim/24-trigger-stage6d.sh`、`python3 scripts/ci/check-schema-governance-assets.py` 通过。`bash scripts/ci/check-migration-safety.sh` 因无迁移变更跳过。
