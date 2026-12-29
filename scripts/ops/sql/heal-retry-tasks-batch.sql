SELECT id, tenant_id
FROM :"schema".job_task
WHERE task_status = :'task_status'
  AND (:'tenant' = '' OR tenant_id = :'tenant')
  AND id > :last_id
ORDER BY id ASC
LIMIT :batch_size;
