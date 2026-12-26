SELECT count(*) FROM batch.trigger_outbox_event
WHERE tenant_id = :'tenant_id'
  AND request_id = ANY(string_to_array(:'request_ids', ','))
  AND publish_status IN ('NEW','FAILED','PUBLISHING');
