-- 按精确业务请求 ID 集合统计 ta 租户下已存在的请求或 outbox 记录，用于 Stage 6c/6d 启动前只读预检。
-- 必需的 psql 变量:request_ids（逗号分隔的精确 request_id 列表）
SELECT (
    (SELECT count(1)
       FROM batch.trigger_request
      WHERE tenant_id = 'ta'
        AND request_id = ANY(string_to_array(:'request_ids', ',')))
    + (SELECT count(1)
         FROM batch.trigger_outbox_event
        WHERE tenant_id = 'ta'
          AND request_id = ANY(string_to_array(:'request_ids', ',')))
);
