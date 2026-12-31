-- =========================================================
-- V11 - 平台内置默认种子数据
-- 说明：初始化内置租户模板、控制台默认账号、队列/日历/窗口/文件模板、归档策略与运行默认参数；
--       置于 V12（触发器与 RLS）之前执行，保持配置修订围栏空库初始态与原迁移链一致。
-- =========================================================

-- batch.tenant（3 条内置记录）
INSERT INTO batch.tenant (tenant_id, tenant_name, status, description, created_by, allow_shared_worker_fallback)
VALUES ('default', 'Default Template', 'ACTIVE', 'Template tenant for new tenant config initialization', 'system', TRUE)
ON CONFLICT DO NOTHING;
INSERT INTO batch.tenant (tenant_id, tenant_name, status, description, created_by, allow_shared_worker_fallback)
VALUES ('default-tenant', 'default-tenant', 'ACTIVE', 'Migrated from console_user_account', 'system', TRUE)
ON CONFLICT DO NOTHING;
INSERT INTO batch.tenant (tenant_id, tenant_name, status, description, created_by, allow_shared_worker_fallback)
VALUES ('system', 'System', 'ACTIVE', 'Built-in system management tenant', 'system', TRUE)
ON CONFLICT DO NOTHING;

-- batch.console_user_account（4 条内置记录）
INSERT INTO batch.console_user_account (tenant_id, username, display_name, password_hash, authorities_csv, enabled, must_change_password)
VALUES ('default-tenant', 'tenant-user', 'Tenant User', '$argon2id$v=19$m=16384,t=2,p=1$k18enAVVcHofGDMPXPxj5A$5TityFxKIX2z6bkuDXRHqmwuPcfr+G9MEA36Kr6fC4s', 'ROLE_TENANT_USER', TRUE, FALSE)
ON CONFLICT DO NOTHING;
INSERT INTO batch.console_user_account (tenant_id, username, display_name, password_hash, authorities_csv, enabled, must_change_password)
VALUES ('system', 'admin', 'Console Admin', '$argon2id$v=19$m=16384,t=2,p=1$k18enAVVcHofGDMPXPxj5A$5TityFxKIX2z6bkuDXRHqmwuPcfr+G9MEA36Kr6fC4s', 'ROLE_ADMIN', TRUE, TRUE)
ON CONFLICT DO NOTHING;
INSERT INTO batch.console_user_account (tenant_id, username, display_name, password_hash, authorities_csv, enabled, must_change_password)
VALUES ('system', 'auditor', 'Console Auditor', '$argon2id$v=19$m=16384,t=2,p=1$k18enAVVcHofGDMPXPxj5A$5TityFxKIX2z6bkuDXRHqmwuPcfr+G9MEA36Kr6fC4s', 'ROLE_AUDITOR', TRUE, TRUE)
ON CONFLICT DO NOTHING;
INSERT INTO batch.console_user_account (tenant_id, username, display_name, password_hash, authorities_csv, enabled, must_change_password)
VALUES ('system', 'config-admin', 'Console Config Admin', '$argon2id$v=19$m=16384,t=2,p=1$k18enAVVcHofGDMPXPxj5A$5TityFxKIX2z6bkuDXRHqmwuPcfr+G9MEA36Kr6fC4s', 'ROLE_ADMIN', TRUE, TRUE)
ON CONFLICT DO NOTHING;

