-- =========================================================
-- V10 - archive 冷归档镜像表与归档检索索引
-- 说明：依赖 V2–V9；包含全部 27 张冷归档镜像表及其检索索引，与对应热表列集保持一致。
-- 范围：共 27 张基表（由 V1–V406 全量结构基线等价收口，后续变更请递增 V13+）
-- =========================================================

CREATE TABLE archive.batch_day_replay_entry_archive (
    id bigint DEFAULT nextval('batch.batch_day_replay_entry_id_seq'::regclass) NOT NULL,
    session_id bigint NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_code character varying(128) NOT NULL,
    source_instance_id bigint,
    rerun_instance_id bigint,
    status character varying(32) NOT NULL,
    failure_reason character varying(1024),
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    result_version_id bigint,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    plan_snapshot jsonb,
    CONSTRAINT batch_day_replay_entry_archive_pkey PRIMARY KEY (id),
    CONSTRAINT ck_replay_entry_status CHECK ((status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'SKIPPED')))
);
CREATE UNIQUE INDEX batch_day_replay_entry_archiv_session_id_tenant_id_job_code_idx ON archive.batch_day_replay_entry_archive USING btree (session_id, tenant_id, job_code);
CREATE INDEX batch_day_replay_entry_archive_rerun_instance_id_idx ON archive.batch_day_replay_entry_archive USING btree (rerun_instance_id) WHERE (rerun_instance_id IS NOT NULL);
CREATE INDEX batch_day_replay_entry_archive_session_id_status_idx ON archive.batch_day_replay_entry_archive USING btree (session_id, status);
COMMENT ON TABLE archive.batch_day_replay_entry_archive IS 'V110 新增的 batch.batch_day_replay_entry 归档镜像。';
COMMENT ON COLUMN archive.batch_day_replay_entry_archive.plan_snapshot IS '归档镜像：计划来源候选的不可变快照。';

