-- =========================================================
-- V6 - 文件模板、传输渠道、入站归属与扫描状态、文件流水线与取证导出
-- 说明：依赖 V3–V5；置于运行态 V7 之前，为 job_partition 等运行表提供外键引用目标。
-- 范围：共 21 张基表（由 V1–V406 全量结构基线等价收口，后续变更请递增 V13+）
-- =========================================================

CREATE SEQUENCE batch.external_event_delivery_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.external_event_delivery (
    id bigint DEFAULT nextval('batch.external_event_delivery_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    event_source character varying(128) NOT NULL,
    event_id character varying(256) NOT NULL,
    event_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    request_id character varying(128) NOT NULL,
    payload_snapshot jsonb NOT NULL,
    target_workflow_definition_ids jsonb NOT NULL,
    trace_id character varying(128) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT external_event_delivery_pkey PRIMARY KEY (id),
    CONSTRAINT uk_external_event_delivery_identity UNIQUE (tenant_id, event_source, event_id),
    CONSTRAINT uk_external_event_delivery_request UNIQUE (tenant_id, request_id),
    CONSTRAINT uk_external_event_delivery_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_external_event_delivery_targets CHECK (
CASE
    WHEN (jsonb_typeof(target_workflow_definition_ids) = 'array'::text) THEN (jsonb_array_length(target_workflow_definition_ids) > 0)
    ELSE false
END)
);
ALTER SEQUENCE batch.external_event_delivery_id_seq OWNED BY batch.external_event_delivery.id;
COMMENT ON TABLE batch.external_event_delivery IS '已受理的外部事件及其不可变载荷和首次受理时冻结的 Workflow 目标快照。';
COMMENT ON COLUMN batch.external_event_delivery.payload_snapshot IS '外部事件首次受理时冻结的规范化请求载荷。';
COMMENT ON COLUMN batch.external_event_delivery.trace_id IS '首次受理投递的链路标识；幂等重投时保持不变。';

CREATE SEQUENCE batch.external_event_expectation_definition_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.external_event_expectation_definition (
    id bigint DEFAULT nextval('batch.external_event_expectation_definition_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    event_code character varying(128) NOT NULL,
    expected_local_time time without time zone NOT NULL,
    due_local_time time without time zone,
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT external_event_expectation_definition_pkey PRIMARY KEY (id),
    CONSTRAINT uk_external_event_expectation_definition UNIQUE (tenant_id, calendar_code, workflow_definition_id, event_code),
    CONSTRAINT ck_external_event_expectation_due_time CHECK (((due_local_time IS NULL) OR (due_local_time > expected_local_time))),
    CONSTRAINT fk_external_event_expectation_workflow FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES workflow_definition(tenant_id, id),
    CONSTRAINT fk_external_event_expectation_workflow_calendar FOREIGN KEY (tenant_id, workflow_definition_id, calendar_code) REFERENCES workflow_definition(tenant_id, id, calendar_code)
);
ALTER SEQUENCE batch.external_event_expectation_definition_id_seq OWNED BY batch.external_event_expectation_definition.id;
CREATE INDEX idx_external_event_expectation_enabled ON batch.external_event_expectation_definition USING btree (tenant_id, calendar_code, enabled, workflow_definition_id);
CREATE INDEX idx_external_event_expectation_workflow_calendar_fk ON batch.external_event_expectation_definition USING btree (tenant_id, workflow_definition_id, calendar_code);
COMMENT ON TABLE batch.external_event_expectation_definition IS '租户日历每个已开启业务日对应的周期性外部事件预期项。';

CREATE SEQUENCE batch.file_channel_config_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.file_channel_config (
    id bigint DEFAULT nextval('batch.file_channel_config_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    channel_code character varying(128) NOT NULL,
    channel_name character varying(256) NOT NULL,
    channel_type character varying(32) NOT NULL,
    target_endpoint character varying(1024),
    auth_type character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    config_json jsonb NOT NULL,
    receipt_policy character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    timeout_seconds integer DEFAULT 0 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    is_deleted boolean DEFAULT false NOT NULL,
    CONSTRAINT file_channel_config_pkey PRIMARY KEY (id),
    CONSTRAINT uk_file_channel_config UNIQUE (tenant_id, channel_code),
    CONSTRAINT ck_file_channel_auth_type CHECK ((auth_type IN ('NONE', 'PASSWORD', 'KEY_PAIR', 'TOKEN', 'OAUTH2', 'CUSTOM'))),
    CONSTRAINT ck_file_channel_receipt_policy CHECK ((receipt_policy IN ('NONE', 'SYNC', 'ASYNC', 'POLLING'))),
    CONSTRAINT ck_file_channel_timeout CHECK ((timeout_seconds >= 0)),
    CONSTRAINT ck_file_channel_type CHECK ((channel_type IN ('SFTP', 'API', 'API_PUSH', 'EMAIL', 'NAS', 'OSS', 'LOCAL')))
);
ALTER SEQUENCE batch.file_channel_config_id_seq OWNED BY batch.file_channel_config.id;
CREATE INDEX idx_file_channel_config_active ON batch.file_channel_config USING btree (tenant_id, channel_code) WHERE (is_deleted = false);
CREATE INDEX idx_file_channel_enabled ON batch.file_channel_config USING btree (tenant_id, channel_type, enabled);
CREATE INDEX idx_file_channel_tenant_id_desc ON batch.file_channel_config USING btree (tenant_id, id DESC);
COMMENT ON TABLE batch.file_channel_config IS '文件接收或分发通道配置；端点和凭据仅通过受控引用保存。';
COMMENT ON COLUMN batch.file_channel_config.channel_type IS '通道协议或后端类型。';
COMMENT ON COLUMN batch.file_channel_config.target_endpoint IS '目标端点；需经过 SSRF 与协议安全校验。';
COMMENT ON COLUMN batch.file_channel_config.auth_type IS '通道认证方式；凭据从 secret 引用解析。';
COMMENT ON COLUMN batch.file_channel_config.config_json IS '通道协议配置 JSON；敏感字段不允许明文持久化。';
COMMENT ON COLUMN batch.file_channel_config.receipt_policy IS '下游回执确认策略。';
COMMENT ON COLUMN batch.file_channel_config.timeout_seconds IS '单次通道调用超时秒数。';
COMMENT ON COLUMN batch.file_channel_config.is_deleted IS '软删除标记(同 file_template_config); recreate 同 channel_code 走 upsert 自动复活, 不产生幽灵双行';

CREATE SEQUENCE batch.file_error_record_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.file_error_record (
    id bigint DEFAULT nextval('batch.file_error_record_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    file_id bigint,
    pipeline_instance_id bigint,
    pipeline_step_run_id bigint,
    record_no bigint,
    error_code character varying(128) NOT NULL,
    error_message character varying(1024),
    error_stage character varying(64),
    is_skipped boolean DEFAULT false NOT NULL,
    skip_action character varying(32),
    raw_record jsonb,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    error_key character varying(128),
    error_args jsonb,
    source_row_num bigint,
    source_column character varying(256),
    CONSTRAINT file_error_record_pkey PRIMARY KEY (id)
);
ALTER SEQUENCE batch.file_error_record_id_seq OWNED BY batch.file_error_record.id;
CREATE INDEX idx_file_error_record_created_at ON batch.file_error_record USING btree (created_at DESC);
CREATE INDEX idx_file_error_record_tenant_file ON batch.file_error_record USING btree (tenant_id, file_id, error_stage, error_code);
COMMENT ON TABLE batch.file_error_record IS '文件解析或校验的坏记录明细；支持定位源行和源列。';
COMMENT ON COLUMN batch.file_error_record.error_code IS '坏记录标准化错误码。';
COMMENT ON COLUMN batch.file_error_record.error_message IS '坏记录错误摘要。';
COMMENT ON COLUMN batch.file_error_record.error_stage IS '坏记录产生的处理阶段。';
COMMENT ON COLUMN batch.file_error_record.error_key IS '同 pipeline_step_run.error_key';
COMMENT ON COLUMN batch.file_error_record.error_args IS '同 pipeline_step_run.error_args';
COMMENT ON COLUMN batch.file_error_record.source_row_num IS '源文件 1-based 物理行号(Excel 行 / 文本行);用于坏行回原表定位,非 Excel 路径可空';
COMMENT ON COLUMN batch.file_error_record.source_column IS '出错列的表头名;无法定位到具体列时为空';

CREATE TABLE batch.file_governance_reconcile_cursor (
    storage_id character varying(64) NOT NULL,
    object_prefix text NOT NULL,
    next_marker text,
    revisit_marker text,
    revisit_budget bigint DEFAULT 1 NOT NULL,
    revisit_remaining bigint DEFAULT 1 NOT NULL,
    next_lane character varying(8) DEFAULT 'FORWARD'::character varying NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT file_governance_reconcile_cursor_pkey PRIMARY KEY (storage_id, object_prefix),
    CONSTRAINT file_governance_reconcile_cursor_check CHECK (((revisit_remaining > 0) AND (revisit_remaining <= revisit_budget))),
    CONSTRAINT file_governance_reconcile_cursor_next_lane_check CHECK ((next_lane IN ('FORWARD', 'REVISIT'))),
    CONSTRAINT file_governance_reconcile_cursor_revisit_budget_check CHECK ((revisit_budget > 0)),
    CONSTRAINT file_governance_reconcile_cursor_storage_id_check CHECK (((storage_id)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT file_governance_reconcile_cursor_version_check CHECK ((version >= 0))
);
COMMENT ON TABLE batch.file_governance_reconcile_cursor IS '对象治理对账共享的有界分页进度，不表达文件处理状态。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.storage_id IS '物理存储、桶和部署命名空间的摘要。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.object_prefix IS '本次对账使用的对象前缀，空字符串表示整个桶。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.next_marker IS '下次对账页的起点；空值表示从该前缀的起点扫描。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.revisit_marker IS '回访游标，用于发现前向游标之前后来出现的对象。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.revisit_budget IS '本轮回访最多读取的页数。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.revisit_remaining IS '本轮回访尚可读取的页数。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.next_lane IS '下一次执行前向扫描或回访扫描。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.version IS '分页进度乐观并发版本。';
COMMENT ON COLUMN batch.file_governance_reconcile_cursor.updated_at IS '分页进度最近更新时间。';

CREATE SEQUENCE batch.file_group_expectation_definition_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.file_group_expectation_definition (
    id bigint DEFAULT nextval('batch.file_group_expectation_definition_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    file_group_code character varying(128) NOT NULL,
    expected_local_time time without time zone NOT NULL,
    due_local_time time without time zone,
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT file_group_expectation_definition_pkey PRIMARY KEY (id),
    CONSTRAINT uk_file_group_expectation_definition UNIQUE (tenant_id, calendar_code, workflow_definition_id, file_group_code),
    CONSTRAINT ck_file_group_expectation_due_time CHECK (((due_local_time IS NULL) OR (due_local_time > expected_local_time))),
    CONSTRAINT fk_file_group_expectation_workflow FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES workflow_definition(tenant_id, id),
    CONSTRAINT fk_file_group_expectation_workflow_calendar FOREIGN KEY (tenant_id, workflow_definition_id, calendar_code) REFERENCES workflow_definition(tenant_id, id, calendar_code)
);
ALTER SEQUENCE batch.file_group_expectation_definition_id_seq OWNED BY batch.file_group_expectation_definition.id;
CREATE INDEX idx_file_group_expectation_enabled ON batch.file_group_expectation_definition USING btree (tenant_id, calendar_code, enabled, workflow_definition_id);
CREATE INDEX idx_file_group_expectation_workflow_calendar_fk ON batch.file_group_expectation_definition USING btree (tenant_id, workflow_definition_id, calendar_code);
COMMENT ON TABLE batch.file_group_expectation_definition IS '配置的租户日历每个已开启业务日对应的周期性文件组预期项。';

CREATE SEQUENCE batch.file_record_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.file_record (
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
    CONSTRAINT file_record_pkey PRIMARY KEY (id),
    CONSTRAINT ck_file_record_category_v2 CHECK ((file_category IN ('INPUT', 'OUTPUT', 'INTERMEDIATE', 'ARCHIVE', 'EXPORT_TRIGGER'))),
    CONSTRAINT ck_file_record_checksum_type CHECK ((checksum_type IN ('NONE', 'MD5', 'SHA-1', 'SHA-256'))),
    CONSTRAINT ck_file_record_file_size CHECK ((file_size_bytes >= 0)),
    CONSTRAINT ck_file_record_format CHECK ((file_format_type IN ('DELIMITED', 'FIXED_WIDTH', 'EXCEL', 'XML', 'JSON', 'BINARY'))),
    CONSTRAINT ck_file_record_generation_no CHECK ((file_generation_no > 0)),
    CONSTRAINT ck_file_record_source_type CHECK ((source_type IN ('UPLOAD', 'SFTP', 'API', 'GENERATED', 'SYSTEM'))),
    CONSTRAINT ck_file_record_status CHECK ((file_status IN ('RECEIVED', 'PARSING', 'PARSED', 'VALIDATED', 'LOADED', 'GENERATED', 'DISPATCHING', 'DISPATCHED', 'ARCHIVED', 'FAILED', 'DELETED'))),
    CONSTRAINT ck_file_record_storage_type CHECK ((storage_type IN ('LOCAL', 'NAS', 'S3', 'OSS', 'HDFS', 'DB_BLOB')))
);
ALTER SEQUENCE batch.file_record_id_seq OWNED BY batch.file_record.id;
CREATE INDEX idx_file_record_active_tenant_bizdate ON batch.file_record USING btree (tenant_id, biz_date) WHERE (file_status NOT IN ('DELETED', 'ARCHIVED'));
CREATE INDEX idx_file_record_arrival_group_code_expr ON batch.file_record USING btree (tenant_id, ((metadata_json ->> 'fileGroupCode'::text))) WHERE (metadata_json ? 'fileGroupCode'::text);
CREATE INDEX idx_file_record_arrival_state_expr ON batch.file_record USING btree (tenant_id, COALESCE((metadata_json ->> 'arrivalState'::text), 'WAITING_ARRIVAL'::text)) WHERE (metadata_json ? 'fileGroupCode'::text);
CREATE INDEX idx_file_record_biz_date ON batch.file_record USING btree (tenant_id, biz_date, created_at);
CREATE INDEX idx_file_record_biz_type_status ON batch.file_record USING btree (tenant_id, biz_type, file_status);
CREATE INDEX idx_file_record_file_name_trgm ON batch.file_record USING gin (file_name gin_trgm_ops);
CREATE INDEX idx_file_record_latest ON batch.file_record USING btree (tenant_id, is_latest, file_name);
CREATE INDEX idx_file_record_metadata_json_gin ON batch.file_record USING gin (metadata_json);
CREATE INDEX idx_file_record_metadata_json_gin_partial ON batch.file_record USING gin (metadata_json) WHERE (metadata_json IS NOT NULL);
CREATE INDEX idx_file_record_tenant_id_desc ON batch.file_record USING btree (tenant_id, id DESC);
CREATE INDEX idx_file_record_trace_id ON batch.file_record USING btree (trace_id);
CREATE UNIQUE INDEX uk_file_record_no_checksum ON batch.file_record USING btree (tenant_id, storage_path) WHERE (checksum_value IS NULL);
CREATE UNIQUE INDEX uk_file_record_tenant_id ON batch.file_record USING btree (tenant_id, id);
CREATE UNIQUE INDEX uk_file_record_with_checksum ON batch.file_record USING btree (tenant_id, checksum_value, storage_path) WHERE (checksum_value IS NOT NULL);
COMMENT ON TABLE batch.file_record IS '文件接收、完整性校验、存储与生命周期的权威记录。';
COMMENT ON COLUMN batch.file_record.biz_type IS '文件所属业务类型。';
COMMENT ON COLUMN batch.file_record.file_format_type IS '文件格式类型。';
COMMENT ON COLUMN batch.file_record.mime_type IS '文件媒体类型。';
COMMENT ON COLUMN batch.file_record.checksum_type IS '完整性校验算法。';
COMMENT ON COLUMN batch.file_record.checksum_value IS '按 checksum_type 计算的内容摘要。';
COMMENT ON COLUMN batch.file_record.storage_type IS '对象存储后端类型；决定 storage_path 的解释方式。';
COMMENT ON COLUMN batch.file_record.storage_path IS '对象存储定位路径；不包含访问凭据。';
COMMENT ON COLUMN batch.file_record.file_version IS '同业务文件的版本号或供应方版本标识。';
COMMENT ON COLUMN batch.file_record.source_type IS '文件到达来源类型。';
COMMENT ON COLUMN batch.file_record.source_ref IS '来源系统或上传会话引用。';
COMMENT ON COLUMN batch.file_record.file_status IS '文件生命周期状态机。';
COMMENT ON COLUMN batch.file_record.trace_id IS '文件链路标识。';
COMMENT ON COLUMN batch.file_record.metadata_json IS '文件扩展元数据 JSON。';
COMMENT ON COLUMN batch.file_record.arrival_channel_code IS '由可信入口登记的文件到达渠道编码；未建立身份时为空。';
COMMENT ON COLUMN batch.file_record.legacy_channel_fallback IS '迁移前已存在的历史记录允许沿用来源类型匹配。';

CREATE SEQUENCE batch.file_template_config_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.file_template_config (
    id bigint DEFAULT nextval('batch.file_template_config_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    template_code character varying(128) NOT NULL,
    template_name character varying(256) NOT NULL,
    template_type character varying(32) NOT NULL,
    biz_type character varying(64),
    file_format_type character varying(32) NOT NULL,
    charset character varying(32),
    target_charset character varying(32),
    with_bom boolean DEFAULT false NOT NULL,
    line_separator character varying(16),
    delimiter character varying(8),
    quote_char character varying(8),
    escape_char character varying(8),
    record_length integer DEFAULT 0 NOT NULL,
    header_rows integer DEFAULT 0 NOT NULL,
    footer_rows integer DEFAULT 0 NOT NULL,
    header_template jsonb,
    trailer_template jsonb,
    checksum_type character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    compress_type character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    encrypt_type character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    naming_rule character varying(512),
    field_mappings jsonb,
    validation_rule_set jsonb,
    default_query_code character varying(128),
    default_query_sql text,
    query_param_schema jsonb,
    streaming_enabled boolean DEFAULT true NOT NULL,
    page_size integer DEFAULT 1000 NOT NULL,
    fetch_size integer DEFAULT 1000 NOT NULL,
    chunk_size integer DEFAULT 500 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    version integer DEFAULT 1 NOT NULL,
    description character varying(1024),
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    preprocess_pipeline jsonb,
    preview_masking_enabled boolean DEFAULT false NOT NULL,
    error_line_masking_enabled boolean DEFAULT false NOT NULL,
    log_masking_enabled boolean DEFAULT false NOT NULL,
    content_encryption_enabled boolean DEFAULT false NOT NULL,
    encryption_key_ref character varying(256),
    download_requires_approval boolean DEFAULT false NOT NULL,
    masking_rule_set character varying(128),
    export_data_ref character varying(128),
    load_target_ref character varying(128),
    is_deleted boolean DEFAULT false NOT NULL,
    CONSTRAINT file_template_config_pkey PRIMARY KEY (id),
    CONSTRAINT uk_file_template_tenant_code_version UNIQUE (tenant_id, template_code, version),
    CONSTRAINT ck_file_template_checksum_type CHECK ((checksum_type IN ('NONE', 'MD5', 'SHA-256'))),
    CONSTRAINT ck_file_template_chunk_size CHECK ((chunk_size > 0)),
    CONSTRAINT ck_file_template_compress_type CHECK ((compress_type IN ('NONE', 'ZIP', 'GZIP'))),
    CONSTRAINT ck_file_template_encrypt_type CHECK ((encrypt_type IN ('NONE', 'AES', 'PGP', 'CUSTOM'))),
    CONSTRAINT ck_file_template_fetch_size CHECK ((fetch_size > 0)),
    CONSTRAINT ck_file_template_footer_rows CHECK ((footer_rows >= 0)),
    CONSTRAINT ck_file_template_format CHECK ((file_format_type IN ('DELIMITED', 'FIXED_WIDTH', 'EXCEL', 'XML', 'JSON', 'BINARY'))),
    CONSTRAINT ck_file_template_header_rows CHECK ((header_rows >= 0)),
    CONSTRAINT ck_file_template_page_size CHECK ((page_size > 0)),
    CONSTRAINT ck_file_template_record_length CHECK ((record_length >= 0)),
    CONSTRAINT ck_file_template_type CHECK ((template_type IN ('IMPORT', 'EXPORT', 'SHARED'))),
    CONSTRAINT ck_file_template_version CHECK ((version > 0))
);
ALTER SEQUENCE batch.file_template_config_id_seq OWNED BY batch.file_template_config.id;
CREATE INDEX idx_file_template_config_active ON batch.file_template_config USING btree (tenant_id, template_code) WHERE (is_deleted = false);
CREATE INDEX idx_file_template_enabled_updated ON batch.file_template_config USING btree (enabled, updated_at);
CREATE INDEX idx_file_template_tenant_code_version ON batch.file_template_config USING btree (tenant_id, template_code, version DESC);
CREATE INDEX idx_file_template_type_biz ON batch.file_template_config USING btree (tenant_id, template_type, biz_type);
COMMENT ON TABLE batch.file_template_config IS '文件格式、校验、脱敏、加密和处理目标的租户模板配置。';
COMMENT ON COLUMN batch.file_template_config.template_type IS '模板用途类型；区分导入、导出和分发场景。';
COMMENT ON COLUMN batch.file_template_config.biz_type IS '模板适用业务类型。';
COMMENT ON COLUMN batch.file_template_config.file_format_type IS '文件格式类型；决定解析和写出实现。';
COMMENT ON COLUMN batch.file_template_config.checksum_type IS '模板要求的完整性校验算法。';
COMMENT ON COLUMN batch.file_template_config.compress_type IS '压缩算法配置。';
COMMENT ON COLUMN batch.file_template_config.encrypt_type IS '应用层或存储层加密类型。';
COMMENT ON COLUMN batch.file_template_config.naming_rule IS '生成文件名的受控规则。';
COMMENT ON COLUMN batch.file_template_config.validation_rule_set IS '文件校验规则集引用。';
COMMENT ON COLUMN batch.file_template_config.version IS '模板配置乐观锁版本。';
COMMENT ON COLUMN batch.file_template_config.preprocess_pipeline IS '导入前预处理流水线引用。';
COMMENT ON COLUMN batch.file_template_config.preview_masking_enabled IS 'Console 预览和样例行的脱敏开关。';
COMMENT ON COLUMN batch.file_template_config.error_line_masking_enabled IS '坏记录和错误行持久化时的脱敏开关。';
COMMENT ON COLUMN batch.file_template_config.log_masking_enabled IS '校验和质量检查日志消息的脱敏开关。';
COMMENT ON COLUMN batch.file_template_config.content_encryption_enabled IS '对象是否使用应用层加密存储；加密类型和密钥引用见 encrypt_type 与 encryption_key_ref。';
COMMENT ON COLUMN batch.file_template_config.encryption_key_ref IS '加密密钥引用；禁止保存密钥明文。';
COMMENT ON COLUMN batch.file_template_config.download_requires_approval IS '预签名下载所需的审批记录 ID。';
COMMENT ON COLUMN batch.file_template_config.masking_rule_set IS '可选的命名脱敏规则集，例如 PCI_BASIC。';
COMMENT ON COLUMN batch.file_template_config.export_data_ref IS 'GenerateStep 使用的 ExportDataPlugin 标识；EXPORT 模板必须设置。支持 sql_template_export（需要 default_query_sql），以及 jdbc_mapped_export（需要 query_param_schema.jdbcMappedExport）。';
COMMENT ON COLUMN batch.file_template_config.load_target_ref IS 'LoadStep 使用的 ImportLoadPlugin 标识；IMPORT 模板必须设置。支持 jdbc_mapped（需要 query_param_schema.jdbcMappedImport）。';
COMMENT ON COLUMN batch.file_template_config.is_deleted IS '软删除标记(true = 已删除);业务 SELECT 默认过滤,delete 路径 UPDATE,upsert 路径 ON CONFLICT 复活 is_deleted=false。CommonFragments.xml#activePredicate';

CREATE SEQUENCE batch.forensic_export_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.forensic_export_log (
    id bigint DEFAULT nextval('batch.forensic_export_log_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    export_id character varying(128) NOT NULL,
    biz_date_from date NOT NULL,
    biz_date_to date NOT NULL,
    job_codes jsonb,
    scope jsonb NOT NULL,
    export_format character varying(32) NOT NULL,
    status character varying(32) NOT NULL,
    storage_path character varying(1024),
    file_size_bytes bigint,
    sha256 character varying(64),
    row_counts jsonb,
    error_message character varying(2048),
    requested_by character varying(128) NOT NULL,
    requested_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    completed_at timestamp with time zone,
    retention_until date,
    trace_id character varying(128),
    CONSTRAINT forensic_export_log_pkey PRIMARY KEY (id),
    CONSTRAINT forensic_export_log_tenant_id_export_id_key UNIQUE (tenant_id, export_id),
    CONSTRAINT ck_forensic_export_dates CHECK ((biz_date_from <= biz_date_to)),
    CONSTRAINT ck_forensic_export_format CHECK ((export_format IN ('BUNDLE', 'JSON', 'CSV'))),
    CONSTRAINT ck_forensic_export_status CHECK ((status IN ('PROCESSING', 'COMPLETED', 'FAILED')))
);
ALTER SEQUENCE batch.forensic_export_log_id_seq OWNED BY batch.forensic_export_log.id;
CREATE INDEX idx_forensic_export_log_tenant_bizdate ON batch.forensic_export_log USING btree (tenant_id, biz_date_from, biz_date_to, requested_at DESC);
CREATE INDEX idx_forensic_export_log_tenant_status ON batch.forensic_export_log USING btree (tenant_id, status, requested_at DESC);
COMMENT ON TABLE batch.forensic_export_log IS 'ADR-022 v0.1 forensic 取证导出元数据 — 一行 = 一次 export 请求';
COMMENT ON COLUMN batch.forensic_export_log.scope IS 'JSONB 数组: ["job_instances","files","retries","approvals","operations","audits"] 等';
COMMENT ON COLUMN batch.forensic_export_log.status IS '取证导出任务状态。';
COMMENT ON COLUMN batch.forensic_export_log.sha256 IS 'export bundle 的 SHA-256 hex; 监管复盘验证完整性';
COMMENT ON COLUMN batch.forensic_export_log.row_counts IS 'JSONB: {"job_instances": 12, "files": 5, "retries": 2, ...} 实际导出行数, 便于核对';
COMMENT ON COLUMN batch.forensic_export_log.retention_until IS 'v0.1 留 NULL; v0.2 接 OSS 后由 retention 策略填 (默认 7 年)';
COMMENT ON COLUMN batch.forensic_export_log.trace_id IS '取证导出链路标识。';

CREATE TABLE batch.import_ingress_ownership (
    scope_id character varying(64) NOT NULL,
    storage_id character varying(64) NOT NULL,
    bucket_name text NOT NULL,
    object_prefix text NOT NULL,
    state character varying(16) DEFAULT 'RETIRED'::character varying NOT NULL,
    updated_by text DEFAULT CURRENT_USER NOT NULL,
    change_reason text,
    created_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    updated_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    CONSTRAINT import_ingress_ownership_pkey PRIMARY KEY (scope_id),
    CONSTRAINT import_ingress_ownership_storage_id_object_prefix_key UNIQUE (storage_id, object_prefix),
    CONSTRAINT import_ingress_ownership_bucket_name_check CHECK ((length(bucket_name) > 0)),
    CONSTRAINT import_ingress_ownership_scope_id_check CHECK (((scope_id)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT import_ingress_ownership_state_check CHECK ((state IN ('ACTIVE', 'RETIRED', 'RELEASED'))),
    CONSTRAINT import_ingress_ownership_storage_id_check CHECK (((storage_id)::text ~ '^[0-9a-f]{64}$'::text))
);
COMMENT ON TABLE batch.import_ingress_ownership IS '入站扫描范围的跨组件权威声明，退休后仍保护，明确释放后才交还普通对象对账。';
COMMENT ON COLUMN batch.import_ingress_ownership.scope_id IS '存储身份与完整扫描前缀的摘要，与扫描协调范围一致。';
COMMENT ON COLUMN batch.import_ingress_ownership.storage_id IS '物理存储、桶和部署命名空间的摘要。';
COMMENT ON COLUMN batch.import_ingress_ownership.bucket_name IS '声明所属对象存储桶。';
COMMENT ON COLUMN batch.import_ingress_ownership.object_prefix IS '完整 scanner 数据前缀；允许空前缀表示整个桶。';
COMMENT ON COLUMN batch.import_ingress_ownership.state IS 'ACTIVE 允许扫描并保护；RETIRED 停止扫描但仍保护；RELEASED 显式归还普通对账。';
COMMENT ON COLUMN batch.import_ingress_ownership.updated_by IS '最近一次声明或状态变更的数据库账号。';
COMMENT ON COLUMN batch.import_ingress_ownership.change_reason IS '最近一次状态变更原因；释放范围时必须提供。';
COMMENT ON COLUMN batch.import_ingress_ownership.created_at IS '首次声明时间。';
COMMENT ON COLUMN batch.import_ingress_ownership.updated_at IS '声明状态最近变化时间。';

CREATE TABLE batch.import_ingress_scan_storage_lease (
    storage_id character varying(64) NOT NULL,
    lease_owner uuid,
    lease_until timestamp with time zone,
    fence bigint DEFAULT 0 NOT NULL,
    updated_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    CONSTRAINT import_ingress_scan_storage_lease_pkey PRIMARY KEY (storage_id),
    CONSTRAINT ck_import_ingress_storage_fence CHECK ((fence >= 0)),
    CONSTRAINT ck_import_ingress_storage_lease CHECK (((lease_owner IS NULL) = (lease_until IS NULL))),
    CONSTRAINT import_ingress_scan_storage_lease_storage_id_check CHECK (((storage_id)::text ~ '^[0-9a-f]{64}$'::text))
);
COMMENT ON TABLE batch.import_ingress_scan_storage_lease IS '同一物理对象存储桶内的扫描租约，协调重叠前缀。';
COMMENT ON COLUMN batch.import_ingress_scan_storage_lease.storage_id IS '物理存储位置、桶和部署命名空间的摘要，不包含凭据或前缀。';
COMMENT ON COLUMN batch.import_ingress_scan_storage_lease.lease_owner IS '当前存储范围扫描执行者标识。';
COMMENT ON COLUMN batch.import_ingress_scan_storage_lease.lease_until IS '存储范围扫描租约的数据库时间截止点。';
COMMENT ON COLUMN batch.import_ingress_scan_storage_lease.fence IS '存储范围扫描租约的单调递增围栏。';
COMMENT ON COLUMN batch.import_ingress_scan_storage_lease.updated_at IS '存储范围扫描租约最近更新时间。';

CREATE TABLE batch.external_event_delivery_alias (
    tenant_id character varying(64) NOT NULL,
    idempotency_key character varying(256) NOT NULL,
    delivery_id bigint NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_external_event_delivery_alias PRIMARY KEY (tenant_id, idempotency_key),
    CONSTRAINT fk_external_event_delivery_alias_delivery FOREIGN KEY (tenant_id, delivery_id) REFERENCES external_event_delivery(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_external_event_delivery_alias_delivery ON batch.external_event_delivery_alias USING btree (tenant_id, delivery_id);
COMMENT ON TABLE batch.external_event_delivery_alias IS '租户范围内用于定位外部事件投递的 HTTP 幂等键。';
COMMENT ON COLUMN batch.external_event_delivery_alias.idempotency_key IS '用于查询事件级投递状态的租户范围 HTTP Idempotency-Key。';

CREATE SEQUENCE batch.file_channel_health_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.file_channel_health (
    id bigint DEFAULT nextval('batch.file_channel_health_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    channel_code character varying(128) NOT NULL,
    channel_type character varying(32) NOT NULL,
    health_status character varying(32) NOT NULL,
    consecutive_failures integer DEFAULT 0 NOT NULL,
    last_probe_at timestamp with time zone,
    last_success_at timestamp with time zone,
    last_failure_at timestamp with time zone,
    next_probe_at timestamp with time zone,
    probe_message character varying(1024),
    probe_evidence character varying(1024),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT file_channel_health_pkey PRIMARY KEY (id),
    CONSTRAINT uk_file_channel_health UNIQUE (tenant_id, channel_code),
    CONSTRAINT ck_file_channel_health_failures CHECK ((consecutive_failures >= 0)),
    CONSTRAINT ck_file_channel_health_status CHECK ((health_status IN ('HEALTHY', 'DEGRADED', 'UNHEALTHY'))),
    CONSTRAINT fk_file_channel_health_config_tenant FOREIGN KEY (tenant_id, channel_code) REFERENCES file_channel_config(tenant_id, channel_code) ON DELETE CASCADE
);
ALTER SEQUENCE batch.file_channel_health_id_seq OWNED BY batch.file_channel_health.id;
CREATE INDEX idx_file_channel_health_next_probe ON batch.file_channel_health USING btree (health_status, next_probe_at);
COMMENT ON TABLE batch.file_channel_health IS '文件通道探活快照；用于投递前健康裁决。';
COMMENT ON COLUMN batch.file_channel_health.channel_type IS '被探测文件通道的协议类型。';
COMMENT ON COLUMN batch.file_channel_health.health_status IS '通道健康状态。';

CREATE SEQUENCE batch.file_audit_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.file_audit_log (
    id bigint DEFAULT nextval('batch.file_audit_log_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    file_id bigint,
    operation_type character varying(64) NOT NULL,
    operation_result character varying(32) NOT NULL,
    operator_type character varying(32) NOT NULL,
    operator_id character varying(128),
    trace_id character varying(128),
    evidence_ref character varying(512),
    detail_summary jsonb,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT file_audit_log_pkey PRIMARY KEY (id),
    CONSTRAINT ck_file_audit_operator_type CHECK ((operator_type IN ('SYSTEM', 'USER', 'API'))),
    CONSTRAINT ck_file_audit_result CHECK ((operation_result IN ('SUCCESS', 'FAILED'))),
    CONSTRAINT file_audit_log_file_id_fkey FOREIGN KEY (file_id) REFERENCES file_record(id) ON DELETE SET NULL
);
ALTER SEQUENCE batch.file_audit_log_id_seq OWNED BY batch.file_audit_log.id;
CREATE INDEX idx_file_audit_operation ON batch.file_audit_log USING btree (tenant_id, operation_type, created_at);
CREATE INDEX idx_file_audit_trace_id ON batch.file_audit_log USING btree (trace_id);
CREATE UNIQUE INDEX uk_file_audit_dispatch_completion_request ON batch.file_audit_log USING btree (tenant_id, file_id, evidence_ref, ((detail_summary ->> 'channelCode'::text))) WHERE (((operation_type)::text = 'DISPATCH_COMPLETE'::text) AND (evidence_ref IS NOT NULL) AND ((detail_summary ->> 'channelCode'::text) IS NOT NULL));
COMMENT ON TABLE batch.file_audit_log IS '文件治理操作审计；记录上传、确认、分发和人工操作。';
COMMENT ON COLUMN batch.file_audit_log.operation_type IS '文件治理操作类型。';
COMMENT ON COLUMN batch.file_audit_log.operator_type IS '执行文件治理操作的主体类型。';
COMMENT ON COLUMN batch.file_audit_log.operator_id IS '文件操作主体标识，例如用户或 Worker。';
COMMENT ON COLUMN batch.file_audit_log.trace_id IS '文件治理操作链路标识。';

CREATE SEQUENCE batch.pipeline_instance_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.pipeline_instance (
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
    CONSTRAINT pipeline_instance_pkey PRIMARY KEY (id),
    CONSTRAINT ck_pipeline_instance_status CHECK ((run_status IN ('CREATED', 'RUNNING', 'SUCCESS', 'FAILED', 'COMPENSATING', 'TERMINATED'))),
    CONSTRAINT ck_pipeline_instance_system_code_present CHECK ((system_pipeline_code IS NOT NULL)),
    CONSTRAINT ck_pipeline_instance_system_version CHECK (((system_pipeline_version IS NOT NULL) AND (system_pipeline_version > 0))),
    CONSTRAINT ck_pipeline_instance_type CHECK ((pipeline_type IN ('IMPORT', 'EXPORT', 'PROCESS', 'DISPATCH'))),
    CONSTRAINT pipeline_instance_file_id_fkey FOREIGN KEY (file_id) REFERENCES file_record(id)
);
ALTER SEQUENCE batch.pipeline_instance_id_seq OWNED BY batch.pipeline_instance.id;
CREATE INDEX idx_pipeline_instance_file_id ON batch.pipeline_instance USING btree (file_id);
CREATE INDEX idx_pipeline_instance_trace_id ON batch.pipeline_instance USING btree (trace_id);
CREATE INDEX idx_pipeline_instance_type_status ON batch.pipeline_instance USING btree (tenant_id, pipeline_type, run_status);
CREATE UNIQUE INDEX uk_pipeline_instance_job_instance ON batch.pipeline_instance USING btree (related_job_instance_id) WHERE (related_job_instance_id IS NOT NULL);
CREATE UNIQUE INDEX uk_pipeline_instance_tenant_id ON batch.pipeline_instance USING btree (tenant_id, id);
COMMENT ON TABLE batch.pipeline_instance IS '一次文件流水线运行实例；关联 file_record 和处理状态。';
COMMENT ON COLUMN batch.pipeline_instance.pipeline_type IS 'Pipeline 运行类型。';
COMMENT ON COLUMN batch.pipeline_instance.run_status IS '流水线实例状态机。';
COMMENT ON COLUMN batch.pipeline_instance.trace_id IS '流水线链路标识。';
COMMENT ON COLUMN batch.pipeline_instance.system_pipeline_code IS '按 Job 类型选定的平台 Pipeline 编码；运行期间不可变。';
COMMENT ON COLUMN batch.pipeline_instance.system_pipeline_version IS '本次运行使用的系统 Pipeline 合同语义版本。';

CREATE TABLE batch.import_ingress_ownership_binding (
    id bigint GENERATED ALWAYS AS IDENTITY,
    scope_id character varying(64) NOT NULL,
    binding_type character varying(16) NOT NULL,
    tenant_id character varying(128) NOT NULL,
    object_prefix text NOT NULL,
    file_group_code character varying(128),
    manifest_key_template text,
    channel_code character varying(128),
    enabled boolean DEFAULT true NOT NULL,
    CONSTRAINT import_ingress_ownership_binding_pkey PRIMARY KEY (id),
    CONSTRAINT ck_ingress_ownership_binding_fields CHECK (((((binding_type)::text = 'MANIFEST'::text) AND (file_group_code IS NOT NULL) AND (manifest_key_template IS NOT NULL) AND (channel_code IS NULL)) OR (((binding_type)::text = 'CHANNEL'::text) AND (channel_code IS NOT NULL) AND (file_group_code IS NULL) AND (manifest_key_template IS NULL)))),
    CONSTRAINT import_ingress_ownership_binding_binding_type_check CHECK ((binding_type IN ('MANIFEST', 'CHANNEL'))),
    CONSTRAINT import_ingress_ownership_binding_object_prefix_check CHECK (((length(object_prefix) > 0) AND ("right"(object_prefix, 1) = '/'::text))),
    CONSTRAINT import_ingress_ownership_binding_tenant_id_check CHECK ((length((tenant_id)::text) > 0)),
    CONSTRAINT import_ingress_ownership_binding_scope_id_fkey FOREIGN KEY (scope_id) REFERENCES import_ingress_ownership(scope_id)
);
CREATE INDEX idx_import_ingress_ownership_binding_scope ON batch.import_ingress_ownership_binding USING btree (scope_id);
CREATE UNIQUE INDEX uk_import_ingress_ownership_binding_enabled ON batch.import_ingress_ownership_binding USING btree (scope_id, binding_type, tenant_id, object_prefix) WHERE enabled;
COMMENT ON TABLE batch.import_ingress_ownership_binding IS '入口范围下按租户和目录声明的清单或渠道绑定。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.id IS '绑定版本主键；停用后保留历史声明。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.scope_id IS '所属扫描范围。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.binding_type IS 'MANIFEST 为权威清单绑定，CHANNEL 为可信渠道绑定。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.tenant_id IS '绑定所属租户。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.object_prefix IS '租户数据目录，匹配时采用最长前缀。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.file_group_code IS '清单绑定的文件组编码。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.manifest_key_template IS '包含单个业务日占位符的权威清单完整对象键模板。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.channel_code IS '可信文件到达渠道编码。';
COMMENT ON COLUMN batch.import_ingress_ownership_binding.enabled IS '是否供扫描器使用；停用的历史清单仍受归属保护。';

CREATE TABLE batch.import_ingress_scan_state (
    scope_id character varying(64) NOT NULL,
    storage_id character varying(64) NOT NULL,
    bucket_name text NOT NULL,
    object_prefix text NOT NULL,
    config_digest character varying(64),
    phase character varying(16) DEFAULT 'DISCOVER'::character varying NOT NULL,
    cycle bigint DEFAULT 1 NOT NULL,
    list_marker text,
    after_object_id bigint DEFAULT 0 NOT NULL,
    window_id bigint DEFAULT 0 NOT NULL,
    revisit_marker text,
    revisit_budget bigint DEFAULT 1 NOT NULL,
    revisit_remaining bigint DEFAULT 1 NOT NULL,
    next_lane character varying(8) DEFAULT 'FORWARD'::character varying NOT NULL,
    cleanup_required boolean DEFAULT false NOT NULL,
    apply_after_id bigint DEFAULT 0 NOT NULL,
    apply_upper_id bigint DEFAULT 0 NOT NULL,
    fence bigint DEFAULT 0 NOT NULL,
    lease_owner uuid,
    lease_until timestamp with time zone,
    waiting_since timestamp with time zone,
    waiting_until timestamp with time zone,
    updated_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    CONSTRAINT import_ingress_scan_state_pkey PRIMARY KEY (scope_id),
    CONSTRAINT ck_import_ingress_apply_cursor CHECK (((apply_upper_id >= 0) AND (apply_after_id <= apply_upper_id))),
    CONSTRAINT ck_import_ingress_revisit_budget CHECK (((revisit_remaining > 0) AND (revisit_remaining <= revisit_budget))),
    CONSTRAINT ck_import_ingress_scan_config CHECK (((config_digest IS NOT NULL) OR (phase IN ('DISCOVER', 'MAINTENANCE')))),
    CONSTRAINT ck_import_ingress_scan_counters CHECK (((cycle > 0) AND (after_object_id >= 0) AND (fence >= 0))),
    CONSTRAINT ck_import_ingress_scan_lease CHECK (((lease_owner IS NULL) = (lease_until IS NULL))),
    CONSTRAINT ck_import_ingress_scan_phase CHECK ((phase IN ('DISCOVER', 'INDEX', 'APPLY', 'CLEAN', 'MAINTENANCE'))),
    CONSTRAINT ck_import_ingress_scan_wait CHECK (((waiting_since IS NULL) = (waiting_until IS NULL))),
    CONSTRAINT import_ingress_scan_state_apply_after_id_check CHECK ((apply_after_id >= 0)),
    CONSTRAINT import_ingress_scan_state_config_digest_check CHECK (((config_digest)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT import_ingress_scan_state_next_lane_check CHECK ((next_lane IN ('FORWARD', 'REVISIT'))),
    CONSTRAINT import_ingress_scan_state_revisit_budget_check CHECK ((revisit_budget > 0)),
    CONSTRAINT import_ingress_scan_state_scope_id_check CHECK (((scope_id)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT import_ingress_scan_state_window_id_check CHECK ((window_id >= 0)),
    CONSTRAINT import_ingress_scan_state_storage_id_fkey FOREIGN KEY (storage_id) REFERENCES import_ingress_scan_storage_lease(storage_id)
);
CREATE INDEX idx_import_ingress_scan_waiting ON batch.import_ingress_scan_state USING btree (storage_id, waiting_since, scope_id) WHERE (waiting_since IS NOT NULL);
COMMENT ON TABLE batch.import_ingress_scan_state IS '导入入口按存储范围维护的分页周期、租约及围栏状态。';
COMMENT ON COLUMN batch.import_ingress_scan_state.scope_id IS '物理存储范围与扫描前缀组成的摘要，不包含凭据。';
COMMENT ON COLUMN batch.import_ingress_scan_state.storage_id IS '所属物理存储桶的扫描租约标识。';
COMMENT ON COLUMN batch.import_ingress_scan_state.bucket_name IS '扫描目标对象存储桶。';
COMMENT ON COLUMN batch.import_ingress_scan_state.object_prefix IS '扫描目标前缀，可能包含业务路径。';
COMMENT ON COLUMN batch.import_ingress_scan_state.config_digest IS '扫描语义配置的规范化摘要；维护切换后首次扫描重新绑定。';
COMMENT ON COLUMN batch.import_ingress_scan_state.phase IS '当前扫描周期阶段。';
COMMENT ON COLUMN batch.import_ingress_scan_state.cycle IS '当前完整扫描周期编号。';
COMMENT ON COLUMN batch.import_ingress_scan_state.list_marker IS '当前枚举阶段的对象存储续页标记。';
COMMENT ON COLUMN batch.import_ingress_scan_state.after_object_id IS '当前处理阶段已完成的对象记录游标。';
COMMENT ON COLUMN batch.import_ingress_scan_state.window_id IS '当前有界发现窗口编号。';
COMMENT ON COLUMN batch.import_ingress_scan_state.revisit_marker IS '从前缀起点回扫时的对象存储续页标记。';
COMMENT ON COLUMN batch.import_ingress_scan_state.revisit_budget IS '当前回扫轮次允许的最大页数。';
COMMENT ON COLUMN batch.import_ingress_scan_state.revisit_remaining IS '当前回扫轮次剩余的页数。';
COMMENT ON COLUMN batch.import_ingress_scan_state.next_lane IS '下一次发现使用前向扫描还是回扫。';
COMMENT ON COLUMN batch.import_ingress_scan_state.cleanup_required IS '是否有已完整枚举周期需要清理旧快照。';
COMMENT ON COLUMN batch.import_ingress_scan_state.apply_after_id IS '当前成员处理轮次已完成的记录游标。';
COMMENT ON COLUMN batch.import_ingress_scan_state.apply_upper_id IS '当前成员处理轮次开始时确定的记录上界。';
COMMENT ON COLUMN batch.import_ingress_scan_state.fence IS '扫描租约的单调递增围栏。';
COMMENT ON COLUMN batch.import_ingress_scan_state.lease_owner IS '当前扫描执行者标识。';
COMMENT ON COLUMN batch.import_ingress_scan_state.lease_until IS '当前扫描租约的数据库时间截止点。';
COMMENT ON COLUMN batch.import_ingress_scan_state.waiting_since IS '扫描范围进入共享存储等待队列的时间。';
COMMENT ON COLUMN batch.import_ingress_scan_state.waiting_until IS '等待请求失活的数据库时间截止点。';
COMMENT ON COLUMN batch.import_ingress_scan_state.updated_at IS '扫描状态最近更新时间。';

CREATE SEQUENCE batch.file_dispatch_record_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.file_dispatch_record (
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
    CONSTRAINT file_dispatch_record_pkey PRIMARY KEY (id),
    CONSTRAINT ck_file_dispatch_attempt CHECK ((dispatch_attempt > 0)),
    CONSTRAINT ck_file_dispatch_receipt_status CHECK ((receipt_status IN ('NONE', 'PENDING', 'SUCCESS', 'FAILED'))),
    CONSTRAINT ck_file_dispatch_status CHECK ((dispatch_status IN ('CREATED', 'SENT', 'ACKED', 'FAILED', 'COMPENSATED'))),
    CONSTRAINT file_dispatch_record_file_id_fkey FOREIGN KEY (file_id) REFERENCES file_record(id) ON DELETE CASCADE,
    CONSTRAINT file_dispatch_record_pipeline_instance_id_fkey FOREIGN KEY (pipeline_instance_id) REFERENCES pipeline_instance(id)
);
ALTER SEQUENCE batch.file_dispatch_record_id_seq OWNED BY batch.file_dispatch_record.id;
CREATE INDEX idx_file_dispatch_external_request ON batch.file_dispatch_record USING btree (external_request_id);
CREATE INDEX idx_file_dispatch_record_receipt_poll_due ON batch.file_dispatch_record USING btree (receipt_poll_due_at NULLS FIRST, dispatched_at, tenant_id, file_id, channel_code) WHERE (((dispatch_status)::text = 'SENT'::text) AND ((receipt_status)::text = 'PENDING'::text));
CREATE INDEX idx_file_dispatch_status ON batch.file_dispatch_record USING btree (tenant_id, dispatch_status, dispatched_at);
CREATE UNIQUE INDEX uq_file_dispatch_record_tenant_file_channel ON batch.file_dispatch_record USING btree (tenant_id, file_id, channel_code);
COMMENT ON TABLE batch.file_dispatch_record IS '文件分发尝试和回执记录；与下游通道交互的审计依据。';
COMMENT ON COLUMN batch.file_dispatch_record.dispatch_target IS '本次分发的最终目标引用。';
COMMENT ON COLUMN batch.file_dispatch_record.dispatch_status IS '分发状态机。';
COMMENT ON COLUMN batch.file_dispatch_record.receipt_status IS '下游回执状态。';
COMMENT ON COLUMN batch.file_dispatch_record.external_request_id IS '下游系统返回的请求或受理标识。';
COMMENT ON COLUMN batch.file_dispatch_record.error_code IS '分发标准化错误码。';
COMMENT ON COLUMN batch.file_dispatch_record.error_message IS '分发错误摘要。';
COMMENT ON COLUMN batch.file_dispatch_record.error_key IS '同 pipeline_step_run.error_key';
COMMENT ON COLUMN batch.file_dispatch_record.error_args IS '同 pipeline_step_run.error_args';
COMMENT ON COLUMN batch.file_dispatch_record.receipt_poll_due_at IS '回执下次可查询时间；NULL 表示立即可查（历史待查行兼容）';
COMMENT ON COLUMN batch.file_dispatch_record.receipt_poll_attempt IS '回执查询累计次数，用于有上限的指数退避';
COMMENT ON COLUMN batch.file_dispatch_record.receipt_poll_claim_token IS '回执查询领取标识；迟到回执按该标识做 CAS，旧领取不能回写';
COMMENT ON COLUMN batch.file_dispatch_record.receipt_poll_claim_until IS '回执查询领取到期时间；进程退出后到期即可被其他副本重新领取';

CREATE SEQUENCE batch.pipeline_progress_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.pipeline_progress (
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
    CONSTRAINT pipeline_progress_pkey PRIMARY KEY (id),
    CONSTRAINT uk_pipeline_progress_tenant_instance_stage UNIQUE (tenant_id, pipeline_instance_id, stage),
    CONSTRAINT ck_pipeline_progress_processed_count CHECK ((processed_count >= 0)),
    CONSTRAINT ck_pipeline_progress_stage CHECK ((stage IN ('LOAD', 'GENERATE'))),
    CONSTRAINT fk_pipeline_progress_tenant_pipeline FOREIGN KEY (tenant_id, pipeline_instance_id) REFERENCES pipeline_instance(tenant_id, id) ON DELETE RESTRICT
);
ALTER SEQUENCE batch.pipeline_progress_id_seq OWNED BY batch.pipeline_progress.id;
CREATE INDEX idx_pipeline_progress_completed_at ON batch.pipeline_progress USING btree (completed_at) WHERE (completed = true);
CREATE INDEX idx_pipeline_progress_tenant_instance ON batch.pipeline_progress USING btree (tenant_id, pipeline_instance_id);
COMMENT ON TABLE batch.pipeline_progress IS 'ADR-038 平台 worker 续跑位点:Import LOAD / Export GENERATE 阶段内进度持久化';
COMMENT ON COLUMN batch.pipeline_progress.pipeline_instance_id IS '关联 batch.pipeline_instance.id;一次 pipeline 实例同 stage 只有一行';
COMMENT ON COLUMN batch.pipeline_progress.stage IS 'LOAD(Import) / GENERATE(Export);Atomic / Dispatch / Process 不在此续跑';
COMMENT ON COLUMN batch.pipeline_progress.position_marker IS 'Import=已处理到的行号(字符串化);Export=plugin 的 nextCursor 序列化';
COMMENT ON COLUMN batch.pipeline_progress.processed_count IS '已成功处理记录数(chunk/page 业务写 commit 后随 position_marker 一并 advance;Import 跨库故为补偿式一致,非同事务)';
COMMENT ON COLUMN batch.pipeline_progress.completed IS 'true 表示该 stage 在本 pipeline 实例已整体完成(幂等跳过)';

CREATE SEQUENCE batch.pipeline_step_run_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.pipeline_step_run (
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
    CONSTRAINT pipeline_step_run_pkey PRIMARY KEY (id),
    CONSTRAINT uk_pipeline_step_run UNIQUE (pipeline_instance_id, step_code, run_seq),
    CONSTRAINT ck_pipeline_step_run_duration CHECK ((duration_ms >= 0)),
    CONSTRAINT ck_pipeline_step_run_retry_count CHECK ((retry_count >= 0)),
    CONSTRAINT ck_pipeline_step_run_status CHECK ((step_status IN ('PENDING', 'RUNNING', 'SUCCESS', 'FAILED', 'RETRYING', 'SKIPPED'))),
    CONSTRAINT pipeline_step_run_pipeline_instance_id_fkey FOREIGN KEY (pipeline_instance_id) REFERENCES pipeline_instance(id)
);
ALTER SEQUENCE batch.pipeline_step_run_id_seq OWNED BY batch.pipeline_step_run.id;
CREATE INDEX idx_pipeline_step_run_status_started ON batch.pipeline_step_run USING btree (step_status, started_at);
COMMENT ON TABLE batch.pipeline_step_run IS '流水线步骤运行明细；用于进度、重试和错误诊断。';
COMMENT ON COLUMN batch.pipeline_step_run.step_status IS '步骤运行状态机。';
COMMENT ON COLUMN batch.pipeline_step_run.input_summary IS '步骤输入摘要 JSON。';
COMMENT ON COLUMN batch.pipeline_step_run.output_summary IS '步骤输出摘要 JSON。';
COMMENT ON COLUMN batch.pipeline_step_run.error_code IS '步骤标准化错误码。';
COMMENT ON COLUMN batch.pipeline_step_run.error_message IS '步骤错误摘要。';
COMMENT ON COLUMN batch.pipeline_step_run.retry_count IS 'Pipeline 步骤当前重试次数。';
COMMENT ON COLUMN batch.pipeline_step_run.error_key IS 'i18n message key;读路径按当前 Locale 渲染替代 error_message';
COMMENT ON COLUMN batch.pipeline_step_run.error_args IS 'i18n key 的占位符参数 JSON 数组';

CREATE TABLE batch.import_ingress_scan_object (
    id bigint GENERATED ALWAYS AS IDENTITY,
    scope_id character varying(64) NOT NULL,
    object_digest character varying(64) NOT NULL,
    object_key text NOT NULL,
    size_bytes bigint NOT NULL,
    etag text,
    last_modified timestamp with time zone,
    first_observed_at timestamp with time zone NOT NULL,
    seen_cycle bigint NOT NULL,
    seen_window bigint DEFAULT 0 NOT NULL,
    is_manifest boolean NOT NULL,
    manifest_wait_reason character varying(32),
    CONSTRAINT import_ingress_scan_object_pkey PRIMARY KEY (id),
    CONSTRAINT uk_import_ingress_scan_object UNIQUE (scope_id, object_digest),
    CONSTRAINT ck_import_ingress_scan_object_values CHECK (((size_bytes >= 0) AND (seen_cycle > 0))),
    CONSTRAINT import_ingress_scan_object_object_digest_check CHECK (((object_digest)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT import_ingress_scan_object_seen_window_check CHECK ((seen_window >= 0)),
    CONSTRAINT import_ingress_scan_object_scope_id_fkey FOREIGN KEY (scope_id) REFERENCES import_ingress_scan_state(scope_id)
);
CREATE INDEX idx_import_ingress_scan_manifest_window ON batch.import_ingress_scan_object USING btree (scope_id, seen_window, id) WHERE is_manifest;
CREATE INDEX idx_import_ingress_scan_object_cycle ON batch.import_ingress_scan_object USING btree (scope_id, seen_cycle, id);
CREATE INDEX idx_import_ingress_scan_object_scope_id ON batch.import_ingress_scan_object USING btree (scope_id, id);
COMMENT ON TABLE batch.import_ingress_scan_object IS '导入入口扫描到的对象快照和稳定批次清单索引。';
COMMENT ON COLUMN batch.import_ingress_scan_object.id IS '扫描记录标识，供阶段内有序分页。';
COMMENT ON COLUMN batch.import_ingress_scan_object.scope_id IS '所属扫描存储范围摘要。';
COMMENT ON COLUMN batch.import_ingress_scan_object.object_digest IS '对象键摘要；写入时仍需核对原始对象键防止摘要冲突。';
COMMENT ON COLUMN batch.import_ingress_scan_object.object_key IS '对象存储键，可能包含租户与业务路径。';
COMMENT ON COLUMN batch.import_ingress_scan_object.size_bytes IS '最近一次观察到的对象字节数。';
COMMENT ON COLUMN batch.import_ingress_scan_object.etag IS '最近一次观察到的对象版本标识。';
COMMENT ON COLUMN batch.import_ingress_scan_object.last_modified IS '最近一次观察到的对象修改时间。';
COMMENT ON COLUMN batch.import_ingress_scan_object.first_observed_at IS '当前对象快照首次观察时间，供稳定窗口判断。';
COMMENT ON COLUMN batch.import_ingress_scan_object.seen_cycle IS '最近一次枚举时所属的完整扫描周期。';
COMMENT ON COLUMN batch.import_ingress_scan_object.seen_window IS '最近一次枚举时所属的有界发现窗口。';
COMMENT ON COLUMN batch.import_ingress_scan_object.is_manifest IS '对象键是否属于批次清单协议。';
COMMENT ON COLUMN batch.import_ingress_scan_object.manifest_wait_reason IS '成员等待权威清单的最近原因，用于原因变化时记录告警。';