-- batch.resource_queue（3 条内置记录）
INSERT INTO batch.resource_queue (tenant_id, queue_code, queue_name, queue_type, max_running_jobs, max_running_partitions, max_qps, worker_group, resource_tag, priority_policy, fair_share_weight, enabled, description, fair_share_group, burst_limit, quota_reset_policy, group_shared_max_running_jobs)
VALUES ('default', 'dispatch_queue', 'Default Dispatch Queue', 'DISPATCH', 2, 4, 15, 'DISPATCH', 'delivery', 'FIFO', 3, TRUE, 'Dispatch queue template — adjust max_running_jobs / max_qps before use', 'delivery', 1, 'NONE', 2)
ON CONFLICT DO NOTHING;
INSERT INTO batch.resource_queue (tenant_id, queue_code, queue_name, queue_type, max_running_jobs, max_running_partitions, max_qps, worker_group, resource_tag, priority_policy, fair_share_weight, enabled, description, fair_share_group, burst_limit, quota_reset_policy, group_shared_max_running_jobs)
VALUES ('default', 'export_queue', 'Default Export Queue', 'EXPORT', 1, 2, 10, 'EXPORT', 'report', 'PRIORITY', 4, TRUE, 'Export queue template — adjust max_running_jobs / max_qps before use', 'core', 1, 'CALENDAR_DAY', 2)
ON CONFLICT DO NOTHING;
INSERT INTO batch.resource_queue (tenant_id, queue_code, queue_name, queue_type, max_running_jobs, max_running_partitions, max_qps, worker_group, resource_tag, priority_policy, fair_share_weight, enabled, description, fair_share_group, burst_limit, quota_reset_policy, group_shared_max_running_jobs)
VALUES ('default', 'import_queue', 'Default Import Queue', 'IMPORT', 2, 4, 20, 'IMPORT', 'ingest', 'FAIR_SHARE', 5, TRUE, 'Import queue template — adjust max_running_jobs / max_qps before use', 'core', 1, 'SLIDING_WINDOW', 3)
ON CONFLICT DO NOTHING;

-- batch.tenant_quota_policy（1 条内置记录）
INSERT INTO batch.tenant_quota_policy (tenant_id, policy_code, max_running_jobs_per_tenant, max_partitions_per_tenant, max_qps_per_tenant, fair_share_weight, enabled, description, fair_share_group, burst_limit, partition_burst_limit, quota_reset_policy, group_shared_max_running_jobs, exceeded_strategy)
VALUES ('default', 'default-policy', 5, 10, 30, 1, TRUE, 'Conservative default quota policy — raise limits after capacity planning', 'core', 1, 2, 'SLIDING_WINDOW', 3, 'REJECT')
ON CONFLICT DO NOTHING;

-- batch.batch_window（1 条内置记录）
INSERT INTO batch.batch_window (tenant_id, window_code, window_name, timezone, start_time, end_time, end_strategy, out_of_window_action, allow_cross_day, enabled, description)
VALUES ('default', 'always_open', 'Always Open', 'Asia/Shanghai', '00:00:00', '23:59:59', 'FINISH_RUNNING', 'WAIT', TRUE, TRUE, 'Full-day window template')
ON CONFLICT DO NOTHING;

-- batch.business_calendar（1 条内置记录）
INSERT INTO batch.business_calendar (tenant_id, calendar_code, calendar_name, timezone, holiday_roll_rule, catch_up_policy, catch_up_max_days, enabled, cutoff_time, late_arrival_tolerance_min, sla_offset_min, day_rollover_policy, dst_gap_policy, dst_overlap_policy, group_code, cutoff_schedule, description)
VALUES ('default', 'default_calendar', 'Default Calendar', 'Asia/Shanghai', 'NEXT_WORKDAY', 'AUTO', 3, TRUE, '06:00:00', 60, 0, 'ALLOW_OVERLAP', 'RUN_AT_NEXT_VALID_TIME', 'RUN_ONCE_EARLIER_OFFSET', NULL, NULL, NULL)
ON CONFLICT DO NOTHING;

