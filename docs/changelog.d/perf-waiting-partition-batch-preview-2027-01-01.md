### Changed

- 优化 `WaitingPartitionDispatchScheduler` 的候选预加载与空表扫描路径：新增按租户隔离的批量查询 `JobTaskMapper.selectByPartitionsAndSeq` 与 `JobInstanceMapper.selectByIds`，将单 tick `2N` 次点查（每分片各查一次 `job_task` 与 `job_instance`）收敛为每租户至多 2 次批量查询（`<= 2T`），并在 `job_partition` 为空时短路跳过无效空范围查询；完整保留租户 RLS 上下文、逐分片容错隔离、公平排序及 `REQUIRES_NEW` 准入重验语义。