CREATE TABLE archive.batch_day_replay_session_archive (
    id bigint DEFAULT nextval('batch.batch_day_replay_session_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    scope character varying(32) NOT NULL,
    scope_payload jsonb,
    result_policy character varying(64) NOT NULL,
    config_version_policy character varying(64) NOT NULL,
    config_version integer,
    reason character varying(1024) NOT NULL,
    approval_id bigint,
    status character varying(32) NOT NULL,
    total_count integer DEFAULT 0 NOT NULL,
    succeeded_count integer DEFAULT 0 NOT NULL,
    failed_count integer DEFAULT 0 NOT NULL,
    in_flight_count integer DEFAULT 0 NOT NULL,
    requested_by character varying(128) NOT NULL,
    approved_by character varying(128),
    started_at timestamp with time zone,
    completed_at timestamp with time zone,
    trace_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    execution_mode character varying(24) DEFAULT 'REPLAY'::character varying NOT NULL,
    candidate_source character varying(32) DEFAULT 'EXISTING_INSTANCES'::character varying NOT NULL,
    replay_operation_id bigint,
    CONSTRAINT batch_day_replay_session_archive_pkey PRIMARY KEY (id),
    CONSTRAINT ck_replay_session_scope CHECK ((scope IN ('ALL', 'ALL_FAILED', 'SUBSET_JOB_CODES', 'OUTPUTS_ONLY'))),
    CONSTRAINT ck_replay_session_status CHECK ((status IN ('PENDING_APPROVAL', 'RUNNING', 'SUCCEEDED', 'PARTIAL_FAILED', 'CANCELLED')))
);
CREATE INDEX batch_day_replay_session_arch_tenant_id_calendar_code_biz__idx1 ON archive.batch_day_replay_session_archive USING btree (tenant_id, calendar_code, biz_date, created_at DESC);
CREATE UNIQUE INDEX batch_day_replay_session_arch_tenant_id_calendar_code_biz_d_idx ON archive.batch_day_replay_session_archive USING btree (tenant_id, calendar_code, biz_date) WHERE (status IN ('PENDING_APPROVAL', 'RUNNING'));
CREATE INDEX batch_day_replay_session_archiv_tenant_id_status_created_at_idx ON archive.batch_day_replay_session_archive USING btree (tenant_id, status, created_at DESC);
COMMENT ON TABLE archive.batch_day_replay_session_archive IS 'V110 新增的 batch.batch_day_replay_session 归档镜像。';
COMMENT ON COLUMN archive.batch_day_replay_session_archive.scope IS 'ALL: 当日所有 SUCCESS/FAILED; ALL_FAILED: 当日 FAILED/PARTIAL_FAILED; SUBSET_JOB_CODES: scope_payload 列出 jobCode; OUTPUTS_ONLY: promote 历史版本不重跑';
COMMENT ON COLUMN archive.batch_day_replay_session_archive.scope_payload IS 'SUBSET_JOB_CODES 时存 {"jobCodes": [...]}, OUTPUTS_ONLY 时存 {"versionIds": [...]}';
COMMENT ON COLUMN archive.batch_day_replay_session_archive.result_policy IS '同 RerunRequest.resultPolicy: CREATE_NEW_VERSION / KEEP_BOTH / MANUAL_CONFIRM_EFFECTIVE';
COMMENT ON COLUMN archive.batch_day_replay_session_archive.execution_mode IS '归档镜像：REPLAY 或 DRY_RUN。';
COMMENT ON COLUMN archive.batch_day_replay_session_archive.candidate_source IS '归档镜像：EXISTING_INSTANCES 或 SCHEDULE_PLAN。';
COMMENT ON COLUMN archive.batch_day_replay_session_archive.replay_operation_id IS '子日期会话归档时保留的 ADR-049 父操作身份。';

CREATE TABLE archive.compensation_command_archive (
    id bigint DEFAULT nextval('batch.compensation_command_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    command_no character varying(128) NOT NULL,
    compensation_type character varying(32) NOT NULL,
    target_id bigint,
    job_code character varying(128),
    biz_date date,
    batch_no character varying(128),
    related_job_instance_id bigint,
    related_file_id bigint,
    approval_id character varying(128),
    operator_id character varying(64),
    reason character varying(1024),
    strategy character varying(64),
    command_status character varying(32) NOT NULL,
    trace_id character varying(128),
    result_summary jsonb,
    error_code character varying(64),
    error_message character varying(2048),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    finished_at timestamp with time zone,
    error_key character varying(128),
    error_args jsonb,
    source_workflow_run_id bigint,
    request_fingerprint character varying(64),
    CONSTRAINT pk_compensation_command_archive PRIMARY KEY (id),
    CONSTRAINT ck_compensation_command_status CHECK ((command_status IN ('PENDING', 'RUNNING', 'SUCCESS', 'FAILED'))),
    CONSTRAINT ck_compensation_command_type CHECK ((compensation_type IN ('JOB', 'WORKFLOW_NODE', 'STEP', 'PARTITION', 'FILE', 'BATCH', 'DLQ')))
);
CREATE UNIQUE INDEX uk_compensation_command_archive_tenant_approval ON archive.compensation_command_archive USING btree (tenant_id, approval_id) WHERE (approval_id IS NOT NULL);
COMMENT ON TABLE archive.compensation_command_archive IS 'batch.compensation_command 的冷表镜像；用于补偿审计历史查询。';
COMMENT ON COLUMN archive.compensation_command_archive.error_key IS '镜像 batch.compensation_command.error_key';
COMMENT ON COLUMN archive.compensation_command_archive.error_args IS '镜像 batch.compensation_command.error_args';
COMMENT ON COLUMN archive.compensation_command_archive.source_workflow_run_id IS '精确重放失败 JOB 节点所用来源 WorkflowRun 的归档身份。';
COMMENT ON COLUMN archive.compensation_command_archive.request_fingerprint IS '已批准补偿执行载荷的归档 SHA-256 身份摘要。';

CREATE TABLE archive.console_operation_audit_archive (
    id bigint NOT NULL,
    tenant_id character varying(64) NOT NULL,
    aggregate_type character varying(64) NOT NULL,
    aggregate_id character varying(128) NOT NULL,
    action character varying(128) NOT NULL,
    operator_id character varying(128),
    operator_role character varying(64),
    result character varying(16) DEFAULT 'SUCCESS'::character varying NOT NULL,
    error_code character varying(64),
    error_message character varying(1024),
    params jsonb,
    trace_id character varying(128),
    request_id character varying(128),
    ip_hash character varying(64),
    ua_hash character varying(64),
    event_version integer DEFAULT 1 NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT console_operation_audit_archive_pkey PRIMARY KEY (id),
    CONSTRAINT ck_console_operation_audit_result CHECK ((result IN ('SUCCESS', 'FAILED')))
);
CREATE INDEX idx_console_operation_audit_cold_tenant_time ON archive.console_operation_audit_archive USING btree (tenant_id, created_at DESC);
CREATE UNIQUE INDEX uq_terminal_notification_retry_cold_request ON archive.console_operation_audit_archive USING btree (tenant_id, aggregate_id, request_id) WHERE (((aggregate_type)::text = 'NOTIFICATION_DELIVERY'::text) AND ((action)::text = 'NOTIFICATION_DELIVERY_RETRY'::text));
COMMENT ON TABLE archive.console_operation_audit_archive IS '已闭合终态通知人工操作审计冷存；保留原请求幂等身份。';
COMMENT ON COLUMN archive.console_operation_audit_archive.aggregate_type IS '审计聚合根类型。';
COMMENT ON COLUMN archive.console_operation_audit_archive.params IS '脱敏后的操作参数 JSON。';
COMMENT ON COLUMN archive.console_operation_audit_archive.trace_id IS '控制台操作链路标识。';
COMMENT ON COLUMN archive.console_operation_audit_archive.ip_hash IS '来源 IP 的不可逆审计哈希。';
COMMENT ON COLUMN archive.console_operation_audit_archive.ua_hash IS '浏览器 User-Agent 的不可逆审计哈希。';
COMMENT ON COLUMN archive.console_operation_audit_archive.event_version IS '审计事件契约版本。';

CREATE TABLE archive.data_quality_check_archive (
    id bigint DEFAULT nextval('batch.data_quality_check_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_instance_id bigint NOT NULL,
    rule_id bigint,
    rule_code character varying(128) NOT NULL,
    rule_type character varying(32) NOT NULL,
    severity character varying(16) NOT NULL,
    status character varying(16) NOT NULL,
    metrics_json jsonb,
    failure_sample jsonb,
    error_message character varying(2048),
    checked_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_data_quality_check_archive PRIMARY KEY (id),
    CONSTRAINT ck_dq_check_status CHECK ((status IN ('PASS', 'WARN', 'FAIL', 'SKIPPED', 'ERROR')))
);
CREATE INDEX idx_data_quality_check_archive_tenant_instance ON archive.data_quality_check_archive USING btree (tenant_id, job_instance_id, id);
COMMENT ON TABLE archive.data_quality_check_archive IS 'batch.data_quality_check 的冷表镜像。';

CREATE TABLE archive.dead_letter_task_archive (
    id bigint DEFAULT nextval('batch.dead_letter_task_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    source_type character varying(32) NOT NULL,
    source_id bigint NOT NULL,
    dead_letter_reason character varying(1024),
    payload_ref character varying(512),
    replay_status character varying(32) DEFAULT 'NEW'::character varying NOT NULL,
    replay_count integer DEFAULT 0 NOT NULL,
    last_replay_at timestamp with time zone,
    last_replay_result character varying(512),
    trace_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    next_replay_at timestamp with time zone,
    max_replay_count integer DEFAULT 3 NOT NULL,
    error_class character varying(32) DEFAULT 'SYSTEM'::character varying NOT NULL,
    CONSTRAINT pk_dead_letter_task_archive PRIMARY KEY (id),
    CONSTRAINT ck_dead_letter_error_class CHECK ((error_class IN ('BUSINESS', 'SYSTEM'))),
    CONSTRAINT ck_dead_letter_replay_count CHECK ((replay_count >= 0)),
    CONSTRAINT ck_dead_letter_replay_status CHECK ((replay_status IN ('NEW', 'REPLAYING', 'SUCCESS', 'FAILED', 'GIVE_UP'))),
    CONSTRAINT ck_dead_letter_source_type CHECK ((source_type IN ('JOB_INSTANCE', 'JOB_PARTITION', 'JOB_TASK', 'PIPELINE_INSTANCE', 'FILE_DISPATCH', 'MQ_MESSAGE')))
);
CREATE INDEX idx_dead_letter_task_archive_replay_status_created ON archive.dead_letter_task_archive USING btree (replay_status, created_at);
COMMENT ON TABLE archive.dead_letter_task_archive IS 'batch.dead_letter_task 的冷表镜像；保留死信和重放历史。';

CREATE TABLE archive.event_delivery_log_archive (
    id bigint DEFAULT nextval('batch.event_delivery_log_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    outbox_event_id bigint NOT NULL,
    event_type character varying(64) NOT NULL,
    event_key character varying(256) NOT NULL,
    target_topic character varying(256) NOT NULL,
    target_worker_id character varying(128),
    delivery_status character varying(32) NOT NULL,
    delivery_attempt integer DEFAULT 1 NOT NULL,
    delivery_summary jsonb,
    error_message character varying(1024),
    trace_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    error_key character varying(128),
    error_args jsonb,
    outbox_event_created_at timestamp with time zone NOT NULL,
    CONSTRAINT pk_event_delivery_log_archive PRIMARY KEY (id),
    CONSTRAINT ck_event_delivery_status CHECK ((delivery_status IN ('PUBLISHED', 'FAILED', 'GIVE_UP')))
);
CREATE INDEX idx_event_delivery_log_archive_outbox ON archive.event_delivery_log_archive USING btree (outbox_event_id);
COMMENT ON TABLE archive.event_delivery_log_archive IS 'batch.event_delivery_log 的冷表镜像。';
COMMENT ON COLUMN archive.event_delivery_log_archive.error_key IS '镜像 batch.event_delivery_log.error_key';
COMMENT ON COLUMN archive.event_delivery_log_archive.error_args IS '镜像 batch.event_delivery_log.error_args';

CREATE TABLE archive.event_outbox_retry_archive (
    id bigint DEFAULT nextval('batch.event_outbox_retry_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    outbox_event_id bigint NOT NULL,
    event_key character varying(256) NOT NULL,
    retry_attempt integer DEFAULT 1 NOT NULL,
    retry_status character varying(32) NOT NULL,
    retry_reason character varying(1024),
    next_retry_at timestamp with time zone,
    trace_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    outbox_event_created_at timestamp with time zone NOT NULL,
    CONSTRAINT pk_event_outbox_retry_archive PRIMARY KEY (id),
    CONSTRAINT ck_event_outbox_retry_status CHECK ((retry_status IN ('WAITING', 'RUNNING', 'SUCCESS', 'FAILED', 'EXHAUSTED', 'CANCELLED')))
);
CREATE INDEX idx_event_outbox_retry_archive_outbox ON archive.event_outbox_retry_archive USING btree (outbox_event_id);
COMMENT ON TABLE archive.event_outbox_retry_archive IS 'batch.event_outbox_retry 的冷表镜像。';

CREATE TABLE archive.file_dispatch_record_archive (
    id bigint DEFAULT nextval('batch.file_dispatch_record_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    file_id bigint NOT NULL,
    pipeline_instance_id bigint,
    channel_code character varying(128) NOT NULL,
    dispatch_target character varying(256),
    dispatch_status character varying(32) NOT NULL,
    dispatch_attempt integer DEFAULT 1 NOT NULL,
    receipt_code character varying(128),
    receipt_status character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    external_request_id character varying(128),
    error_code character varying(64),
    error_message character varying(1024),
    dispatched_at timestamp with time zone,
    ack_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    error_key character varying(128),
    error_args jsonb,
    receipt_poll_due_at timestamp with time zone,
    receipt_poll_attempt integer DEFAULT 0,
    receipt_poll_claim_token character varying(64),
    receipt_poll_claim_until timestamp with time zone,
    CONSTRAINT pk_file_dispatch_record_archive PRIMARY KEY (id),
    CONSTRAINT ck_file_dispatch_attempt CHECK ((dispatch_attempt > 0)),
    CONSTRAINT ck_file_dispatch_receipt_status CHECK ((receipt_status IN ('NONE', 'PENDING', 'SUCCESS', 'FAILED'))),
    CONSTRAINT ck_file_dispatch_status CHECK ((dispatch_status IN ('CREATED', 'SENT', 'ACKED', 'FAILED', 'COMPENSATED')))
);
COMMENT ON TABLE archive.file_dispatch_record_archive IS 'batch.file_dispatch_record 的冷表镜像；用于历史分发取证。';
COMMENT ON COLUMN archive.file_dispatch_record_archive.error_key IS '镜像 batch.file_dispatch_record.error_key';
COMMENT ON COLUMN archive.file_dispatch_record_archive.error_args IS '镜像 batch.file_dispatch_record.error_args';

CREATE TABLE archive.file_record_archive (
    id bigint DEFAULT nextval('batch.file_record_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    file_code character varying(128),
    biz_type character varying(64),
    file_category character varying(32) NOT NULL,
    file_name character varying(512) NOT NULL,
    original_file_name character varying(512),
    file_ext character varying(32),
    file_format_type character varying(32) NOT NULL,
    charset character varying(32),
    mime_type character varying(128),
    file_size_bytes bigint DEFAULT 0 NOT NULL,
    checksum_type character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    checksum_value character varying(256),
    storage_type character varying(32) NOT NULL,
    storage_path text NOT NULL,
    storage_bucket character varying(256),
    file_version character varying(64),
    file_generation_no integer DEFAULT 1 NOT NULL,
    is_latest boolean DEFAULT true NOT NULL,
    source_type character varying(32) NOT NULL,
    source_ref character varying(256),
    file_status character varying(32) NOT NULL,
    biz_date date,
    trace_id character varying(128),
    metadata_json jsonb,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    arrival_channel_code character varying(128),
    legacy_channel_fallback boolean DEFAULT false NOT NULL,
    CONSTRAINT pk_file_record_archive PRIMARY KEY (id),
    CONSTRAINT ck_file_record_category_v2 CHECK ((file_category IN ('INPUT', 'OUTPUT', 'INTERMEDIATE', 'ARCHIVE', 'EXPORT_TRIGGER'))),
    CONSTRAINT ck_file_record_checksum_type CHECK ((checksum_type IN ('NONE', 'MD5', 'SHA-1', 'SHA-256'))),
    CONSTRAINT ck_file_record_file_size CHECK ((file_size_bytes >= 0)),
    CONSTRAINT ck_file_record_format CHECK ((file_format_type IN ('DELIMITED', 'FIXED_WIDTH', 'EXCEL', 'XML', 'JSON', 'BINARY'))),
    CONSTRAINT ck_file_record_generation_no CHECK ((file_generation_no > 0)),
    CONSTRAINT ck_file_record_source_type CHECK ((source_type IN ('UPLOAD', 'SFTP', 'API', 'GENERATED', 'SYSTEM'))),
    CONSTRAINT ck_file_record_status CHECK ((file_status IN ('RECEIVED', 'PARSING', 'PARSED', 'VALIDATED', 'LOADED', 'GENERATED', 'DISPATCHING', 'DISPATCHED', 'ARCHIVED', 'FAILED', 'DELETED'))),
    CONSTRAINT ck_file_record_storage_type CHECK ((storage_type IN ('LOCAL', 'NAS', 'S3', 'OSS', 'HDFS', 'DB_BLOB')))
);
CREATE INDEX idx_file_record_archive_biz_date ON archive.file_record_archive USING btree (tenant_id, biz_date, created_at);
CREATE INDEX idx_file_record_archive_status ON archive.file_record_archive USING btree (tenant_id, file_status, updated_at);
CREATE INDEX idx_file_record_archive_trace_id ON archive.file_record_archive USING btree (trace_id);
COMMENT ON TABLE archive.file_record_archive IS 'batch.file_record 的冷表镜像;用于历史文件证据链和归档后 forensic 查询';
COMMENT ON COLUMN archive.file_record_archive.arrival_channel_code IS '归档时保留可信文件到达渠道编码。';
COMMENT ON COLUMN archive.file_record_archive.legacy_channel_fallback IS '归档时保留历史来源匹配资格。';

CREATE TABLE archive.job_execution_log_archive (
    id bigint DEFAULT nextval('batch.job_execution_log_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_instance_id bigint,
    job_partition_id bigint,
    log_level character varying(16) NOT NULL,
    log_type character varying(32) NOT NULL,
    trace_id character varying(128),
    message character varying(2048) NOT NULL,
    detail_ref character varying(512),
    extra_json jsonb,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_job_execution_log_archive PRIMARY KEY (id),
    CONSTRAINT ck_job_execution_log_level CHECK ((log_level IN ('DEBUG', 'INFO', 'WARN', 'ERROR'))),
    CONSTRAINT ck_job_execution_log_type CHECK ((log_type IN ('SYSTEM', 'BUSINESS', 'RETRY', 'ALARM', 'AUDIT', 'COMPENSATION')))
);
COMMENT ON TABLE archive.job_execution_log_archive IS 'batch.job_execution_log 的冷表镜像。';

CREATE TABLE archive.job_instance_archive (
    id bigint DEFAULT nextval('batch.job_instance_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_definition_id bigint NOT NULL,
    trigger_request_id bigint,
    job_code character varying(128) NOT NULL,
    instance_no character varying(128) NOT NULL,
    biz_date date,
    trigger_type character varying(32) NOT NULL,
    instance_status character varying(32) NOT NULL,
    queue_code character varying(128),
    worker_group character varying(128),
    priority integer DEFAULT 5 NOT NULL,
    dedup_key character varying(256) NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    expected_partition_count integer DEFAULT 0 NOT NULL,
    success_partition_count integer DEFAULT 0 NOT NULL,
    failed_partition_count integer DEFAULT 0 NOT NULL,
    trace_id character varying(128),
    params_snapshot jsonb,
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    deadline_at timestamp with time zone,
    expected_duration_seconds integer DEFAULT 0 NOT NULL,
    sla_alerted_at timestamp with time zone,
    batch_no character varying(128),
    operator_id character varying(64),
    rerun_flag boolean DEFAULT false NOT NULL,
    retry_flag boolean DEFAULT false NOT NULL,
    rerun_reason character varying(512),
    related_file_id bigint,
    parent_instance_id bigint,
    result_summary jsonb,
    run_attempt integer DEFAULT 1 NOT NULL,
    high_water_mark_in character varying(64),
    high_water_mark_out character varying(64),
    calendar_code character varying(64),
    data_interval_start timestamp with time zone,
    data_interval_end timestamp with time zone,
    job_definition_version integer,
    rerun_policy_snapshot jsonb DEFAULT '{}'::jsonb NOT NULL,
    replay_session_id bigint,
    failure_class character varying(32),
    dry_run boolean DEFAULT false NOT NULL,
    cancelled_partition_count integer DEFAULT 0 NOT NULL,
    terminated_partition_count integer DEFAULT 0 NOT NULL,
    execution_started_at timestamp with time zone,
    CONSTRAINT pk_job_instance_archive PRIMARY KEY (id),
    CONSTRAINT ck_job_instance_archive_cancelled_partition_count CHECK ((cancelled_partition_count >= 0)),
    CONSTRAINT ck_job_instance_archive_terminated_partition_count CHECK ((terminated_partition_count >= 0)),
    CONSTRAINT ck_job_instance_archive_trigger_source CHECK (((trigger_request_id IS NOT NULL) OR ((trigger_type)::text = 'MANUAL'::text))),
    CONSTRAINT ck_job_instance_expected_duration_seconds CHECK ((expected_duration_seconds >= 0)),
    CONSTRAINT ck_job_instance_expected_partition_count CHECK ((expected_partition_count >= 0)),
    CONSTRAINT ck_job_instance_failed_partition_count CHECK ((failed_partition_count >= 0)),
    CONSTRAINT ck_job_instance_priority CHECK (((priority >= 1) AND (priority <= 9))),
    CONSTRAINT ck_job_instance_run_attempt CHECK ((run_attempt >= 1)),
    CONSTRAINT ck_job_instance_status CHECK ((instance_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING', 'PAUSED', 'PARTIAL_FAILED', 'SUCCESS', 'FAILED', 'CANCELLED', 'TERMINATED', 'SUCCESS_DRY_RUN', 'FAILED_DRY_RUN'))),
    CONSTRAINT ck_job_instance_success_partition_count CHECK ((success_partition_count >= 0)),
    CONSTRAINT ck_job_instance_trigger_type CHECK ((trigger_type IN ('SCHEDULED', 'API', 'MANUAL', 'EVENT', 'CATCH_UP', 'RERUN')))
);
CREATE INDEX idx_job_instance_archive_effective_watermark ON archive.job_instance_archive USING btree (tenant_id, job_definition_id, finished_at DESC NULLS LAST, id DESC) WHERE (((instance_status)::text = 'SUCCESS'::text) AND (replay_session_id IS NULL) AND (rerun_flag = false) AND (high_water_mark_out IS NOT NULL) AND ((high_water_mark_out)::text <> ''::text));
CREATE INDEX idx_job_instance_archive_finished ON archive.job_instance_archive USING btree (tenant_id, instance_status, finished_at);
COMMENT ON TABLE archive.job_instance_archive IS 'batch.job_instance 的冷表镜像；用于历史运行查询。';
COMMENT ON COLUMN archive.job_instance_archive.calendar_code IS 'V93/V98 镜像列：创建时日历快照，自 batch.job_instance 归档';
COMMENT ON COLUMN archive.job_instance_archive.data_interval_start IS 'V94/V97 镜像列：半开区间起点，自 batch.job_instance 归档';
COMMENT ON COLUMN archive.job_instance_archive.data_interval_end IS 'V94/V97 镜像列：半开区间终点，自 batch.job_instance 归档';
COMMENT ON COLUMN archive.job_instance_archive.job_definition_version IS 'V103 镜像字段：从 batch.job_instance 复制的 job_definition.version 快照。';
COMMENT ON COLUMN archive.job_instance_archive.rerun_policy_snapshot IS 'V103 镜像字段：从 batch.job_instance 复制的重跑策略快照。';
COMMENT ON COLUMN archive.job_instance_archive.replay_session_id IS 'V108 新增的镜像字段。';
COMMENT ON COLUMN archive.job_instance_archive.cancelled_partition_count IS '以 CANCELLED 状态完成的分区数量。';
COMMENT ON COLUMN archive.job_instance_archive.terminated_partition_count IS '以 TERMINATED 状态完成的分区数量。';
COMMENT ON COLUMN archive.job_instance_archive.execution_started_at IS '归档保留的首次实际执行入口时间，不从派发或认领时间推算。';

CREATE TABLE archive.job_partition_archive (
    id bigint DEFAULT nextval('batch.job_partition_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_instance_id bigint NOT NULL,
    partition_no integer NOT NULL,
    partition_key character varying(256),
    partition_status character varying(32) NOT NULL,
    worker_group character varying(128),
    worker_code character varying(128),
    lease_expire_at timestamp with time zone,
    retry_count integer DEFAULT 0 NOT NULL,
    business_key character varying(256),
    idempotency_key character varying(512),
    input_snapshot jsonb,
    output_summary jsonb,
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    current_invocation_id character varying(64),
    invocation_started_at timestamp with time zone,
    dry_run boolean DEFAULT false NOT NULL,
    source_file_id bigint,
    template_code character varying(128),
    target_ref character varying(256),
    job_instance_biz_date date,
    CONSTRAINT pk_job_partition_archive PRIMARY KEY (id),
    CONSTRAINT ck_job_partition_no CHECK ((partition_no >= 0)),
    CONSTRAINT ck_job_partition_retry_count CHECK ((retry_count >= 0)),
    CONSTRAINT ck_job_partition_status CHECK ((partition_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING', 'SUCCESS', 'FAILED', 'RETRYING', 'CANCELLED', 'TERMINATED')))
);
CREATE INDEX idx_job_partition_archive_instance ON archive.job_partition_archive USING btree (job_instance_id);
COMMENT ON TABLE archive.job_partition_archive IS 'batch.job_partition 的冷表镜像。';

CREATE TABLE archive.job_step_instance_archive (
    id bigint DEFAULT nextval('batch.job_step_instance_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_instance_id bigint NOT NULL,
    job_partition_id bigint,
    job_task_id bigint NOT NULL,
    step_code character varying(128) NOT NULL,
    step_type character varying(64) NOT NULL,
    step_status character varying(32) NOT NULL,
    retry_count integer DEFAULT 0 NOT NULL,
    related_file_id bigint,
    result_summary jsonb,
    error_code character varying(64),
    error_message character varying(2048),
    version bigint DEFAULT 0 NOT NULL,
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    error_key character varying(128),
    error_args jsonb,
    job_partition_ref_key bigint GENERATED ALWAYS AS (COALESCE(job_partition_id, (0)::bigint)) STORED,
    CONSTRAINT pk_job_step_instance_archive PRIMARY KEY (id),
    CONSTRAINT ck_job_step_instance_retry CHECK ((retry_count >= 0)),
    CONSTRAINT ck_job_step_instance_status CHECK ((step_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING', 'SUCCESS', 'FAILED', 'RETRYING', 'CANCELLED', 'TERMINATED')))
);
CREATE INDEX idx_job_step_instance_archive_instance ON archive.job_step_instance_archive USING btree (job_instance_id);
COMMENT ON TABLE archive.job_step_instance_archive IS 'batch.job_step_instance 的冷表镜像。';
COMMENT ON COLUMN archive.job_step_instance_archive.error_key IS '镜像 batch.job_step_instance.error_key';
COMMENT ON COLUMN archive.job_step_instance_archive.error_args IS '镜像 batch.job_step_instance.error_args';
COMMENT ON COLUMN archive.job_step_instance_archive.job_partition_ref_key IS '生成的 Step 分区引用身份的冷归档镜像。';

CREATE TABLE archive.job_task_archive (
    id bigint DEFAULT nextval('batch.job_task_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_instance_id bigint NOT NULL,
    job_partition_id bigint,
    task_type character varying(32) DEFAULT 'EXECUTION'::character varying NOT NULL,
    task_seq integer DEFAULT 1 NOT NULL,
    task_status character varying(32) NOT NULL,
    assigned_worker_code character varying(128),
    task_payload jsonb,
    result_summary jsonb,
    error_code character varying(64),
    error_message character varying(2048),
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    error_key character varying(128),
    error_args jsonb,
    priority integer,
    failure_class character varying(32),
    dry_run boolean DEFAULT false NOT NULL,
    effective_parameters jsonb,
    heartbeat_details jsonb,
    heartbeat_at timestamp with time zone,
    cancel_requested boolean DEFAULT false NOT NULL,
    task_timeout_seconds integer,
    process_staging_generation_id uuid,
    process_staging_batch_key text,
    job_partition_ref_key bigint GENERATED ALWAYS AS (COALESCE(job_partition_id, (0)::bigint)) STORED,
    job_instance_biz_date date NOT NULL,
    non_idempotent_started_at timestamp with time zone,
    external_outcome_resolution_version bigint,
    external_outcome_resolution_trigger_request_id bigint,
    external_outcome_resolution_consumed_at timestamp with time zone,
    execution_attempt_id character varying(64),
    CONSTRAINT pk_job_task_archive PRIMARY KEY (id),
    CONSTRAINT ck_job_task_archive_process_staging_generation_pair CHECK (((process_staging_generation_id IS NULL) = (process_staging_batch_key IS NULL))),
    CONSTRAINT ck_job_task_seq CHECK ((task_seq > 0)),
    CONSTRAINT ck_job_task_status CHECK ((task_status IN ('CREATED', 'READY', 'RUNNING', 'SUCCESS', 'FAILED', 'CANCELLED', 'TERMINATED'))),
    CONSTRAINT ck_job_task_type CHECK ((task_type IN ('EXECUTION', 'COMPENSATION', 'REPLAY', 'IMPORT', 'EXPORT', 'PROCESS', 'DISPATCH', 'GENERAL', 'WORKFLOW', 'ATOMIC')))
);
CREATE INDEX idx_job_task_archive_instance ON archive.job_task_archive USING btree (job_instance_id);
COMMENT ON TABLE archive.job_task_archive IS 'batch.job_task 的冷表镜像；保留任务执行证据。';
COMMENT ON COLUMN archive.job_task_archive.error_key IS '镜像 batch.job_task.error_key';
COMMENT ON COLUMN archive.job_task_archive.error_args IS '镜像 batch.job_task.error_args';
COMMENT ON COLUMN archive.job_task_archive.priority IS 'V88 镜像列, 默认从 batch.job_task 拷, 用于历史 task 的优先级回溯';
COMMENT ON COLUMN archive.job_task_archive.process_staging_generation_id IS '任务归档时最后一次 PROCESS 暂存代次。';
COMMENT ON COLUMN archive.job_task_archive.process_staging_batch_key IS '与归档暂存代次配对的精确 PROCESS batch_key。';
COMMENT ON COLUMN archive.job_task_archive.job_partition_ref_key IS '生成的 Task 分区引用身份的冷归档镜像。';
COMMENT ON COLUMN archive.job_task_archive.job_instance_biz_date IS '归档 Task 时保留所属 JobInstance 的业务日身份。';
COMMENT ON COLUMN archive.job_task_archive.non_idempotent_started_at IS 'batch.job_task.non_idempotent_started_at 的归档镜像，用于保留任务执行历史。';
COMMENT ON COLUMN archive.job_task_archive.external_outcome_resolution_version IS '归档的任务版本；其 EXTERNAL_OUTCOME_UNKNOWN 已经人工核实为未执行。';
COMMENT ON COLUMN archive.job_task_archive.external_outcome_resolution_trigger_request_id IS '获批后唯一可消费该未执行核实授权的根 Workflow 启动请求。';
COMMENT ON COLUMN archive.job_task_archive.external_outcome_resolution_consumed_at IS 'Worker 开始唯一获批外部重试的消费时间；即使 Worker 随后崩溃也不恢复授权。';
COMMENT ON COLUMN archive.job_task_archive.execution_attempt_id IS '归档任务最终认领的执行尝试标识';

CREATE TABLE archive.outbox_event_archive (
    id bigint DEFAULT nextval('batch.outbox_event_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    aggregate_type character varying(64) NOT NULL,
    aggregate_id bigint NOT NULL,
    event_type character varying(64) NOT NULL,
    event_key character varying(256) NOT NULL,
    payload_json jsonb NOT NULL,
    publish_status character varying(32) DEFAULT 'NEW'::character varying NOT NULL,
    publish_attempt integer DEFAULT 0 NOT NULL,
    next_publish_at timestamp with time zone,
    trace_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    priority integer,
    CONSTRAINT pk_outbox_event_archive PRIMARY KEY (id),
    CONSTRAINT ck_outbox_publish_attempt CHECK ((publish_attempt >= 0)),
    CONSTRAINT ck_outbox_publish_status CHECK ((publish_status IN ('NEW', 'PUBLISHING', 'PUBLISHED', 'FAILED', 'GIVE_UP')))
);
CREATE INDEX idx_outbox_event_archive_created ON archive.outbox_event_archive USING btree (publish_status, created_at);
COMMENT ON TABLE archive.outbox_event_archive IS 'batch.outbox_event 的冷表镜像；保留事件投递证据。';
COMMENT ON COLUMN archive.outbox_event_archive.priority IS 'V88 镜像列, 默认从 batch.outbox_event 拷, 用于历史投递事件的优先级回溯';

CREATE TABLE archive.pipeline_instance_archive (
    id bigint DEFAULT nextval('batch.pipeline_instance_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_code character varying(128) NOT NULL,
    pipeline_type character varying(32) NOT NULL,
    file_id bigint,
    related_job_instance_id bigint,
    current_stage character varying(64),
    last_success_stage character varying(64),
    run_status character varying(32) NOT NULL,
    trace_id character varying(128),
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    system_pipeline_code character varying(32),
    system_pipeline_version integer DEFAULT 1,
    CONSTRAINT pk_pipeline_instance_archive PRIMARY KEY (id),
    CONSTRAINT ck_pipeline_instance_archive_system_code_present CHECK ((system_pipeline_code IS NOT NULL)),
    CONSTRAINT ck_pipeline_instance_archive_system_version CHECK (((system_pipeline_version IS NOT NULL) AND (system_pipeline_version > 0))),
    CONSTRAINT ck_pipeline_instance_status CHECK ((run_status IN ('CREATED', 'RUNNING', 'SUCCESS', 'FAILED', 'COMPENSATING', 'TERMINATED'))),
    CONSTRAINT ck_pipeline_instance_type CHECK ((pipeline_type IN ('IMPORT', 'EXPORT', 'PROCESS', 'DISPATCH')))
);
COMMENT ON TABLE archive.pipeline_instance_archive IS 'batch.pipeline_instance 的冷表镜像。';

CREATE TABLE archive.pipeline_progress_archive (
    id bigint DEFAULT nextval('batch.pipeline_progress_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    pipeline_instance_id bigint NOT NULL,
    stage character varying(32) NOT NULL,
    position_marker character varying(512),
    processed_count bigint DEFAULT 0 NOT NULL,
    completed boolean DEFAULT false NOT NULL,
    completed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_pipeline_progress_archive PRIMARY KEY (id),
    CONSTRAINT ck_pipeline_progress_processed_count CHECK ((processed_count >= 0)),
    CONSTRAINT ck_pipeline_progress_stage CHECK ((stage IN ('LOAD', 'GENERATE')))
);
COMMENT ON TABLE archive.pipeline_progress_archive IS 'V164 新增的 batch.pipeline_progress 归档镜像。';

CREATE TABLE archive.pipeline_step_run_archive (
    id bigint DEFAULT nextval('batch.pipeline_step_run_id_seq'::regclass) NOT NULL,
    pipeline_instance_id bigint NOT NULL,
    step_code character varying(128) NOT NULL,
    stage_code character varying(64) NOT NULL,
    run_seq integer DEFAULT 1 NOT NULL,
    step_status character varying(32) NOT NULL,
    input_summary jsonb,
    output_summary jsonb,
    error_code character varying(64),
    error_message character varying(1024),
    retry_count integer DEFAULT 0 NOT NULL,
    duration_ms bigint DEFAULT 0 NOT NULL,
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    error_key character varying(128),
    error_args jsonb,
    CONSTRAINT pk_pipeline_step_run_archive PRIMARY KEY (id),
    CONSTRAINT ck_pipeline_step_run_duration CHECK ((duration_ms >= 0)),
    CONSTRAINT ck_pipeline_step_run_retry_count CHECK ((retry_count >= 0)),
    CONSTRAINT ck_pipeline_step_run_status CHECK ((step_status IN ('PENDING', 'RUNNING', 'SUCCESS', 'FAILED', 'RETRYING', 'SKIPPED')))
);
COMMENT ON TABLE archive.pipeline_step_run_archive IS 'batch.pipeline_step_run 的冷表镜像。';
COMMENT ON COLUMN archive.pipeline_step_run_archive.error_key IS '镜像 batch.pipeline_step_run.error_key';
COMMENT ON COLUMN archive.pipeline_step_run_archive.error_args IS '镜像 batch.pipeline_step_run.error_args';

CREATE TABLE archive.result_version_archive (
    id bigint DEFAULT nextval('batch.result_version_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    business_key character varying(256) NOT NULL,
    version_no integer NOT NULL,
    job_instance_id bigint NOT NULL,
    status character varying(32) NOT NULL,
    effective_at timestamp with time zone,
    deactivated_at timestamp with time zone,
    payload_storage character varying(32) DEFAULT 'INLINE_JSON'::character varying NOT NULL,
    payload_json jsonb,
    payload_ref character varying(512),
    generated_at timestamp with time zone NOT NULL,
    generated_by character varying(128),
    promotion_policy character varying(32) DEFAULT 'AUTO_LATEST'::character varying NOT NULL,
    approval_id bigint,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    dq_gate_status character varying(16),
    CONSTRAINT result_version_archive_pkey PRIMARY KEY (id),
    CONSTRAINT ck_result_version_archive_dq_gate_status CHECK (((dq_gate_status IS NULL) OR (dq_gate_status IN ('PASS', 'WARN', 'BLOCKED')))),
    CONSTRAINT ck_result_version_payload_storage CHECK ((payload_storage IN ('INLINE_JSON', 'EXTERNAL_REF', 'FILE_RECORD'))),
    CONSTRAINT ck_result_version_promotion_policy CHECK ((promotion_policy IN ('AUTO_LATEST', 'MANUAL_APPROVAL')))
);
CREATE UNIQUE INDEX result_version_archive_tenant_id_business_key_idx ON archive.result_version_archive USING btree (tenant_id, business_key) WHERE ((status)::text = 'EFFECTIVE'::text);
CREATE INDEX result_version_archive_tenant_id_business_key_status_idx ON archive.result_version_archive USING btree (tenant_id, business_key, status);
CREATE UNIQUE INDEX result_version_archive_tenant_id_business_key_version_no_idx ON archive.result_version_archive USING btree (tenant_id, business_key, version_no);
CREATE INDEX result_version_archive_tenant_id_job_instance_id_idx ON archive.result_version_archive USING btree (tenant_id, job_instance_id);
CREATE INDEX result_version_archive_tenant_id_status_generated_at_idx ON archive.result_version_archive USING btree (tenant_id, status, generated_at DESC);
COMMENT ON TABLE archive.result_version_archive IS 'V108 新增的 batch.result_version 归档镜像；记录由保留期调度器在状态为 ARCHIVED 时写入。';
COMMENT ON COLUMN archive.result_version_archive.business_key IS '业务主键: job:{jobCode}:{bizDate} / workflow:{wfCode}:{bizDate} / job:{jobCode}:{bizDate}:p={partitionKey}';
COMMENT ON COLUMN archive.result_version_archive.status IS 'PENDING / EFFECTIVE / SUPERSEDED / ARCHIVED — 同 business_key 至多 1 EFFECTIVE';
COMMENT ON COLUMN archive.result_version_archive.payload_storage IS 'INLINE_JSON: payload_json 直接存; EXTERNAL_REF: payload_ref 是 oss://...; FILE_RECORD: payload_ref 是 file_record:{id}';
COMMENT ON COLUMN archive.result_version_archive.promotion_policy IS 'AUTO_LATEST: 立即 EFFECTIVE; MANUAL_APPROVAL: 创建 PENDING 等审批';

CREATE TABLE archive.trigger_outbox_event_archive (
    id bigint DEFAULT nextval('batch.trigger_outbox_event_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    request_id character varying(128) NOT NULL,
    topic character varying(128) DEFAULT 'batch.trigger.launch.v1'::character varying NOT NULL,
    payload jsonb NOT NULL,
    publish_status character varying(16) DEFAULT 'NEW'::character varying NOT NULL,
    publish_attempt integer DEFAULT 0 NOT NULL,
    last_error character varying(2048),
    trace_id character varying(128),
    next_publish_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    published_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    publish_claim_token uuid,
    CONSTRAINT pk_trigger_outbox_event_archive PRIMARY KEY (id),
    CONSTRAINT ck_trigger_outbox_archive_claim_token CHECK ((((publish_status)::text = 'PUBLISHING'::text) = (publish_claim_token IS NOT NULL))),
    CONSTRAINT ck_trigger_outbox_status CHECK ((publish_status IN ('NEW', 'PUBLISHING', 'PUBLISHED', 'FAILED', 'GIVE_UP')))
);
CREATE INDEX idx_trigger_outbox_event_archive_created ON archive.trigger_outbox_event_archive USING btree (publish_status, created_at);
COMMENT ON TABLE archive.trigger_outbox_event_archive IS 'batch.trigger_outbox_event 的冷表镜像。';

CREATE TABLE archive.workflow_node_run_archive (
    id bigint DEFAULT nextval('batch.workflow_node_run_id_seq'::regclass) NOT NULL,
    workflow_run_id bigint NOT NULL,
    node_code character varying(128) NOT NULL,
    node_type character varying(32) NOT NULL,
    run_seq integer DEFAULT 1 NOT NULL,
    node_status character varying(32) NOT NULL,
    retry_count integer DEFAULT 0 NOT NULL,
    error_code character varying(64),
    error_message character varying(1024),
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    duration_ms bigint DEFAULT 0 NOT NULL,
    output jsonb,
    error_key character varying(128),
    error_args jsonb,
    sensor_next_probe_at timestamp with time zone,
    sensor_last_probe_at timestamp with time zone,
    sensor_probe_count integer DEFAULT 0 NOT NULL,
    sensor_error_count integer DEFAULT 0 NOT NULL,
    job_instance_id bigint,
    skip_reason_code character varying(64),
    skip_reason character varying(1024),
    source_payload_protected jsonb,
    CONSTRAINT pk_workflow_node_run_archive PRIMARY KEY (id),
    CONSTRAINT ck_workflow_node_run_duration CHECK ((duration_ms >= 0)),
    CONSTRAINT ck_workflow_node_run_retry CHECK ((retry_count >= 0)),
    CONSTRAINT ck_workflow_node_run_status CHECK ((node_status IN ('READY', 'RUNNING', 'SUCCESS', 'FAILED', 'SKIPPED'))),
    CONSTRAINT ck_workflow_node_run_type CHECK ((node_type IN ('TASK', 'GATEWAY', 'FILE_STEP', 'START', 'END', 'JOB')))
);
COMMENT ON TABLE archive.workflow_node_run_archive IS 'batch.workflow_node_run 的冷表镜像。';
COMMENT ON COLUMN archive.workflow_node_run_archive.output IS 'ADR-009: 同 batch.workflow_node_run.output，归档时直接复制';
COMMENT ON COLUMN archive.workflow_node_run_archive.error_key IS '镜像 batch.workflow_node_run.error_key';
COMMENT ON COLUMN archive.workflow_node_run_archive.error_args IS '镜像 batch.workflow_node_run.error_args';
COMMENT ON COLUMN archive.workflow_node_run_archive.job_instance_id IS 'batch.workflow_node_run.job_instance_id 的归档镜像；未记录 JobInstance 关联时为空。';
COMMENT ON COLUMN archive.workflow_node_run_archive.source_payload_protected IS '经 KMS 保护的源载荷快照，用于恢复跨业务日依赖等待。';

CREATE TABLE archive.workflow_run_archive (
    id bigint DEFAULT nextval('batch.workflow_run_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    related_job_instance_id bigint,
    biz_date date,
    run_status character varying(32) NOT NULL,
    current_node_code text,
    trace_id character varying(128),
    started_at timestamp with time zone,
    finished_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    dry_run boolean DEFAULT false NOT NULL,
    single_job_definition_id bigint,
    trigger_request_id bigint,
    workflow_version_snapshot integer,
    data_interval_start timestamp with time zone,
    data_interval_end timestamp with time zone,
    execution_snapshot jsonb,
    active_slot smallint DEFAULT 1 NOT NULL,
    CONSTRAINT pk_workflow_run_archive PRIMARY KEY (id),
    CONSTRAINT uk_workflow_run_archive_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_workflow_run_status CHECK ((run_status IN ('CREATED', 'RUNNING', 'PAUSED', 'SUCCESS', 'FAILED', 'TERMINATED', 'SUCCESS_DRY_RUN', 'FAILED_DRY_RUN')))
);
CREATE INDEX idx_workflow_run_archive_trigger_request ON archive.workflow_run_archive USING btree (tenant_id, trigger_request_id) WHERE (trigger_request_id IS NOT NULL);
COMMENT ON TABLE archive.workflow_run_archive IS 'batch.workflow_run 的冷表镜像。';

CREATE TABLE archive.workflow_terminal_notification_receipt_archive (
    tenant_id character varying(64) NOT NULL,
    event_key character varying(256) NOT NULL,
    payload_json jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT workflow_terminal_notification_receipt_archive_pkey PRIMARY KEY (tenant_id, event_key)
);
COMMENT ON TABLE archive.workflow_terminal_notification_receipt_archive IS 'Workflow 终态消费回执冷存；永久保留已消费身份，迟到事件不能重新展开投递。';
COMMENT ON COLUMN archive.workflow_terminal_notification_receipt_archive.tenant_id IS '事件所属租户。';
COMMENT ON COLUMN archive.workflow_terminal_notification_receipt_archive.event_key IS '稳定的租户/WorkflowRun/terminal 事件身份。';
COMMENT ON COLUMN archive.workflow_terminal_notification_receipt_archive.payload_json IS '首次消费的不可变终态载荷。';
COMMENT ON COLUMN archive.workflow_terminal_notification_receipt_archive.created_at IS '首次消费提交时间。';

CREATE TABLE archive.console_push_job_delivery_archive (
    id bigint NOT NULL,
    tenant_id character varying(64) NOT NULL,
    terminal_event_key character varying(256) NOT NULL,
    job_instance_id bigint NOT NULL,
    operator_id character varying(128),
    record_type character varying(16) NOT NULL,
    subscription_id bigint,
    subscription_fingerprint character varying(64),
    decision character varying(32),
    event_type character varying(64) NOT NULL,
    payload_json jsonb NOT NULL,
    delivery_status character varying(16),
    attempt integer DEFAULT 0 NOT NULL,
    next_retry_at timestamp with time zone,
    delivery_claim_token uuid,
    delivery_claim_until timestamp with time zone,
    http_status integer,
    error_message character varying(1024),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT console_push_job_delivery_archive_pkey PRIMARY KEY (id),
    CONSTRAINT ck_job_push_claim CHECK (((delivery_claim_token IS NULL) = (delivery_claim_until IS NULL))),
    CONSTRAINT ck_job_push_record CHECK (((((record_type)::text = 'DECISION'::text) AND (subscription_id IS NULL) AND (subscription_fingerprint IS NULL) AND (decision IS NOT NULL) AND (delivery_status IS NULL)) OR (((record_type)::text = 'DEVICE'::text) AND (subscription_id IS NOT NULL) AND (subscription_id > 0) AND (subscription_fingerprint IS NOT NULL) AND (length((subscription_fingerprint)::text) = 64) AND (operator_id IS NOT NULL) AND (length((operator_id)::text) > 0) AND (decision IS NULL) AND (delivery_status IS NOT NULL)))),
    CONSTRAINT console_push_job_delivery_attempt_check CHECK ((attempt >= 0)),
    CONSTRAINT console_push_job_delivery_decision_check CHECK ((decision IN ('DISABLED', 'DRY_RUN', 'NO_OPERATOR', 'NO_SUBSCRIPTIONS', 'QUEUED'))),
    CONSTRAINT console_push_job_delivery_delivery_status_check CHECK ((delivery_status IN ('PENDING', 'IN_FLIGHT', 'ACCEPTED', 'GONE', 'EXHAUSTED'))),
    CONSTRAINT console_push_job_delivery_record_type_check CHECK ((record_type IN ('DECISION', 'DEVICE'))),
    CONSTRAINT fk_console_push_job_delivery_cold_receipt FOREIGN KEY (tenant_id, terminal_event_key) REFERENCES archive.workflow_terminal_notification_receipt_archive(tenant_id, event_key)
);
CREATE INDEX idx_console_push_job_delivery_cold_receipt ON archive.console_push_job_delivery_archive USING btree (tenant_id, terminal_event_key);
CREATE INDEX idx_console_push_job_delivery_cold_tenant_time ON archive.console_push_job_delivery_archive USING btree (tenant_id, created_at DESC);
COMMENT ON TABLE archive.console_push_job_delivery_archive IS 'Job 终态 Web Push 决定和设备投递冷存；与原通知回执一并迁移。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.id IS '决定或设备意图的持久身份。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.tenant_id IS 'Job 事实与收件设备所属租户。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.terminal_event_key IS '原 Job 终态事实键，与消费回执同租户关联。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.job_instance_id IS '原 Job 实例身份，不代替 Workflow 根身份。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.operator_id IS '事实中冻结的提交人；不从当前配置重新推算。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.record_type IS '不可变首次决定或逐设备待投递意图。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.subscription_id IS '首次选中的设备订阅；不设外键以允许用户撤销订阅且保留投递证据。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.subscription_fingerprint IS '原 tenant/user/device/endpoint/keys 的 SHA-256 摘要，不复制设备凭据。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.decision IS '首次接纳时的不可变开关/无目标/已排队决定；不是当前送达状态。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.event_type IS 'Job 原终态的推送展示分类，不是新业务事件总线编码。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.payload_json IS '首次接纳冻结的通知载荷，不含 endpoint 或设备密钥。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.delivery_status IS '设备投递状态；ACCEPTED 只表示 provider 已接纳。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.attempt IS '设备投递尝试次数。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.next_retry_at IS '下次允许尝试时间，空值表示不自动重投。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.delivery_claim_token IS '认领身份，旧执行者回写必须被围栏拒绝。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.delivery_claim_until IS '在途认领期限，过期不代表远端未接纳。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.http_status IS '已观察到的 provider HTTP 状态；未观察到则为空。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.error_message IS '有界脱敏的失败/未知结果原因。';
COMMENT ON COLUMN archive.console_push_job_delivery_archive.created_at IS '首次接纳或创建设备意图的时间。';

CREATE TABLE archive.notification_delivery_log_archive (
    id bigint NOT NULL,
    tenant_id character varying(64) NOT NULL,
    rule_id bigint NOT NULL,
    channel_code character varying(64) NOT NULL,
    event_type character varying(64) NOT NULL,
    alert_event_id bigint,
    payload_json jsonb NOT NULL,
    delivery_status character varying(32) DEFAULT 'PENDING'::character varying NOT NULL,
    error_message character varying(1024),
    attempt integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    error_key character varying(128),
    error_args jsonb,
    terminal_event_key character varying(256),
    next_retry_at timestamp with time zone,
    delivery_claim_token uuid,
    delivery_claim_until timestamp with time zone,
    CONSTRAINT notification_delivery_log_archive_pkey PRIMARY KEY (id),
    CONSTRAINT ck_notification_delivery_status CHECK ((delivery_status IN ('PENDING', 'SUCCESS', 'FAILED', 'EXHAUSTED'))),
    CONSTRAINT fk_notification_delivery_log_cold_receipt FOREIGN KEY (tenant_id, terminal_event_key) REFERENCES archive.workflow_terminal_notification_receipt_archive(tenant_id, event_key)
);
CREATE INDEX idx_notification_delivery_log_cold_receipt ON archive.notification_delivery_log_archive USING btree (tenant_id, terminal_event_key);
CREATE INDEX idx_notification_delivery_log_cold_tenant_time ON archive.notification_delivery_log_archive USING btree (tenant_id, created_at DESC);
COMMENT ON TABLE archive.notification_delivery_log_archive IS 'Workflow 终态订阅规则投递冷存；保留原结果与人工恢复身份。';
COMMENT ON COLUMN archive.notification_delivery_log_archive.event_type IS '通知对应的业务事件类型。';
COMMENT ON COLUMN archive.notification_delivery_log_archive.payload_json IS '通知渲染载荷 JSON。';
COMMENT ON COLUMN archive.notification_delivery_log_archive.delivery_status IS '通知投递状态。';
COMMENT ON COLUMN archive.notification_delivery_log_archive.error_key IS '同 pipeline_step_run.error_key';
COMMENT ON COLUMN archive.notification_delivery_log_archive.error_args IS '同 pipeline_step_run.error_args';
COMMENT ON COLUMN archive.notification_delivery_log_archive.terminal_event_key IS '可靠 Workflow 终态投递的稳定事件身份。';
COMMENT ON COLUMN archive.notification_delivery_log_archive.next_retry_at IS '可靠终态通知下次投递时间；空值表示无需自动投递。';
COMMENT ON COLUMN archive.notification_delivery_log_archive.delivery_claim_token IS '本轮投递认领 token，回写必须匹配。';
COMMENT ON COLUMN archive.notification_delivery_log_archive.delivery_claim_until IS '认领租约截止时间，过期可恢复。';

CREATE TABLE archive.webhook_delivery_log_archive (
    id bigint NOT NULL,
    tenant_id character varying(64) NOT NULL,
    subscription_id bigint NOT NULL,
    event_type character varying(64) NOT NULL,
    payload_json jsonb NOT NULL,
    http_status integer,
    response_body character varying(2048),
    delivery_status character varying(32) DEFAULT 'PENDING'::character varying NOT NULL,
    attempt integer DEFAULT 0 NOT NULL,
    next_retry_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    terminal_event_key character varying(256),
    delivery_claim_token uuid,
    delivery_claim_until timestamp with time zone,
    CONSTRAINT webhook_delivery_log_archive_pkey PRIMARY KEY (id),
    CONSTRAINT ck_webhook_delivery_status CHECK ((delivery_status IN ('PENDING', 'SUCCESS', 'FAILED', 'EXHAUSTED', 'GIVE_UP'))),
    CONSTRAINT fk_webhook_delivery_log_cold_receipt FOREIGN KEY (tenant_id, terminal_event_key) REFERENCES archive.workflow_terminal_notification_receipt_archive(tenant_id, event_key)
);
CREATE INDEX idx_webhook_delivery_log_cold_receipt ON archive.webhook_delivery_log_archive USING btree (tenant_id, terminal_event_key);
CREATE INDEX idx_webhook_delivery_log_cold_tenant_time ON archive.webhook_delivery_log_archive USING btree (tenant_id, created_at DESC);
COMMENT ON TABLE archive.webhook_delivery_log_archive IS 'Workflow 终态 Webhook 投递冷存；仅收纳已闭合通知族。';
COMMENT ON COLUMN archive.webhook_delivery_log_archive.event_type IS 'Webhook 对应的业务事件类型。';
COMMENT ON COLUMN archive.webhook_delivery_log_archive.payload_json IS 'Webhook 请求载荷 JSON。';
COMMENT ON COLUMN archive.webhook_delivery_log_archive.http_status IS '下游 HTTP 响应状态码。';
COMMENT ON COLUMN archive.webhook_delivery_log_archive.delivery_status IS 'Webhook 投递状态。';
COMMENT ON COLUMN archive.webhook_delivery_log_archive.next_retry_at IS '下一次 Webhook 重试时点。';
COMMENT ON COLUMN archive.webhook_delivery_log_archive.terminal_event_key IS '可靠 Workflow 终态投递的稳定事件身份。';
COMMENT ON COLUMN archive.webhook_delivery_log_archive.delivery_claim_token IS '本轮投递认领 token，回写必须匹配。';
COMMENT ON COLUMN archive.webhook_delivery_log_archive.delivery_claim_until IS '认领租约截止时间，过期可恢复。';
