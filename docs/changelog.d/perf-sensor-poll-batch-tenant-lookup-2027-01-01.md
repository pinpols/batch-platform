### Changed

- 优化 `SensorPollScheduler.scan()` 的租户解析路径：新增仅投影 `id, tenant_id` 两列的批量查询 `WorkflowRunMapper.selectTenantIdsByIdsAnyTenant`，将单 tick 最多 50 次 `select *`（含大 JSONB 快照）的 N+1 查询收敛为 1 次去重 `IN` 查询，保持单节点 `REQUIRES_NEW` 事务与 fail-closed 租户上下文语义不变。
