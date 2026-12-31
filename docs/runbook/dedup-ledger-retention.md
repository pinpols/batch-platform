# 幂等 dedup ledger 与短期凭证留存治理

> 适用版本:Flyway 平台基线 `V7__platform_runtime_execution_and_partitions.sql`（三大全局幂等台账均已建 `created_at` B-tree 索引）。
> 关联表:`batch.outbox_event_dedup_key`、`batch.job_instance_dedup_key`、`batch.idempotency_record`；短期凭证与事件别名表 `batch.replay_operation_preview_token`、`batch.batch_day_replay_preview_token`、`batch.trigger_request_idempotency_alias`、`batch.external_event_delivery`、`batch.external_event_delivery_alias`。
> 关联 runbook:[pg-table-partitioning.md](./pg-table-partitioning.md)(大表分区)、[backup-and-pitr.md](./backup-and-pitr.md)(容量护栏)。

## 1. 现状:三大全局幂等台账默认只增不删

平台在 `V7` 维护三张全局幂等台账，用于防止 outbox 事件重发、job instance 重复创建及关键写操作重复执行（防复活）:

| 表 | 主键 / 唯一约束 | 清理索引 | 写入时机 |
|---|---|---|---|
| `batch.outbox_event_dedup_key` | PK `(tenant_id, event_key)` | `idx_outbox_event_dedup_key_created_at (created_at)` | 每次 outbox 事件首次落库(`OutboxEventMapper` insert 同事务写入) |
| `batch.job_instance_dedup_key` | PK `(tenant_id, dedup_key, run_attempt)` | `idx_job_instance_dedup_key_created_at (created_at)` | 每次 job instance 创建(`JobInstanceMapper` insert 同事务写入) |
| `batch.idempotency_record` | PK `(id)` / UK `(tenant_id, idempotency_key)` | `idx_idempotency_record_created_at (created_at)` | 关键业务写操作经 `DatabaseIdempotencyGuard` / `ConsoleIdempotencyMapper` 执行前落库 |

**三张台账不启用在线自动删除**:它们随业务量线性增长，不会在业务请求中自动收缩。这是有意为之——
幂等判定窗口理论上无上界（极端场景：数月后重放同 key 的消息或命令），自动删除会打开“删完即可复活”的窗口，
因此采用**索引加速 + 低峰人工/受控批处理按保留期分批清理**兜底。

## 2. 增长量级估算

按行宽估算（`tenant_id` + 幂等键 + 扩展负载/时间戳 ≈ 数百字节/行，含主键、唯一索引与 `created_at` 清理索引放大按 ~550B/行计）:

| 业务量级 | outbox 事件/天 | instance/天 | idempotency_record/天 | 三表年增行数 | 年增磁盘(含索引) |
|---|---|---|---|---|---|
| 小(单租户) | 1 万 | 2 千 | 3 千 | ~550 万 | ~3 GB |
| 中(压测基线 20 jobs/s 峰值折算日均) | 50 万 | 10 万 | 15 万 | ~2.7 亿 | ~140 GB |
| 大（多租户峰值负载） | 200 万 | 50 万 | 60 万 | ~11.3 亿 | ~590 GB |

结论:小量级三五年内无感；中量级起一年内主键 B-tree 深度与 VACUUM 成本开始可见，**建议中量级以上按季度执行第 4 节清理**。

## 3. 建议策略:随业务行归档,N 个月后批量清

原则:**dedup 行的生命周期跟随其守护的业务行**。业务行（`outbox_event` / `job_instance` / 对应写命令）已被归档/清理超过
保留期后，对应 dedup 行不再有幂等价值——重放同 key 的上游此时早已超时终止。

- 推荐保留期 `N = 6 个月`（≥ 2× 业务表归档周期，留足审计回溯余量；可按租户合规要求上调）。
- 清理前置条件:确认对应业务表（`batch.outbox_event` / `batch.job_instance`）中早于截止日的行已完成归档，且 `batch.idempotency_record` 截止期大于所有外部/上游客户端的最大重试窗口。
- 节奏:每季度一次，业务低峰窗口执行；单批 `LIMIT 50000` 分批删，依托三张表的 `(created_at)` B-tree 索引走范围扫描，避免数百 GB 全表顺序扫描、长事务和 WAL 突发。

## 4. 清理 SQL 模板

