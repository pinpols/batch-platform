SELECT trigger_type, request_status, count(*) FROM batch.trigger_request
WHERE tenant_id = :'tenant_id'
  AND request_id = ANY(string_to_array(:'request_ids', ','))
GROUP BY trigger_type, request_status ORDER BY trigger_type, request_status;
