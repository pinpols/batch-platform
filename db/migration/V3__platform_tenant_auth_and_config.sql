-- =========================================================
-- V3 - 租户管理、控制台身份认证/RBAC、系统参数、配置发布与同步、资源队列与分片目录
-- 说明：包含租户、账号/Passkey/TOTP/可信设备/OIDC、API Key、密钥版本、配额队列、分片与配置发布审批表。
-- 范围：共 29 张基表（由 V1–V406 全量结构基线等价收口，后续变更请递增 V13+）
-- =========================================================

CREATE SEQUENCE batch.api_key_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.api_key (
    id bigint DEFAULT nextval('batch.api_key_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    key_name character varying(128) NOT NULL,
    key_prefix character varying(8) NOT NULL,
    key_hash character varying(256) NOT NULL,
    scopes character varying(512) DEFAULT '*'::character varying NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    expires_at timestamp with time zone,
    last_used_at timestamp with time zone,
    created_by character varying(64),
    revoked_by character varying(64),
    revoked_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    salt character varying(64),
    key_hash_algo character varying(16) DEFAULT 'sha256'::character varying NOT NULL,
    CONSTRAINT api_key_pkey PRIMARY KEY (id),
    CONSTRAINT uk_api_key_hash UNIQUE (key_hash),
    CONSTRAINT uk_api_key_tenant_name UNIQUE (tenant_id, key_name)
);
ALTER SEQUENCE batch.api_key_id_seq OWNED BY batch.api_key.id;
CREATE INDEX idx_api_key_prefix ON batch.api_key USING btree (key_prefix);
CREATE INDEX idx_api_key_tenant ON batch.api_key USING btree (tenant_id, enabled);
COMMENT ON TABLE batch.api_key IS '内部或外部 API Key 元数据；仅保存哈希、盐和作用域。';
COMMENT ON COLUMN batch.api_key.key_prefix IS '仅用于识别的 Key 前缀，不可用于认证。';
COMMENT ON COLUMN batch.api_key.key_hash IS '不可逆 API Key 哈希。';
COMMENT ON COLUMN batch.api_key.scopes IS 'API Key 授权作用域集合。';
COMMENT ON COLUMN batch.api_key.salt IS '派生 Key 哈希的随机盐；遗留 sha256 行可为空。';
COMMENT ON COLUMN batch.api_key.key_hash_algo IS 'Key 哈希算法版本。';

CREATE SEQUENCE batch.batch_runtime_default_parameter_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.batch_runtime_default_parameter (
    id bigint DEFAULT nextval('batch.batch_runtime_default_parameter_id_seq'::regclass) NOT NULL,
    module character varying(64) NOT NULL,
    parameter_key character varying(128) NOT NULL,
    default_value character varying(512) NOT NULL,
    value_type character varying(16) NOT NULL,
    unit character varying(32),
    yaml_path character varying(512) NOT NULL,
    env_var character varying(256),
    description text,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT batch_runtime_default_parameter_pkey PRIMARY KEY (id),
    CONSTRAINT uk_batch_runtime_default_parameter UNIQUE (module, parameter_key),
    CONSTRAINT ck_batch_runtime_default_value_type CHECK ((value_type IN ('INTEGER', 'BOOLEAN', 'STRING', 'MILLIS', 'SECONDS')))
);
ALTER SEQUENCE batch.batch_runtime_default_parameter_id_seq OWNED BY batch.batch_runtime_default_parameter.id;
COMMENT ON TABLE batch.batch_runtime_default_parameter IS '运行时默认调优参数目录；需与 docs/architecture/runtime-default-parameters.md 保持一致。';
COMMENT ON COLUMN batch.batch_runtime_default_parameter.value_type IS '运行时默认参数的数据类型。';

CREATE TABLE batch.business_shard_catalog (
    placement_key character varying(64) NOT NULL,
    host character varying(255) NOT NULL,
    port integer DEFAULT 5432 NOT NULL,
    db_name character varying(64) DEFAULT 'batch_business'::character varying NOT NULL,
    secret_ref character varying(128),
    pool_max_size integer,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(512),
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_by character varying(128),
    CONSTRAINT business_shard_catalog_pkey PRIMARY KEY (placement_key)
);
COMMENT ON TABLE batch.business_shard_catalog IS 'P2 tenant-routing biz 分片目录:placement key→位置(host/port/db)+状态;只存位置不存账密(secret_ref 仅引用名)。';
COMMENT ON COLUMN batch.business_shard_catalog.secret_ref IS '凭据引用名(secrets/vault 里的 key,如 placement_key);本表不存任何账密明文。';
COMMENT ON COLUMN batch.business_shard_catalog.pool_max_size IS '建议每片连接池上限(供运维参考 / 与 routing.shardMaximumPoolSize 对齐);worker 实际池由其配置构建。';
COMMENT ON COLUMN batch.business_shard_catalog.enabled IS '是否可作为 placement 指派目标;false 的片不进 placement key 白名单(但存量指派不受影响)。';

CREATE TABLE batch.business_tenant_placement (
    tenant_id character varying(64) NOT NULL,
    placement_key character varying(64) NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_by character varying(128),
    CONSTRAINT business_tenant_placement_pkey PRIMARY KEY (tenant_id)
);
COMMENT ON TABLE batch.business_tenant_placement IS 'P2 tenant-routing 租户→biz 分片(placement key)显式映射;表命中优先于 hash 默认;只存 key 不存账密。';
COMMENT ON COLUMN batch.business_tenant_placement.placement_key IS 'biz 分片 key(如 shard-0 / silo-big),与 routing.shards 的 key + resolver 输出对应。';
COMMENT ON COLUMN batch.business_tenant_placement.updated_by IS '最后维护者(运维/租户管理流程标识),便于审计迁片操作。';

CREATE TABLE batch.config_batch_operation (
    audit_tenant_id character varying(64) NOT NULL,
    operation_id character varying(36) NOT NULL,
    request_identity_hash character varying(64) NOT NULL,
    operation_kind character varying(32) NOT NULL,
    targets_json jsonb NOT NULL,
    response_metadata_json jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT config_batch_operation_pkey PRIMARY KEY (audit_tenant_id, operation_id),
    CONSTRAINT uk_config_batch_operation_request UNIQUE (request_identity_hash),
    CONSTRAINT ck_config_batch_operation_metadata CHECK ((jsonb_typeof(response_metadata_json) = 'object'::text)),
    CONSTRAINT ck_config_batch_operation_targets CHECK ((jsonb_typeof(targets_json) = 'array'::text))
);
COMMENT ON TABLE batch.config_batch_operation IS '配置批量操作的原始请求身份和目标顺序；用于核对原操作，不能根据当前配置重新推导结果。';
COMMENT ON COLUMN batch.config_batch_operation.audit_tenant_id IS '拥有本次操作记录的审计租户，也是记录的行级隔离边界。';
COMMENT ON COLUMN batch.config_batch_operation.operation_id IS '原批量操作标识。';
COMMENT ON COLUMN batch.config_batch_operation.request_identity_hash IS '由原请求租户头、方法、路径和幂等键组成的身份摘要。';
COMMENT ON COLUMN batch.config_batch_operation.operation_kind IS '操作类型，用于区分租户复制及作业包入口。';
COMMENT ON COLUMN batch.config_batch_operation.targets_json IS '原请求目标列表，保留顺序和重复目标。';
COMMENT ON COLUMN batch.config_batch_operation.response_metadata_json IS '重建响应所需的非敏感元数据。';
COMMENT ON COLUMN batch.config_batch_operation.created_at IS '操作登记时间。';

CREATE SEQUENCE batch.config_cache_invalidation_outbox_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.config_cache_invalidation_outbox (
    id bigint DEFAULT nextval('batch.config_cache_invalidation_outbox_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    config_type character varying(40) NOT NULL,
    config_code character varying(128) NOT NULL,
    created_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    claim_token uuid,
    claim_until timestamp with time zone,
    attempts integer DEFAULT 0 NOT NULL,
    CONSTRAINT config_cache_invalidation_outbox_pkey PRIMARY KEY (id),
    CONSTRAINT ck_config_cache_invalidation_attempts CHECK ((attempts >= 0)),
    CONSTRAINT ck_config_cache_invalidation_claim CHECK (((claim_token IS NULL) = (claim_until IS NULL)))
);
ALTER SEQUENCE batch.config_cache_invalidation_outbox_id_seq OWNED BY batch.config_cache_invalidation_outbox.id;
CREATE INDEX idx_config_cache_invalidation_due ON batch.config_cache_invalidation_outbox USING btree (next_attempt_at, id);
COMMENT ON TABLE batch.config_cache_invalidation_outbox IS '已提交配置的缓存失效意图；完成投递后删除。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.id IS '待投递记录标识，不代表事务提交顺序。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.tenant_id IS '失效范围所属租户。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.config_type IS '缓存配置类型。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.config_code IS '配置编码，星号表示该租户类型的全部编码。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.created_at IS '失效意图产生时间。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.next_attempt_at IS '允许下一次领取的时间。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.claim_token IS '当前领取令牌，用于防止过期领取者确认新任务。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.claim_until IS '领取租约截止时间。';
COMMENT ON COLUMN batch.config_cache_invalidation_outbox.attempts IS '已领取次数。';

CREATE SEQUENCE batch.config_change_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.config_change_log (
    id bigint DEFAULT nextval('batch.config_change_log_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    config_type character varying(32) NOT NULL,
    config_key character varying(128) NOT NULL,
    version_no integer NOT NULL,
    change_action character varying(32) NOT NULL,
    change_result character varying(32) NOT NULL,
    operator_type character varying(32) DEFAULT 'API'::character varying NOT NULL,
    operator_id character varying(64),
    trace_id character varying(128),
    change_summary jsonb,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT config_change_log_pkey PRIMARY KEY (id),
    CONSTRAINT ck_config_change_log_action CHECK ((change_action IN ('CREATE', 'PUBLISH', 'GRAY', 'ROLLBACK', 'ROTATE', 'SUBMIT_APPROVAL', 'APPROVE', 'REJECT', 'REVOKE'))),
    CONSTRAINT ck_config_change_log_result CHECK ((change_result IN ('SUCCESS', 'FAILED')))
);
ALTER SEQUENCE batch.config_change_log_id_seq OWNED BY batch.config_change_log.id;
CREATE INDEX idx_config_change_log_tenant_action ON batch.config_change_log USING btree (tenant_id, change_action, created_at DESC);
COMMENT ON TABLE batch.config_change_log IS '配置变更审计日志。';
COMMENT ON COLUMN batch.config_change_log.config_type IS '变更配置对象类型。';
COMMENT ON COLUMN batch.config_change_log.version_no IS '被变更配置的乐观锁版本。';
COMMENT ON COLUMN batch.config_change_log.change_result IS '配置变更结果。';
COMMENT ON COLUMN batch.config_change_log.operator_type IS '发起变更的操作者类型。';
COMMENT ON COLUMN batch.config_change_log.trace_id IS '变更链路标识。';

CREATE SEQUENCE batch.config_release_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.config_release (
    id bigint DEFAULT nextval('batch.config_release_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    config_type character varying(32) NOT NULL,
    config_key character varying(128) NOT NULL,
    config_name character varying(256) NOT NULL,
    config_status character varying(32) DEFAULT 'DRAFT'::character varying NOT NULL,
    version_no integer DEFAULT 1 NOT NULL,
    gray_scope jsonb,
    config_payload jsonb,
    effective_from_at timestamp with time zone,
    effective_to_at timestamp with time zone,
    published_at timestamp with time zone,
    rolled_back_at timestamp with time zone,
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT config_release_pkey PRIMARY KEY (id),
    CONSTRAINT uk_config_release_tenant_type_key_version UNIQUE (tenant_id, config_type, config_key, version_no),
    CONSTRAINT ck_config_release_status CHECK ((config_status IN ('DRAFT', 'PENDING_APPROVAL', 'PUBLISHED', 'GRAY', 'ROLLED_BACK'))),
    CONSTRAINT ck_config_release_version CHECK ((version_no > 0))
);
ALTER SEQUENCE batch.config_release_id_seq OWNED BY batch.config_release.id;
CREATE INDEX idx_config_release_tenant_status ON batch.config_release USING btree (tenant_id, config_status, created_at DESC);
CREATE UNIQUE INDEX uq_config_release_tenant_id_id ON batch.config_release USING btree (tenant_id, id);
COMMENT ON TABLE batch.config_release IS '可发布配置版本；支持灰度范围和审批流。';
COMMENT ON COLUMN batch.config_release.config_type IS '发布配置对象类型。';
COMMENT ON COLUMN batch.config_release.config_status IS '配置发布状态机。';
COMMENT ON COLUMN batch.config_release.version_no IS '发布配置版本号。';
COMMENT ON COLUMN batch.config_release.gray_scope IS '灰度发布范围。';
COMMENT ON COLUMN batch.config_release.config_payload IS '待发布配置快照 JSON。';

CREATE SEQUENCE batch.config_sync_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.config_sync_log (
    id bigint DEFAULT nextval('batch.config_sync_log_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    sync_direction character varying(16) NOT NULL,
    source_env character varying(64) NOT NULL,
    target_env character varying(64) NOT NULL,
    config_types character varying(256) NOT NULL,
    total_items integer DEFAULT 0 NOT NULL,
    success_items integer DEFAULT 0 NOT NULL,
    failed_items integer DEFAULT 0 NOT NULL,
    skipped_items integer DEFAULT 0 NOT NULL,
    sync_status character varying(32) DEFAULT 'RUNNING'::character varying NOT NULL,
    detail_json jsonb,
    operator_id character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT config_sync_log_pkey PRIMARY KEY (id),
    CONSTRAINT ck_config_sync_direction CHECK ((sync_direction IN ('EXPORT', 'IMPORT'))),
    CONSTRAINT ck_config_sync_status CHECK ((sync_status IN ('RUNNING', 'SUCCESS', 'PARTIAL_FAILED', 'FAILED')))
);
ALTER SEQUENCE batch.config_sync_log_id_seq OWNED BY batch.config_sync_log.id;
CREATE INDEX idx_config_sync_log_tenant ON batch.config_sync_log USING btree (tenant_id, created_at DESC);
CREATE UNIQUE INDEX uk_config_sync_import_request ON batch.config_sync_log USING btree (tenant_id, ((detail_json ->> 'requestKeyHash'::text))) WHERE (((sync_direction)::text = 'IMPORT'::text) AND (detail_json ? 'requestKeyHash'::text));
CREATE UNIQUE INDEX uk_config_sync_log_tenant_id ON batch.config_sync_log USING btree (tenant_id, id);
COMMENT ON TABLE batch.config_sync_log IS '跨环境配置同步执行记录。';
COMMENT ON COLUMN batch.config_sync_log.config_types IS '本次同步的配置类型集合。';
COMMENT ON COLUMN batch.config_sync_log.sync_status IS '配置同步状态。';
COMMENT ON COLUMN batch.config_sync_log.detail_json IS '配置同步结果详情 JSON。';

CREATE SEQUENCE batch.console_user_account_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.console_user_account (
    id bigint DEFAULT nextval('batch.console_user_account_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    username character varying(128) NOT NULL,
    display_name character varying(256),
    password_hash character varying(512) NOT NULL,
    authorities_csv character varying(512) NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    must_change_password boolean DEFAULT false NOT NULL,
    CONSTRAINT console_user_account_pkey PRIMARY KEY (id),
    CONSTRAINT uk_console_user_account_username UNIQUE (username),
    CONSTRAINT ck_console_user_account_four_roles CHECK (((authorities_csv)::text ~ '^(ROLE_ADMIN|ROLE_AUDITOR|ROLE_TENANT_ADMIN|ROLE_TENANT_USER)(\s*,\s*(ROLE_ADMIN|ROLE_AUDITOR|ROLE_TENANT_ADMIN|ROLE_TENANT_USER))*$'::text))
);
ALTER SEQUENCE batch.console_user_account_id_seq OWNED BY batch.console_user_account.id;
CREATE UNIQUE INDEX uk_console_user_account_tenant_id_id ON batch.console_user_account USING btree (tenant_id, id);
CREATE UNIQUE INDEX uk_console_user_account_username_ci ON batch.console_user_account USING btree (lower((username)::text));
COMMENT ON TABLE batch.console_user_account IS 'Console 用户账号和认证状态。';
COMMENT ON COLUMN batch.console_user_account.password_hash IS '不可逆口令哈希，禁止保存明文。';

CREATE TABLE batch.console_user_batch_operation (
    operation_id uuid NOT NULL,
    request_id uuid NOT NULL,
    actor_username character varying(128) NOT NULL,
    source_digest character varying(64) NOT NULL,
    account_count integer NOT NULL,
    tenant_ids text NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT console_user_batch_operation_pkey PRIMARY KEY (operation_id),
    CONSTRAINT uk_console_user_batch_actor_request UNIQUE (actor_username, request_id),
    CONSTRAINT console_user_batch_operation_account_count_check CHECK (((account_count >= 1) AND (account_count <= 500)))
);
CREATE INDEX idx_console_user_batch_actor_created ON batch.console_user_batch_operation USING btree (actor_username, created_at DESC);
COMMENT ON TABLE batch.console_user_batch_operation IS '控制台批量开户操作记录；不保存初始密码明文';

CREATE SEQUENCE batch.quota_runtime_state_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.quota_runtime_state (
    id bigint DEFAULT nextval('batch.quota_runtime_state_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    quota_scope character varying(64) NOT NULL,
    owner_code character varying(128) NOT NULL,
    quota_reset_policy character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    window_started_at timestamp with time zone,
    window_expires_at timestamp with time zone,
    peak_borrowed_count integer DEFAULT 0 NOT NULL,
    last_reset_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    CONSTRAINT quota_runtime_state_pkey PRIMARY KEY (id),
    CONSTRAINT uk_quota_runtime_state UNIQUE (tenant_id, quota_scope, owner_code),
    CONSTRAINT ck_quota_runtime_state_peak CHECK ((peak_borrowed_count >= 0)),
    CONSTRAINT ck_quota_runtime_state_policy CHECK ((quota_reset_policy IN ('NONE', 'CALENDAR_DAY', 'SLIDING_WINDOW')))
)
WITH (fillfactor = 80);
ALTER SEQUENCE batch.quota_runtime_state_id_seq OWNED BY batch.quota_runtime_state.id;
CREATE INDEX idx_quota_runtime_state_expire ON batch.quota_runtime_state USING btree (window_expires_at);
COMMENT ON TABLE batch.quota_runtime_state IS '配额运行态；以 CAS 维护窗口内已占用和借用容量。';
COMMENT ON COLUMN batch.quota_runtime_state.quota_scope IS '配额作用域；例如 tenant、queue 或 fair-share group。';
COMMENT ON COLUMN batch.quota_runtime_state.owner_code IS '配额作用域拥有者编码。';
COMMENT ON COLUMN batch.quota_runtime_state.quota_reset_policy IS '配额计数重置策略。';
COMMENT ON COLUMN batch.quota_runtime_state.window_started_at IS '当前配额窗口开始时点。';
COMMENT ON COLUMN batch.quota_runtime_state.window_expires_at IS '当前配额窗口结束时点。';
COMMENT ON COLUMN batch.quota_runtime_state.version IS '配额 CAS 乐观锁版本。';

CREATE SEQUENCE batch.resource_queue_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.resource_queue (
    id bigint DEFAULT nextval('batch.resource_queue_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    queue_code character varying(128) NOT NULL,
    queue_name character varying(256) NOT NULL,
    queue_type character varying(32) NOT NULL,
    max_running_jobs integer DEFAULT 0 NOT NULL,
    max_running_partitions integer DEFAULT 0 NOT NULL,
    max_qps integer DEFAULT 0 NOT NULL,
    worker_group character varying(128),
    resource_tag character varying(64),
    priority_policy character varying(32) DEFAULT 'FIFO'::character varying NOT NULL,
    fair_share_weight integer DEFAULT 1 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    fair_share_group character varying(128),
    burst_limit integer DEFAULT 0 NOT NULL,
    quota_reset_policy character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    group_shared_max_running_jobs integer DEFAULT 0 NOT NULL,
    CONSTRAINT resource_queue_pkey PRIMARY KEY (id),
    CONSTRAINT uk_resource_queue_tenant_code UNIQUE (tenant_id, queue_code),
    CONSTRAINT ck_resource_queue_fair_share_weight CHECK ((fair_share_weight > 0)),
    CONSTRAINT ck_resource_queue_max_qps CHECK ((max_qps >= 0)),
    CONSTRAINT ck_resource_queue_max_running_jobs CHECK ((max_running_jobs >= 0)),
    CONSTRAINT ck_resource_queue_max_running_partitions CHECK ((max_running_partitions >= 0)),
    CONSTRAINT ck_resource_queue_priority_policy CHECK ((priority_policy IN ('FIFO', 'PRIORITY', 'FAIR_SHARE'))),
    CONSTRAINT ck_resource_queue_type CHECK ((queue_type IN ('IMPORT', 'EXPORT', 'DISPATCH', 'MIXED')))
);
ALTER SEQUENCE batch.resource_queue_id_seq OWNED BY batch.resource_queue.id;
CREATE INDEX idx_resource_queue_resource_tag ON batch.resource_queue USING btree (resource_tag);
CREATE INDEX idx_resource_queue_type_enabled ON batch.resource_queue USING btree (queue_type, enabled);
CREATE INDEX idx_resource_queue_worker_group ON batch.resource_queue USING btree (worker_group);
COMMENT ON TABLE batch.resource_queue IS '租户资源队列配置；定义并发、QPS、公平调度和配额边界。';
COMMENT ON COLUMN batch.resource_queue.queue_type IS '队列类型；决定资源调度策略。';
COMMENT ON COLUMN batch.resource_queue.priority_policy IS '队列内优先级排序策略。';
COMMENT ON COLUMN batch.resource_queue.fair_share_weight IS '公平调度权重。';
COMMENT ON COLUMN batch.resource_queue.burst_limit IS '允许短时超过基础并发的突发额度。';
COMMENT ON COLUMN batch.resource_queue.quota_reset_policy IS '队列配额窗口重置策略。';
COMMENT ON COLUMN batch.resource_queue.group_shared_max_running_jobs IS '公平组共享的最大运行作业数。';

CREATE SEQUENCE batch.resource_tag_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.resource_tag (
    id bigint DEFAULT nextval('batch.resource_tag_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    resource_type character varying(32) NOT NULL,
    resource_code character varying(128) NOT NULL,
    tag_key character varying(64) NOT NULL,
    tag_value character varying(256) DEFAULT ''::character varying NOT NULL,
    created_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT resource_tag_pkey PRIMARY KEY (id),
    CONSTRAINT uk_resource_tag UNIQUE (tenant_id, resource_type, resource_code, tag_key),
    CONSTRAINT ck_resource_tag_type CHECK ((resource_type IN ('JOB', 'WORKFLOW', 'FILE_CHANNEL', 'FILE_TEMPLATE')))
);
ALTER SEQUENCE batch.resource_tag_id_seq OWNED BY batch.resource_tag.id;
CREATE INDEX idx_resource_tag_tenant_key ON batch.resource_tag USING btree (tenant_id, tag_key);
CREATE INDEX idx_resource_tag_tenant_type ON batch.resource_tag USING btree (tenant_id, resource_type);
COMMENT ON TABLE batch.resource_tag IS '资源标签映射；用于资源匹配和运维筛选。';
COMMENT ON COLUMN batch.resource_tag.resource_type IS '被标记资源的类型。';

CREATE SEQUENCE batch.secret_version_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.secret_version (
    id bigint DEFAULT nextval('batch.secret_version_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    secret_ref character varying(128) NOT NULL,
    secret_name character varying(256) NOT NULL,
    version_no integer DEFAULT 1 NOT NULL,
    secret_status character varying(32) DEFAULT 'DRAFT'::character varying NOT NULL,
    current_version boolean DEFAULT false NOT NULL,
    rotation_window_start_at timestamp with time zone,
    rotation_window_end_at timestamp with time zone,
    effective_from_at timestamp with time zone,
    effective_to_at timestamp with time zone,
    secret_payload jsonb,
    rotation_reason character varying(512),
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    revoked_at timestamp with time zone,
    revoked_by character varying(64),
    revoke_reason character varying(512),
    CONSTRAINT secret_version_pkey PRIMARY KEY (id),
    CONSTRAINT uk_secret_version_tenant_ref_version UNIQUE (tenant_id, secret_ref, version_no),
    CONSTRAINT ck_secret_version_payload_protected CHECK (((secret_payload IS NULL) OR ((jsonb_typeof(secret_payload) = 'object'::text) AND (secret_payload ? 'format'::text) AND ((secret_payload ->> 'format'::text) = 'BATCHENC_BASE64_V1'::text) AND (secret_payload ? 'ciphertext'::text) AND (length((secret_payload ->> 'ciphertext'::text)) >= 32)))),
    CONSTRAINT ck_secret_version_status CHECK ((secret_status IN ('DRAFT', 'PUBLISHED', 'GRAY', 'ROLLED_BACK'))),
    CONSTRAINT ck_secret_version_version CHECK ((version_no > 0))
);
ALTER SEQUENCE batch.secret_version_id_seq OWNED BY batch.secret_version.id;
CREATE INDEX idx_secret_version_tenant_status ON batch.secret_version USING btree (tenant_id, secret_status, created_at DESC);
CREATE UNIQUE INDEX uk_secret_version_current ON batch.secret_version USING btree (tenant_id, secret_ref) WHERE (current_version = true);
COMMENT ON TABLE batch.secret_version IS '密钥版本元数据；密钥材料采用受控加密载荷或外部引用。';
COMMENT ON COLUMN batch.secret_version.secret_ref IS '外部密钥或 KMS 引用。';
COMMENT ON COLUMN batch.secret_version.secret_name IS '密钥逻辑名称，不包含明文。';
COMMENT ON COLUMN batch.secret_version.version_no IS '密钥版本序号。';
COMMENT ON COLUMN batch.secret_version.secret_status IS '密钥版本状态。';
COMMENT ON COLUMN batch.secret_version.current_version IS '是否为当前可用版本。';
COMMENT ON COLUMN batch.secret_version.rotation_window_start_at IS '密钥轮换窗口开始时点。';
COMMENT ON COLUMN batch.secret_version.rotation_window_end_at IS '密钥轮换窗口结束时点。';
COMMENT ON COLUMN batch.secret_version.secret_payload IS '受保护的密钥载荷；禁止明文读取或日志输出。';
COMMENT ON COLUMN batch.secret_version.revoked_at IS '紧急撤销时点；Dispatch 每次外发前检查，覆盖实例固定版本。';
COMMENT ON COLUMN batch.secret_version.revoked_by IS '执行密钥撤销的操作者。';
COMMENT ON COLUMN batch.secret_version.revoke_reason IS '密钥撤销原因；不得包含密钥材料。';

CREATE TABLE batch.stateful_backend_binding (
    feature_key character varying(160) NOT NULL,
    backend character varying(64) NOT NULL,
    backend_identity character varying(1024) NOT NULL,
    generation bigint DEFAULT 0 NOT NULL,
    last_cutover_id character varying(160),
    updated_by character varying(160) NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT stateful_backend_binding_pkey PRIMARY KEY (feature_key)
);
COMMENT ON TABLE batch.stateful_backend_binding IS '有状态插件功能当前使用的后端及位置身份；应用启动时会校验该绑定。';

CREATE TABLE batch.stateful_backend_cutover_history (
    id bigint GENERATED BY DEFAULT AS IDENTITY,
    feature_key character varying(160) NOT NULL,
    generation bigint NOT NULL,
    action character varying(32) NOT NULL,
    previous_backend character varying(64),
    previous_backend_identity character varying(1024),
    target_backend character varying(64) NOT NULL,
    target_backend_identity character varying(1024) NOT NULL,
    cutover_id character varying(160),
    changed_by character varying(160) NOT NULL,
    changed_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT stateful_backend_cutover_history_pkey PRIMARY KEY (id),
    CONSTRAINT ck_stateful_backend_cutover_action CHECK ((action IN ('BASELINE', 'CUTOVER')))
);
CREATE INDEX idx_stateful_backend_cutover_history_feature ON batch.stateful_backend_cutover_history USING btree (feature_key, changed_at DESC);
CREATE UNIQUE INDEX uk_stateful_backend_cutover_token ON batch.stateful_backend_cutover_history USING btree (feature_key, cutover_id) WHERE (cutover_id IS NOT NULL);
COMMENT ON TABLE batch.stateful_backend_cutover_history IS '不可变的基线和切换审计记录；每项功能的 cutover_id 仅允许使用一次。';

CREATE SEQUENCE batch.system_parameter_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.system_parameter (
    id bigint DEFAULT nextval('batch.system_parameter_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    param_key character varying(128) NOT NULL,
    param_value character varying(2048) NOT NULL,
    description character varying(512),
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT system_parameter_pkey PRIMARY KEY (id),
    CONSTRAINT uk_system_parameter_tenant_key UNIQUE (tenant_id, param_key)
);
ALTER SEQUENCE batch.system_parameter_id_seq OWNED BY batch.system_parameter.id;
COMMENT ON TABLE batch.system_parameter IS '系统或租户参数键值配置。';

CREATE SEQUENCE batch.tenant_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.tenant (
    id bigint DEFAULT nextval('batch.tenant_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    tenant_name character varying(256) NOT NULL,
    status character varying(16) DEFAULT 'ACTIVE'::character varying NOT NULL,
    description character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    created_by character varying(128),
    allow_shared_worker_fallback boolean DEFAULT true NOT NULL,
    CONSTRAINT tenant_pkey PRIMARY KEY (id),
    CONSTRAINT uk_tenant_tenant_id UNIQUE (tenant_id),
    CONSTRAINT ck_tenant_status CHECK ((status IN ('ACTIVE', 'SUSPENDED')))
);
ALTER SEQUENCE batch.tenant_id_seq OWNED BY batch.tenant.id;
COMMENT ON TABLE batch.tenant IS '平台租户主数据；所有业务数据隔离的根标识。';
COMMENT ON COLUMN batch.tenant.status IS '租户启用、停用或冻结状态。';
COMMENT ON COLUMN batch.tenant.allow_shared_worker_fallback IS '是否允许本租户在无专属 ONLINE Worker 时回退到平台共享 Worker 池；需平台已配置 shared-tenant-fallback 才生效';

CREATE TABLE batch.tenant_configuration_revision (
    tenant_id text NOT NULL,
    revision bigint DEFAULT 0 NOT NULL,
    updated_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    CONSTRAINT tenant_configuration_revision_pkey PRIMARY KEY (tenant_id),
    CONSTRAINT ck_tenant_configuration_revision_nonnegative CHECK ((revision >= 0))
);
COMMENT ON TABLE batch.tenant_configuration_revision IS '租户配置写入版本，用于配置包预览与 Apply 的并发冲突检测。';
COMMENT ON COLUMN batch.tenant_configuration_revision.tenant_id IS '版本所属租户；只保存并发栅栏元数据，不包含业务配置。';
COMMENT ON COLUMN batch.tenant_configuration_revision.revision IS '租户配置任一受管表发生写入时单调递增。';

CREATE SEQUENCE batch.tenant_quota_policy_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.tenant_quota_policy (
    id bigint DEFAULT nextval('batch.tenant_quota_policy_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    policy_code character varying(128) NOT NULL,
    max_running_jobs_per_tenant integer DEFAULT 0 NOT NULL,
    max_partitions_per_tenant integer DEFAULT 0 NOT NULL,
    max_qps_per_tenant integer DEFAULT 0 NOT NULL,
    fair_share_weight integer DEFAULT 1 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    fair_share_group character varying(128),
    burst_limit integer DEFAULT 0 NOT NULL,
    partition_burst_limit integer DEFAULT 0 NOT NULL,
    quota_reset_policy character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    group_shared_max_running_jobs integer DEFAULT 0 NOT NULL,
    exceeded_strategy character varying(32) DEFAULT 'REJECT'::character varying NOT NULL,
    CONSTRAINT tenant_quota_policy_pkey PRIMARY KEY (id),
    CONSTRAINT uk_tenant_quota_policy UNIQUE (tenant_id, policy_code),
    CONSTRAINT ck_tenant_quota_exceeded_strategy CHECK ((exceeded_strategy IN ('REJECT', 'QUEUE_DEFER', 'DEGRADE_PRIORITY'))),
    CONSTRAINT ck_tenant_quota_jobs CHECK ((max_running_jobs_per_tenant >= 0)),
    CONSTRAINT ck_tenant_quota_partitions CHECK ((max_partitions_per_tenant >= 0)),
    CONSTRAINT ck_tenant_quota_qps CHECK ((max_qps_per_tenant >= 0)),
    CONSTRAINT ck_tenant_quota_weight CHECK ((fair_share_weight > 0))
);
ALTER SEQUENCE batch.tenant_quota_policy_id_seq OWNED BY batch.tenant_quota_policy.id;
CREATE INDEX idx_tenant_quota_enabled ON batch.tenant_quota_policy USING btree (tenant_id, enabled);
CREATE INDEX idx_tenant_quota_tenant_id_desc ON batch.tenant_quota_policy USING btree (tenant_id, id DESC);
COMMENT ON TABLE batch.tenant_quota_policy IS '租户配额策略；控制运行作业、分片和突发上限。';
COMMENT ON COLUMN batch.tenant_quota_policy.policy_code IS '租户配额策略稳定编码。';
COMMENT ON COLUMN batch.tenant_quota_policy.max_running_jobs_per_tenant IS '租户最大并发作业数。';
COMMENT ON COLUMN batch.tenant_quota_policy.max_partitions_per_tenant IS '租户最大并发分片数。';
COMMENT ON COLUMN batch.tenant_quota_policy.max_qps_per_tenant IS '租户动作最大 QPS。';
COMMENT ON COLUMN batch.tenant_quota_policy.fair_share_weight IS '租户公平调度权重。';
COMMENT ON COLUMN batch.tenant_quota_policy.burst_limit IS '租户作业突发额度。';
COMMENT ON COLUMN batch.tenant_quota_policy.partition_burst_limit IS '租户分片突发额度。';
COMMENT ON COLUMN batch.tenant_quota_policy.quota_reset_policy IS '租户配额窗口重置策略。';
COMMENT ON COLUMN batch.tenant_quota_policy.exceeded_strategy IS 'V89: quota 触顶处置策略 — REJECT|QUEUE_DEFER|DEGRADE_PRIORITY';

CREATE TABLE batch.config_batch_target_receipt (
    audit_tenant_id character varying(64) NOT NULL,
    operation_id character varying(36) NOT NULL,
    target_ordinal integer NOT NULL,
    tenant_id character varying(64) NOT NULL,
    result_json jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT config_batch_target_receipt_pkey PRIMARY KEY (audit_tenant_id, operation_id, target_ordinal),
    CONSTRAINT ck_config_batch_receipt_ordinal CHECK ((target_ordinal >= 0)),
    CONSTRAINT ck_config_batch_receipt_result_tenant CHECK (((jsonb_typeof(result_json) = 'object'::text) AND (result_json ? 'tenantId'::text) AND ((result_json ->> 'tenantId'::text) IS NOT NULL) AND ((result_json ->> 'tenantId'::text) = (tenant_id)::text))),
    CONSTRAINT fk_config_batch_receipt_operation FOREIGN KEY (audit_tenant_id, operation_id) REFERENCES batch.config_batch_operation(audit_tenant_id, operation_id) ON DELETE CASCADE
);
COMMENT ON TABLE batch.config_batch_target_receipt IS '配置批量操作的逐项确认结果；成功回执与目标变更同事务提交。';
COMMENT ON COLUMN batch.config_batch_target_receipt.audit_tenant_id IS '本次操作登记所属的审计租户。';
COMMENT ON COLUMN batch.config_batch_target_receipt.operation_id IS '原批量操作标识。';
COMMENT ON COLUMN batch.config_batch_target_receipt.target_ordinal IS '目标在原请求中的从零开始的位置，重复租户使用不同位置。';
COMMENT ON COLUMN batch.config_batch_target_receipt.tenant_id IS '该项事务所属的目标租户，也是回执行级隔离边界。';
COMMENT ON COLUMN batch.config_batch_target_receipt.result_json IS '已确认的目标原始结果，不根据当前配置反推。';
COMMENT ON COLUMN batch.config_batch_target_receipt.created_at IS '目标结果确认并记录的时间。';

CREATE SEQUENCE batch.config_approval_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.config_approval (
    id bigint DEFAULT nextval('batch.config_approval_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    release_id bigint NOT NULL,
    approval_status character varying(32) DEFAULT 'PENDING'::character varying NOT NULL,
    requested_by character varying(64) NOT NULL,
    requested_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    reviewed_by character varying(64),
    reviewed_at timestamp with time zone,
    review_comment character varying(1024),
    expired_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT config_approval_pkey PRIMARY KEY (id),
    CONSTRAINT ck_config_approval_status CHECK ((approval_status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'))),
    CONSTRAINT fk_config_approval_release_tenant FOREIGN KEY (tenant_id, release_id) REFERENCES batch.config_release(tenant_id, id) ON DELETE RESTRICT
);
ALTER SEQUENCE batch.config_approval_id_seq OWNED BY batch.config_approval.id;
CREATE INDEX idx_config_approval_release ON batch.config_approval USING btree (release_id);
CREATE INDEX idx_config_approval_tenant_status ON batch.config_approval USING btree (tenant_id, approval_status, created_at DESC);
CREATE UNIQUE INDEX uk_config_approval_pending_release ON batch.config_approval USING btree (tenant_id, release_id) WHERE ((approval_status)::text = 'PENDING'::text);
COMMENT ON TABLE batch.config_approval IS '配置发布审批记录。';
COMMENT ON COLUMN batch.config_approval.approval_status IS '配置审批状态。';

CREATE TABLE batch.config_sync_target_receipt (
    audit_tenant_id character varying(64) NOT NULL,
    log_id bigint NOT NULL,
    tenant_id character varying(64) NOT NULL,
    result_json jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT config_sync_target_receipt_pkey PRIMARY KEY (audit_tenant_id, log_id, tenant_id),
    CONSTRAINT ck_config_sync_receipt_result_tenant CHECK (((jsonb_typeof(result_json) = 'object'::text) AND (result_json ? 'tenantId'::text) AND ((result_json ->> 'tenantId'::text) IS NOT NULL) AND ((result_json ->> 'tenantId'::text) = (tenant_id)::text))),
    CONSTRAINT fk_config_sync_receipt_log FOREIGN KEY (audit_tenant_id, log_id) REFERENCES batch.config_sync_log(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_config_sync_receipt_target ON batch.config_sync_target_receipt USING btree (tenant_id, audit_tenant_id, log_id);
COMMENT ON TABLE batch.config_sync_target_receipt IS '配置导入的不可变目标提交结果；成功回执与目标配置同事务提交，供聚合审计恢复核对。';
COMMENT ON COLUMN batch.config_sync_target_receipt.audit_tenant_id IS '发起同步且拥有聚合审计的租户。';
COMMENT ON COLUMN batch.config_sync_target_receipt.log_id IS '本次导入的原始聚合审计记录 ID。';
COMMENT ON COLUMN batch.config_sync_target_receipt.tenant_id IS '本次目标配置事务所属租户，也是回执隔离边界。';
COMMENT ON COLUMN batch.config_sync_target_receipt.result_json IS '已确认的目标执行结果，包含目标租户和原始计数；不得由当前配置反推。';
COMMENT ON COLUMN batch.config_sync_target_receipt.created_at IS '目标执行结果确认并持久化的时间。';

CREATE TABLE batch.console_external_identity (
    id bigint GENERATED BY DEFAULT AS IDENTITY,
    tenant_id character varying(64) NOT NULL,
    account_id bigint NOT NULL,
    issuer character varying(512) NOT NULL,
    subject character varying(255) NOT NULL,
    linked_by character varying(128) NOT NULL,
    linked_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT console_external_identity_pkey PRIMARY KEY (id),
    CONSTRAINT uk_console_external_identity_account UNIQUE (tenant_id, account_id),
    CONSTRAINT uk_console_external_identity_subject UNIQUE (tenant_id, issuer, subject),
    CONSTRAINT ck_console_external_identity_issuer_nonblank CHECK ((length(btrim((issuer)::text)) > 0)),
    CONSTRAINT ck_console_external_identity_subject_nonblank CHECK (((length(btrim((subject)::text)) > 0) AND (length((subject)::text) <= 255))),
    CONSTRAINT fk_console_external_identity_account_tenant FOREIGN KEY (tenant_id, account_id) REFERENCES batch.console_user_account(tenant_id, id) ON DELETE CASCADE
);
COMMENT ON TABLE batch.console_external_identity IS 'OIDC 外部身份到预置 Console 账号的显式映射；不存放 IdP token 或 client secret。';
COMMENT ON COLUMN batch.console_external_identity.tenant_id IS '租户标识；复合外键保证其与本地账号租户一致。';
COMMENT ON COLUMN batch.console_external_identity.account_id IS '已存在的 batch.console_user_account.id；角色始终取本地账号。';
COMMENT ON COLUMN batch.console_external_identity.issuer IS '经 OIDC issuer 校验的精确 iss 值。';
COMMENT ON COLUMN batch.console_external_identity.subject IS 'OIDC 稳定 sub 标识；不使用 email 或 username 自动认领账号。';
COMMENT ON COLUMN batch.console_external_identity.linked_by IS '执行显式绑定的全局管理员用户名。';

CREATE TABLE batch.console_user_passkey (
    id bigint GENERATED BY DEFAULT AS IDENTITY,
    tenant_id character varying(64) NOT NULL,
    account_id bigint NOT NULL,
    user_handle character varying(128) NOT NULL,
    credential_id character varying(512) NOT NULL,
    public_key_spki text NOT NULL,
    key_algorithm character varying(32) DEFAULT 'ES256'::character varying NOT NULL,
    sign_count bigint DEFAULT 0 NOT NULL,
    label character varying(128) NOT NULL,
    transports character varying(255),
    backup_eligible boolean DEFAULT false NOT NULL,
    backup_state boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_used_at timestamp with time zone,
    CONSTRAINT console_user_passkey_pkey PRIMARY KEY (id),
    CONSTRAINT uk_console_user_passkey_credential_id UNIQUE (credential_id),
    CONSTRAINT ck_console_user_passkey_credential_nonblank CHECK ((length(btrim((credential_id)::text)) > 0)),
    CONSTRAINT ck_console_user_passkey_label_nonblank CHECK (((length(btrim((label)::text)) > 0) AND (length((label)::text) <= 128))),
    CONSTRAINT ck_console_user_passkey_sign_count_nonneg CHECK ((sign_count >= 0)),
    CONSTRAINT fk_console_user_passkey_account_tenant FOREIGN KEY (tenant_id, account_id) REFERENCES batch.console_user_account(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_console_user_passkey_tenant_account ON batch.console_user_passkey USING btree (tenant_id, account_id);
CREATE INDEX idx_console_user_passkey_user_handle ON batch.console_user_passkey USING btree (user_handle);
COMMENT ON TABLE batch.console_user_passkey IS 'Console 账号绑定的 WebAuthn Passkey 公钥凭证（支持多设备与同步凭证）；生物特征留在用户设备。';

CREATE TABLE batch.console_user_recovery_code (
    id bigint GENERATED BY DEFAULT AS IDENTITY,
    tenant_id character varying(64) NOT NULL,
    account_id bigint NOT NULL,
    code_hash character varying(128) NOT NULL,
    used_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT console_user_recovery_code_pkey PRIMARY KEY (id),
    CONSTRAINT ck_console_user_recovery_code_hash_nonblank CHECK ((length(btrim((code_hash)::text)) > 0)),
    CONSTRAINT fk_console_user_recovery_code_account_tenant FOREIGN KEY (tenant_id, account_id) REFERENCES batch.console_user_account(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_console_user_recovery_code_account_unused ON batch.console_user_recovery_code USING btree (tenant_id, account_id) WHERE (used_at IS NULL);
COMMENT ON TABLE batch.console_user_recovery_code IS 'Console 账号一次性恢复码摘要（仅存 SHA-256 哈希，原子消费后写入 used_at）。';
COMMENT ON COLUMN batch.console_user_recovery_code.code_hash IS '一次性恢复码的 SHA-256 摘要（绑定 tenant_id 与 account_id 盐值，不存明文）。';

CREATE TABLE batch.console_user_totp (
    account_id bigint NOT NULL,
    tenant_id character varying(64) NOT NULL,
    secret_encrypted text NOT NULL,
    enabled boolean DEFAULT false NOT NULL,
    last_used_step bigint,
    enrolled_at timestamp with time zone,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT console_user_totp_pkey PRIMARY KEY (account_id),
    CONSTRAINT ck_console_user_totp_secret_nonblank CHECK ((length(btrim(secret_encrypted)) > 0)),
    CONSTRAINT fk_console_user_totp_account_tenant FOREIGN KEY (tenant_id, account_id) REFERENCES batch.console_user_account(tenant_id, id) ON DELETE CASCADE
);
COMMENT ON TABLE batch.console_user_totp IS 'Console 账号 TOTP (RFC 6238) 绑定状态；种子经 KMS 加密保存，验证前 enabled=false，记录 last_used_step 防重放。';
COMMENT ON COLUMN batch.console_user_totp.secret_encrypted IS '经 SecretPayloadProtector 加密后的 Base32 TOTP 种子密文，绝不明文落库。';

CREATE TABLE batch.console_user_trusted_device (
    id bigint GENERATED BY DEFAULT AS IDENTITY,
    tenant_id character varying(64) NOT NULL,
    account_id bigint NOT NULL,
    device_token_hash character varying(128) NOT NULL,
    device_name character varying(128) NOT NULL,
    user_agent character varying(512),
    last_ip character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_used_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    revoked_at timestamp with time zone,
    CONSTRAINT console_user_trusted_device_pkey PRIMARY KEY (id),
    CONSTRAINT uk_console_user_trusted_device_token_hash UNIQUE (device_token_hash),
    CONSTRAINT ck_console_user_trusted_device_expiry_valid CHECK ((expires_at > created_at)),
    CONSTRAINT ck_console_user_trusted_device_name_nonblank CHECK (((length(btrim((device_name)::text)) > 0) AND (length((device_name)::text) <= 128))),
    CONSTRAINT ck_console_user_trusted_device_token_nonblank CHECK ((length(btrim((device_token_hash)::text)) > 0)),
    CONSTRAINT fk_console_user_trusted_device_account_tenant FOREIGN KEY (tenant_id, account_id) REFERENCES batch.console_user_account(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_console_user_trusted_device_account_active ON batch.console_user_trusted_device USING btree (tenant_id, account_id, expires_at DESC) WHERE (revoked_at IS NULL);
COMMENT ON TABLE batch.console_user_trusted_device IS 'Console 账号已授权的可信设备记录（仅存 SHA-256 令牌摘要，独立于短期 JWT 会话生命周期，支持空闲超时、绝对到期与单台/全部撤销）。';
COMMENT ON COLUMN batch.console_user_trusted_device.device_token_hash IS '256-bit 随机可信设备 Cookie 令牌的 SHA-256 十六进制摘要，服务端绝不保存明文令牌。';
