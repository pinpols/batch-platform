### Changed

- 将 `TriggerOutboxRelay` 的超时 `PUBLISHING` 回收（`resetStalePublishing`）与积压采样（`sampleBacklog`）从 200ms 主轮询降频至每 5 秒执行一次（首次轮询立即执行），保持 `claimPendingBatch` 200ms 零延迟响应及原有配额/ShedLock 语义，空闲 DB SQL 从 20 QPS 降至约 5.6 QPS（降幅约 72%）。
