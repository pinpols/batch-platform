SELECT publish_status, count(*) FROM batch.trigger_outbox_event
WHERE tenant_id = :'tenant_id'
  AND request_id = ANY(string_to_array(:'request_ids', ','))
GROUP BY publish_status ORDER BY publish_status;