```sql
-- ========== 0) 评估:先看要删多少（均命中 created_at B-tree 索引） ==========
SELECT count(*) FROM batch.outbox_event_dedup_key
 WHERE created_at < current_date - INTERVAL '6 months';
SELECT count(*) FROM batch.job_instance_dedup_key
 WHERE created_at < current_date - INTERVAL '6 months';
SELECT count(*) FROM batch.idempotency_record
 WHERE created_at < current_date - INTERVAL '6 months';

-- ========== 1) 分批删除(每批 5 万行,循环执行至删净) ==========
-- outbox 事件 dedup:
WITH victims AS (
    SELECT tenant_id, event_key
      FROM batch.outbox_event_dedup_key
     WHERE created_at < current_date - INTERVAL '6 months'
     LIMIT 50000
)
DELETE FROM batch.outbox_event_dedup_key k
 USING victims v
 WHERE k.tenant_id = v.tenant_id
   AND k.event_key = v.event_key;

-- job instance dedup:
WITH victims AS (
    SELECT tenant_id, dedup_key, run_attempt
      FROM batch.job_instance_dedup_key
     WHERE created_at < current_date - INTERVAL '6 months'
     LIMIT 50000
)
DELETE FROM batch.job_instance_dedup_key k
 USING victims v
 WHERE k.tenant_id = v.tenant_id
   AND k.dedup_key = v.dedup_key
   AND k.run_attempt = v.run_attempt;

-- 全局操作幂等记录(idempotency_record):
WITH victims AS (
    SELECT id
      FROM batch.idempotency_record
     WHERE created_at < current_date - INTERVAL '6 months'
     LIMIT 50000
)
DELETE FROM batch.idempotency_record r
 USING victims v
 WHERE r.id = v.id;

-- ========== 2) 批间提交 + 观测 ==========
-- 每批之间 COMMIT 并 sleep 数秒;观察 pg_stat_activity 无长锁、复制延迟正常再继续。

-- ========== 3) 收尾:回收空间 ==========
VACUUM (ANALYZE) batch.outbox_event_dedup_key;
VACUUM (ANALYZE) batch.job_instance_dedup_key;
VACUUM (ANALYZE) batch.idempotency_record;
-- 若删除量占表比例 > 30% 且需要立刻还盘,评估 pg_repack(不锁表);普通 VACUUM 不还 OS 磁盘。
```

## 5. 短期预览凭证与幂等别名表 TTL / 留存收口

除上述三张长期幂等台账外，平台还有以下短期一次性预览凭证及请求别名/事件回执表，按各自生命周期分别收口：

| 表 | 生命周期与保留窗口 | 清理机制 |
|---|---|---|
| `batch.replay_operation_preview_token` | 预览有效期 5 分钟；已消费凭证保留 24 小时供短时幂等重提 | `ReplayOperationPreviewTokenCleanupScheduler` 每小时低峰自动清理（ShedLock `replay_operation_preview_token_cleanup`，逐租户在 `FORCE RLS` 短事务内每批删除最多 500 行，覆盖未消费过期行与已消费超 24h 行） |
| `batch.batch_day_replay_preview_token` | 预览有效期 5 分钟；已消费凭证保留 24 小时 | `BatchDayReplayService#preview` 触发 `BatchDayReplayPreviewTokenMapper#deleteExpired` 有界清理（单批 500 行） |
| `batch.trigger_request_idempotency_alias` | 跟随父 `batch.trigger_request` | 外键 `fk_trigger_request_idempotency_alias_request` 带 `ON DELETE CASCADE`；父 `trigger_request` 清理/归档时自动级联删除，无需独立清理作业 |
| `batch.external_event_delivery` / `batch.external_event_delivery_alias` | 跟随外部事件回执留存期（建议 ≥ 6 个月，与业务日归档对齐） | `external_event_delivery_alias` 通过 `fk_external_event_delivery_alias_delivery (ON DELETE CASCADE)` 自动随父行删除；按季度在低峰分批删除超期 `external_event_delivery` 即可同步收回别名表空间（注意受强制 RLS 约束，运维手工删除须按租户设置 `app.tenant_id` 或以合规维护角色执行） |

## 6. 风险与回退

- **误删仍在幂等窗口内的 key** → 同 key 消息/命令重放会重新落库（重复事件、实例或操作）。因此截止期必须
  ≥ 上游最长重试/重放窗口；拿不准就加大 N，清理宁晚勿早。
- 清理只删 dedup 台账或过期预览凭证，不动已完成归档的业务主表；误删无业务数据丢失，但会失去该 key 的防重保护。
- 三张全局幂等台账均为独立小事务写入路径，分批清理依托 `created_at` 索引扫描，与在线主键/唯一键点写无锁冲突，低峰执行即可。
- 短期预览凭证的已消费记录保留 24 小时再清理，避免客户端在提交超时后立即重试时丢失幂等回执。
