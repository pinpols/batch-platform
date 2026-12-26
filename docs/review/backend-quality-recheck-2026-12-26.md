# Trigger Outbox 与 SIM 修复复核

2026-12-26，`fix/backend-quality-2026-12-26`，基线 `90d38885d` 加当前未提交修复，含新增参数类及预检 SQL。对照[首轮报告](backend-quality-2026-12-26.md)复核四项，进度见[待办总表](../plans/todo-master.md)。建议保留 Java 修复，SIM 仍有三条失败路径。

## P2 · BUG-1226-03 · 6c 独立运行可能删除旁批 outbox 后失败

[22-trigger-stage6c.sh](../../scripts/sim/22-trigger-stage6c.sh) 第 98–100 行直接执行[共享夹具](../../test-data/sim/sim-stage6c-trigger-fixtures.sql)第 251–259 行，没有 6d 新增的预检。批次 sim_a 会匹配 sim_a-extra-storm-000。新加的 outbox 删除立即提交，后续删除请求被 Workflow 外键拒绝。6d 第 16–24 行有相同删除条件，正常情况下会被预检提前拦下，但也会误拒绝带连字符的旁批。

隔离 PostgreSQL 17.11 使用 V297 原 SQL 与 V247 等价的 Workflow 外键，运行夹具两条 DELETE。第一次 psql 因外键退出 3，第二次仅为读回结果在错误后继续，确认请求剩 1 行，outbox 剩 0 行。建议两个入口统一在停服务前按业务请求 ID 集合检查冲突，拒绝复用时取消夹具中的批次删除。若需支持重跑，须按完整引用关系在事务中清理。验收应证明旁批和被拒绝批次的所有原始记录保留。

## P2 · BUG-1226-03 · 6d 预检失败也会停用调度

[24-trigger-stage6d.sh](../../scripts/sim/24-trigger-stage6d.sh) 第 44–67 行先注册 EXIT，第 92–99 行才检查批次。抽取原函数至预检结束的脚本段，用 Bash 函数替代 docker 和 curl，模拟预检返回 1。退出码为 1，同时捕获 [UPDATE](../../scripts/sim/sql/disable-trigger-stage6c-jobs.sql) 和两个 workflow 的 unregister 请求。未对真实服务执行这些操作。建议预检通过后、开始修改夹具时再启用清理。冲突和查询失败均应断言零写入、零注销，进入夹具阶段后仍需验证退出清理。

## P2 · BUG-1226-02 · 注入已隔离，等待与最终统计仍混批

6d 第 451–488 行精确注入和返回集合核对有效，实测只更新 ta 的 sim_a-outbox-000，tb 同名记录和旁批不变。但第 496–501、518–524、546–547 行仍按 LIKE 统计。只有 ta 的 simXa-outbox-000、sim_ab-storm-000 和 tb 同名记录时，sim_a 预检返回 0，[待发数](../../scripts/sim/sql/count-trigger-stage6d-pending-outbox.sql)与[非终态数](../../scripts/sim/sql/count-trigger-stage6d-non-terminal.sql)却各返回 2，导致本轮误报失败。建议将精确请求集合复用于 storm 等待、最终断言和诊断输出。回归时加入下划线、相同前缀、连字符及跨租户反例，并确认本轮残留仍会失败。

## 已通过与验证范围

- BUG-1226-01 的领取改为单条 CTE，返回最新尝试次数。双连接跳锁、退避期不可重领和旧 token 回写均有测试。BUG-1226-04 的 null 处理通过同批正常消息单测和 GIVE_UP 持久化测试。
- `./mvnw -o -pl batch-trigger -am -Dtest=TriggerOutboxRelayTest,TriggerOutboxClaimFenceMapperIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false test` 首次 23 通过、3 跳过。按 `docker context inspect` 设置 OrbStack 的 DOCKER_HOST 和 TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock 后重跑，23 单测和 3 集成测试全部通过，0 跳过。
- `bash -n` 分别检查 22、24 脚本，`python3 scripts/ci/check-script-governance.py` 与 `python3 scripts/ci/tests/test_sim_worker_readiness.py SimInfrastructureIsolationTest.test_quartz_fault_stages_use_selected_runtime_instead_of_shared_trigger_name` 通过。SQL 反例使用 `docker run --rm -i --network none --pull never --user postgres --entrypoint bash postgres:17.11` 临时最小表。未执行完整 SIM、真实 Trigger 重启、Kafka 双实例或远端 CI。
