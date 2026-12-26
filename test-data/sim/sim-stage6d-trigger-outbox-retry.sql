-- Stage 6d 注入 trigger outbox 重试（按精确 request_ids 集合匹配，避免 LIKE 通配符误改旁批）。
-- 需要的 psql 变量:request_ids（逗号分隔的精确 request_id 列表）

UPDATE batch.trigger_outbox_event
SET publish_status = 'FAILED',
    publish_claim_token = null,
    publish_attempt = greatest(publish_attempt, 1),
    last_error = 'sim-stage6d forced retry',
    next_publish_at = CURRENT_TIMESTAMP,
    published_at = null,
    updated_at = CURRENT_TIMESTAMP
WHERE tenant_id = 'ta'
  AND request_id = ANY(string_to_array(:'request_ids', ','))
RETURNING request_id;
