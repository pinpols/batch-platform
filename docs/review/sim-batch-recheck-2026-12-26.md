# SIM 6c/6d 批次隔离二次复核

2026-12-26，`fix/backend-quality-2026-12-26`，基线 `90d38885d` 加当前未提交改动。对照[上轮复核](backend-quality-recheck-2026-12-26.md)，三条失败路径在下述范围内通过。另发现 6c 原有等待逻辑仍会混批，已登记[待办](../plans/todo-master.md)。

## P2 · BUG-1226-05 · 6c 可能提前结束等待并误报失败

[6c 入口](../../scripts/sim/22-trigger-stage6c.sh)第 307–327 行按 [终态数](../../scripts/sim/sql/count-trigger-stage6c-storm-terminal.sql)退出等待，再统计[成功数](../../scripts/sim/sql/count-trigger-stage6c-storm-success.sql)。两条 SQL 第 4 行仍使用 LIKE。设置 STORM_COUNT=1，ta 下 simXa-storm-000 已成功，sim_a-storm-000 仍在运行。原 SQL 的终态数和成功数均为 1，但逐请求查询返回 LAUNCHED、RUNNING，脚本会提前退出轮询并报错。本批成功后总数为 2。逐请求检查仍能拦截未成功请求。此问题在基线已存在。

建议两条查询都复用 storm_ids，与逐请求检查一致。验收时只有旁批成功应继续等待，本批完成后应恰好计 1。状态报告的 API 范围也应核对，保留定时触发的独立时间范围。

## 上轮三项与证据

- 6c/6d 夹具已移除请求与 outbox 删除语句。静态检查确认原部分删除路径消失，未执行完整 Quartz 夹具。
- 分别提取两个入口从 cleanup_trigger_fixtures 定义至 EXIT 注册的原脚本，用 Bash 函数替代 docker 和 curl。冲突与 SQL 失败分别退出 1、3，均无清理 SQL 和注销请求。通过后正常退出执行一次清理和两次注销。共 6/6。
- OrbStack 未运行，原生 PostgreSQL 17.11 包下载超时。用临时 Node 脚本在 PGlite 0.3.15（PostgreSQL 17.5 WASM）最小表加载 V297，替换 psql 变量后执行仓库 SQL。下划线、共同前缀、连字符旁批与跨租户记录下，6d 预检、待发、非终态及 storm 终态均为 0，两项诊断为空。加入本批后冲突可检出，注入只返回本批一行，待发及非终态各为 1，完成后均归零。6c 反例用同一组数据验证。
- 两入口分别执行 `bash -n`，以及 `python3 scripts/ci/check-script-governance.py`、`python3 scripts/ci/tests/test_sim_worker_readiness.py SimInfrastructureIsolationTest.test_quartz_fault_stages_use_selected_runtime_instead_of_shared_trigger_name` 均通过。未重跑 Java、原生 PG 17.11、完整 SIM、服务启停及远端 CI。