-- batch.file_template_config（2 条内置记录）
INSERT INTO batch.file_template_config (tenant_id, template_code, template_name, template_type, biz_type, file_format_type, charset, target_charset, with_bom, line_separator, delimiter, quote_char, escape_char, record_length, header_rows, footer_rows, header_template, trailer_template, checksum_type, compress_type, encrypt_type, naming_rule, field_mappings, validation_rule_set, default_query_code, default_query_sql, query_param_schema, streaming_enabled, page_size, fetch_size, chunk_size, enabled, version, description, created_by, updated_by, preprocess_pipeline, preview_masking_enabled, error_line_masking_enabled, log_masking_enabled, content_encryption_enabled, encryption_key_ref, download_requires_approval, masking_rule_set, export_data_ref, load_target_ref, is_deleted)
VALUES ('default', 'tpl-export-csv', 'Generic CSV Export Template', 'EXPORT', 'GENERIC', 'DELIMITED', 'UTF-8', 'UTF-8', FALSE, '
', ',', '"', '\\', 0, 1, 0, NULL, NULL, 'SHA-256', 'NONE', 'NONE', '$${bizType}-export-$${bizDate}-$${version}', '{}'::jsonb, '{}'::jsonb, NULL, NULL, '{}'::jsonb, TRUE, 1000, 1000, 500, TRUE, 1, 'Generic CSV export template — fill field_mappings / default_query_sql / export_data_ref before use', 'system', 'system', NULL, FALSE, FALSE, FALSE, FALSE, NULL, FALSE, NULL, 'sql_template_export', NULL, FALSE)
ON CONFLICT DO NOTHING;
INSERT INTO batch.file_template_config (tenant_id, template_code, template_name, template_type, biz_type, file_format_type, charset, target_charset, with_bom, line_separator, delimiter, quote_char, escape_char, record_length, header_rows, footer_rows, header_template, trailer_template, checksum_type, compress_type, encrypt_type, naming_rule, field_mappings, validation_rule_set, default_query_code, default_query_sql, query_param_schema, streaming_enabled, page_size, fetch_size, chunk_size, enabled, version, description, created_by, updated_by, preprocess_pipeline, preview_masking_enabled, error_line_masking_enabled, log_masking_enabled, content_encryption_enabled, encryption_key_ref, download_requires_approval, masking_rule_set, export_data_ref, load_target_ref, is_deleted)
VALUES ('default', 'tpl-import-csv', 'Generic CSV Import Template', 'IMPORT', 'GENERIC', 'DELIMITED', 'UTF-8', 'UTF-8', FALSE, '
', ',', '"', '\\', 0, 1, 0, NULL, NULL, 'SHA-256', 'NONE', 'NONE', '$${bizType}-import-$${bizDate}-$${version}', '{}'::jsonb, '{}'::jsonb, NULL, NULL, '{}'::jsonb, TRUE, 1000, 1000, 500, TRUE, 1, 'Generic CSV import template — fill field_mappings / validation_rule_set / load_target_ref before use', 'system', 'system', NULL, FALSE, FALSE, FALSE, FALSE, NULL, FALSE, NULL, NULL, 'jdbc_mapped', FALSE)
ON CONFLICT DO NOTHING;

-- batch.archive_policy（12 条内置记录）
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('default', 'console_operation_audit', 180, FALSE, FALSE, 1000, '通用控制台操作审计(@AuditAction 落库)。enable cleanup_enabled 才会自动删除超期数据', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('default', 'dead_letter_task', 90, TRUE, FALSE, 500, '死信任务,GIVE_UP 行 90 天后允许归档;cleanup_enabled 由运维确认 90 天为合规边界后再开', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('default', 'job_execution_log', 30, TRUE, TRUE, 2000, '作业执行日志(DEBUG/INFO/WARN/ERROR + SYSTEM/BUSINESS/RETRY/ALARM/AUDIT),30 天后归档+清理', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('default', 'trigger_outbox_event', 7, TRUE, TRUE, 1000, 'ADR-010 trigger 异步事件,PUBLISHED 后保留 7 天供回查,GIVE_UP 由 cleanup 脚本独立控制', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('default-tenant', 'console_operation_audit', 180, FALSE, FALSE, 1000, '通用控制台操作审计(@AuditAction 落库)。enable cleanup_enabled 才会自动删除超期数据', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('default-tenant', 'dead_letter_task', 90, TRUE, FALSE, 500, '死信任务,GIVE_UP 行 90 天后允许归档;cleanup_enabled 由运维确认 90 天为合规边界后再开', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('default-tenant', 'job_execution_log', 30, TRUE, TRUE, 2000, '作业执行日志(DEBUG/INFO/WARN/ERROR + SYSTEM/BUSINESS/RETRY/ALARM/AUDIT),30 天后归档+清理', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('default-tenant', 'trigger_outbox_event', 7, TRUE, TRUE, 1000, 'ADR-010 trigger 异步事件,PUBLISHED 后保留 7 天供回查,GIVE_UP 由 cleanup 脚本独立控制', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('system', 'console_operation_audit', 180, FALSE, FALSE, 1000, '通用控制台操作审计(@AuditAction 落库)。enable cleanup_enabled 才会自动删除超期数据', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('system', 'dead_letter_task', 90, TRUE, FALSE, 500, '死信任务,GIVE_UP 行 90 天后允许归档;cleanup_enabled 由运维确认 90 天为合规边界后再开', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('system', 'job_execution_log', 30, TRUE, TRUE, 2000, '作业执行日志(DEBUG/INFO/WARN/ERROR + SYSTEM/BUSINESS/RETRY/ALARM/AUDIT),30 天后归档+清理', 'system', 'system')
ON CONFLICT DO NOTHING;
INSERT INTO batch.archive_policy (tenant_id, target_table, retention_days, archive_enabled, cleanup_enabled, batch_size, description, created_by, updated_by)
VALUES ('system', 'trigger_outbox_event', 7, TRUE, TRUE, 1000, 'ADR-010 trigger 异步事件,PUBLISHED 后保留 7 天供回查,GIVE_UP 由 cleanup 脚本独立控制', 'system', 'system')
ON CONFLICT DO NOTHING;

-- batch.batch_runtime_default_parameter（44 条内置记录）
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'file_governance.archive.cleanup_batch_size', '100', 'INTEGER', NULL, 'batch.file-governance.archive.cleanup-batch-size', 'BATCH_FILE_GOVERNANCE_ARCHIVE_CLEANUP_BATCH_SIZE', 'Archive cleanup batch')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'file_governance.archive.cleanup_interval_millis', '60000', 'MILLIS', NULL, 'batch.file-governance.archive.cleanup-interval-millis', 'BATCH_FILE_GOVERNANCE_ARCHIVE_CLEANUP_INTERVAL_MILLIS', 'Archive cleanup scheduler')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'file_governance.archive.retention_days', '7', 'INTEGER', 'days', 'batch.file-governance.archive.retention-days', 'BATCH_FILE_GOVERNANCE_ARCHIVE_RETENTION_DAYS', 'Soft retention before purge policy applies')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'file_governance.latency.arrival_delay_threshold_seconds', '600', 'SECONDS', NULL, 'batch.file-governance.latency.arrival-delay-threshold-seconds', 'BATCH_FILE_GOVERNANCE_ARRIVAL_DELAY_THRESHOLD_SECONDS', 'Arrival SLA threshold')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'file_governance.latency.poll_interval_millis', '30000', 'MILLIS', NULL, 'batch.file-governance.latency.poll-interval-millis', 'BATCH_FILE_GOVERNANCE_LATENCY_POLL_INTERVAL_MILLIS', 'File latency governance poll')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'file_governance.latency.processing_delay_threshold_seconds', '900', 'SECONDS', NULL, 'batch.file-governance.latency.processing-delay-threshold-seconds', 'BATCH_FILE_GOVERNANCE_PROCESSING_DELAY_THRESHOLD_SECONDS', 'Processing SLA threshold')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'file_governance.reconcile.batch_size', '200', 'INTEGER', NULL, 'batch.file-governance.reconcile.batch-size', 'BATCH_FILE_GOVERNANCE_RECONCILE_BATCH_SIZE', 'Reconcile batch size')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'file_governance.reconcile.poll_interval_millis', '60000', 'MILLIS', NULL, 'batch.file-governance.reconcile.poll-interval-millis', 'BATCH_FILE_GOVERNANCE_RECONCILE_POLL_INTERVAL_MILLIS', 'Object vs record reconcile poll')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'outbox.batch_size', '100', 'INTEGER', 'events', 'batch.outbox.batch-size', 'BATCH_OUTBOX_BATCH_SIZE', 'Outbox poll batch size')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'outbox.max_retry_attempts', '5', 'INTEGER', NULL, 'batch.outbox.max-retry-attempts', 'BATCH_OUTBOX_MAX_RETRY_ATTEMPTS', 'Max publish attempts per outbox event')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'outbox.poll_interval_millis', '5000', 'MILLIS', NULL, 'batch.outbox.poll-interval-millis', 'BATCH_OUTBOX_POLL_INTERVAL_MILLIS', 'Outbox poller interval')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'outbox.retry_delay_seconds', '60', 'SECONDS', NULL, 'batch.outbox.retry-delay-seconds', 'BATCH_OUTBOX_RETRY_DELAY_SECONDS', 'Delay before retrying failed outbox publish')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'partition_lease.expire_seconds', '60', 'SECONDS', NULL, 'batch.partition-lease.expire-seconds', 'BATCH_PARTITION_LEASE_EXPIRE_SECONDS', 'Partition lease TTL')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'partition_lease.reclaim_interval_millis', '15000', 'MILLIS', NULL, 'batch.partition-lease.reclaim-interval-millis', 'BATCH_PARTITION_LEASE_RECLAIM_INTERVAL_MILLIS', 'Expired lease reclaim cadence')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'resource_scheduler.quota_reset_scan_interval_millis', '60000', 'MILLIS', NULL, 'batch.resource-scheduler.quota-reset-scan-interval-millis', 'BATCH_RESOURCE_SCHEDULER_QUOTA_RESET_SCAN_INTERVAL_MILLIS', 'Quota runtime reset scan interval')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'resource_scheduler.quota_reset_sliding_window_hours', '24', 'INTEGER', 'hours', 'batch.resource-scheduler.quota-reset-sliding-window-hours', 'BATCH_RESOURCE_SCHEDULER_QUOTA_RESET_SLIDING_WINDOW_HOURS', 'Burst quota sliding-window duration')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'resource_scheduler.waiting_dispatch_batch_size', '100', 'INTEGER', NULL, 'batch.resource-scheduler.waiting-dispatch-batch-size', 'BATCH_RESOURCE_SCHEDULER_WAITING_DISPATCH_BATCH_SIZE', 'Waiting-queue release batch')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'resource_scheduler.waiting_dispatch_interval_millis', '10000', 'MILLIS', NULL, 'batch.resource-scheduler.waiting-dispatch-interval-millis', 'BATCH_RESOURCE_SCHEDULER_WAITING_DISPATCH_INTERVAL_MILLIS', 'Waiting-queue release interval')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'retry.batch_size', '100', 'INTEGER', 'tasks', 'batch.retry.batch-size', 'BATCH_RETRY_BATCH_SIZE', 'Retry scheduler batch size')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'retry.default_max_retry_count', '3', 'INTEGER', NULL, 'batch.retry.default-max-retry-count', 'BATCH_RETRY_DEFAULT_MAX_RETRY_COUNT', 'Default max retries per task')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'retry.exponential_multiplier', '2', 'INTEGER', NULL, 'batch.retry.exponential-multiplier', 'BATCH_RETRY_EXPONENTIAL_MULTIPLIER', 'Backoff multiplier')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'retry.fixed_delay_seconds', '60', 'SECONDS', NULL, 'batch.retry.fixed-delay-seconds', 'BATCH_RETRY_FIXED_DELAY_SECONDS', 'Base delay for retry scheduling')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'retry.max_delay_seconds', '3600', 'SECONDS', NULL, 'batch.retry.max-delay-seconds', 'BATCH_RETRY_MAX_DELAY_SECONDS', 'Backoff cap')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'retry.poll_interval_millis', '10000', 'MILLIS', NULL, 'batch.retry.poll-interval-millis', 'BATCH_RETRY_POLL_INTERVAL_MILLIS', 'Retry scheduler poll interval')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'scheduler.snapshot_persist_ms', '120000', 'MILLIS', NULL, 'batch.scheduler.snapshot-persist-ms', 'BATCH_SCHEDULER_SNAPSHOT_PERSIST_MS', 'Tenant scheduler snapshot write interval')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'sla.batch_size', '200', 'INTEGER', NULL, 'batch.sla.batch-size', 'BATCH_SLA_BATCH_SIZE', 'SLA evaluation batch')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'sla.poll_interval_millis', '30000', 'MILLIS', NULL, 'batch.sla.poll-interval-millis', 'BATCH_SLA_POLL_INTERVAL_MILLIS', 'SLA checker interval')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'worker.drain.check_interval_millis', '15000', 'MILLIS', NULL, 'batch.worker.drain.check-interval-millis', 'BATCH_WORKER_DRAIN_CHECK_INTERVAL_MILLIS', 'Scheduler scan for drain deadline expiry')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'worker.drain.default_timeout_seconds', '600', 'SECONDS', NULL, 'batch.worker.drain.default-timeout-seconds', 'BATCH_WORKER_DRAIN_TIMEOUT_SECONDS', 'Default drain window before task takeover')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('ORCHESTRATOR', 'worker.drain.enabled', 'true', 'BOOLEAN', NULL, 'batch.worker.drain.enabled', 'BATCH_WORKER_DRAIN_ENABLED', 'Enable drain timeout scheduler')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('SCHEMA', 'file_template_config.chunk_size', '500', 'INTEGER', 'rows', 'batch.file_template_config.chunk_size (column default)', NULL, 'DB default when template row has no override; CHECK chunk_size > 0')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_DISPATCH', 'circuit_breaker.cooldown_millis', '60000', 'MILLIS', NULL, 'batch.worker.dispatch.circuit-breaker.cooldown-millis', 'BATCH_DISPATCH_CB_COOLDOWN_MS', 'Cooldown while circuit open')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_DISPATCH', 'circuit_breaker.failure_threshold', '5', 'INTEGER', 'failures', 'batch.worker.dispatch.circuit-breaker.failure-threshold', NULL, 'Failures before channel short-circuit')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_DISPATCH', 'receipt_poll.batch_size', '50', 'INTEGER', 'records', 'batch.worker.dispatch.receipt-poll.batch-size', 'BATCH_DISPATCH_RECEIPT_POLL_BATCH', 'Receipt poll batch')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_DISPATCH', 'receipt_poll.interval_millis', '60000', 'MILLIS', NULL, 'batch.worker.dispatch.receipt-poll.interval-millis', 'BATCH_DISPATCH_RECEIPT_POLL_MS', 'Async receipt poll interval')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_EXPORT', 'file_processing.chunk_size', '500', 'INTEGER', 'rows', 'batch.worker.export.file-processing.chunk-size', 'BATCH_WORKER_EXPORT_CHUNK_SIZE', 'Flush chunk for delimited/json writers')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_EXPORT', 'file_processing.fetch_size', '1000', 'INTEGER', 'rows', 'batch.worker.export.file-processing.fetch-size', 'BATCH_WORKER_EXPORT_FETCH_SIZE', 'Reserved / JDBC fetch alignment')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_EXPORT', 'file_processing.page_size', '1000', 'INTEGER', 'rows', 'batch.worker.export.file-processing.page-size', 'BATCH_WORKER_EXPORT_PAGE_SIZE', 'Detail pagination page size')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_EXPORT', 'file_processing.streaming_enabled', 'true', 'BOOLEAN', NULL, 'batch.worker.export.file-processing.streaming-enabled', 'BATCH_WORKER_EXPORT_STREAMING_ENABLED', 'Streaming export writes')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_IMPORT', 'file_processing.chunk_size', '2000', 'INTEGER', 'rows', 'batch.worker.import.file-processing.chunk-size', 'BATCH_WORKER_IMPORT_CHUNK_SIZE', 'Load batch chunk; overridden by file_template_config.chunk_size up to max_chunk_size')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_IMPORT', 'file_processing.fetch_size', '1000', 'INTEGER', 'rows', 'batch.worker.import.file-processing.fetch-size', 'BATCH_WORKER_IMPORT_FETCH_SIZE', 'JDBC fetch size hints')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_IMPORT', 'file_processing.max_chunk_size', '10000', 'INTEGER', 'rows', 'batch.worker.import.file-processing.max-chunk-size', 'BATCH_WORKER_IMPORT_MAX_CHUNK_SIZE', 'Upper bound for template chunk_size; protects JVM heap on COPY / wide rows')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_IMPORT', 'file_processing.page_size', '1000', 'INTEGER', 'rows', 'batch.worker.import.file-processing.page-size', 'BATCH_WORKER_IMPORT_PAGE_SIZE', 'Parse/validate page size')
ON CONFLICT DO NOTHING;
INSERT INTO batch.batch_runtime_default_parameter (module, parameter_key, default_value, value_type, unit, yaml_path, env_var, description)
VALUES ('WORKER_IMPORT', 'file_processing.streaming_enabled', 'true', 'BOOLEAN', NULL, 'batch.worker.import.file-processing.streaming-enabled', 'BATCH_WORKER_IMPORT_STREAMING_ENABLED', 'Enable NDJSON/streaming import path')
ON CONFLICT DO NOTHING;

-- batch.console_maintenance_state（1 条内置记录）
INSERT INTO batch.console_maintenance_state (id, enabled, read_only, message, eta_at, affected_services, version, updated_by, starts_at)
VALUES (1, FALSE, FALSE, NULL, NULL, '[]'::jsonb, 0, NULL, NULL)
ON CONFLICT DO NOTHING;

-- batch.console_festive_config（1 条内置记录）
INSERT INTO batch.console_festive_config (id, enabled, updated_by)
VALUES (1, TRUE, 'system')
ON CONFLICT DO NOTHING;

-- batch.waiting_partition_scan_cursor（1 条内置记录）
INSERT INTO batch.waiting_partition_scan_cursor (singleton_id, last_partition_id, version, cycle_upper_id, cycle_dry_run)
VALUES (1, 0, 1, 0, FALSE)
ON CONFLICT DO NOTHING;
