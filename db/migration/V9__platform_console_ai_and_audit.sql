-- =========================================================
-- V9 - Console AI 会话/分享/诊断反馈、操作审计、日使用率分区、维护/节日开关与归档策略
-- 说明：依赖 V3–V8；console_usage_daily 按安装当前月份动态创建 [-1, +14] 月分区及 DEFAULT 分区。
-- 范围：共 13 张基表（由 V1–V406 全量结构基线等价收口，后续变更请递增 V13+）
-- =========================================================

CREATE SEQUENCE batch.archive_policy_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.archive_policy (
    id bigint DEFAULT nextval('batch.archive_policy_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    target_table character varying(64) NOT NULL,
    retention_days integer DEFAULT 90 NOT NULL,
    archive_enabled boolean DEFAULT false NOT NULL,
    cleanup_enabled boolean DEFAULT false NOT NULL,
    batch_size integer DEFAULT 1000 NOT NULL,
    description character varying(512),
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT archive_policy_pkey PRIMARY KEY (id),
    CONSTRAINT uk_archive_policy_tenant_table UNIQUE (tenant_id, target_table),
    CONSTRAINT ck_archive_policy_table CHECK ((target_table IN ('job_instance', 'workflow_run', 'job_partition', 'file_record', 'audit_log', 'outbox_event', 'event_delivery_log', 'webhook_delivery_log', 'console_operation_audit', 'trigger_outbox_event', 'dead_letter_task', 'job_execution_log')))
);
ALTER SEQUENCE batch.archive_policy_id_seq OWNED BY batch.archive_policy.id;
COMMENT ON TABLE batch.archive_policy IS '热表归档策略；定义目标表、保留期和启用状态。';
COMMENT ON COLUMN batch.archive_policy.target_table IS '归档目标表全限定引用。';
COMMENT ON COLUMN batch.archive_policy.retention_days IS '热表数据保留天数。';
COMMENT ON COLUMN batch.archive_policy.archive_enabled IS '是否启用该归档策略。';

CREATE SEQUENCE batch.console_ai_audit_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.console_ai_audit_log (
    id bigint DEFAULT nextval('batch.console_ai_audit_log_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    request_id character varying(128) NOT NULL,
    trace_id character varying(128),
    session_id character varying(128),
    operator_id character varying(64),
    prompt_category character varying(32) NOT NULL,
    prompt_decision character varying(32) NOT NULL,
    model_name character varying(128),
    prompt_hash character varying(128),
    prompt_preview character varying(1024),
    response_hash character varying(128),
    response_preview character varying(1024),
    refusal_reason character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    prompt_tokens integer,
    completion_tokens integer,
    estimated_cost_usd numeric(18,8),
    cost_status character varying(16) DEFAULT 'UNPRICED'::character varying NOT NULL,
    CONSTRAINT console_ai_audit_log_pkey PRIMARY KEY (id),
    CONSTRAINT uk_console_ai_audit_request UNIQUE (tenant_id, request_id)
);
ALTER SEQUENCE batch.console_ai_audit_log_id_seq OWNED BY batch.console_ai_audit_log.id;
CREATE INDEX idx_console_ai_audit_created_at ON batch.console_ai_audit_log USING btree (created_at);
CREATE INDEX idx_console_ai_audit_tenant_id_desc ON batch.console_ai_audit_log USING btree (tenant_id, id DESC);
COMMENT ON TABLE batch.console_ai_audit_log IS 'Console AI 请求审计；保留哈希、模型和 token 用量，不保存敏感原文。';
COMMENT ON COLUMN batch.console_ai_audit_log.trace_id IS 'AI 调用链路标识。';
COMMENT ON COLUMN batch.console_ai_audit_log.model_name IS '实际调用的 AI 模型名称。';
COMMENT ON COLUMN batch.console_ai_audit_log.prompt_hash IS 'AI 请求正文哈希；用于审计关联，不保存原文。';
COMMENT ON COLUMN batch.console_ai_audit_log.response_hash IS 'AI 响应正文哈希；用于审计关联，不保存原文。';
COMMENT ON COLUMN batch.console_ai_audit_log.prompt_tokens IS '请求 token 用量。';
COMMENT ON COLUMN batch.console_ai_audit_log.completion_tokens IS '响应 token 用量。';
COMMENT ON COLUMN batch.console_ai_audit_log.estimated_cost_usd IS '按 provider 返回 token usage 和运维配置单价计算的费用估算；不代表供应商账单。';
COMMENT ON COLUMN batch.console_ai_audit_log.cost_status IS '费用状态：UNPRICED 未计价，PRICED 已按配置费率估算，RESERVED 缺少 token usage 时按预留上限保守计量。';

CREATE TABLE batch.console_ai_conversation (
    id character varying(128) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    owner_user_id character varying(64) NOT NULL,
    title character varying(160) DEFAULT 'AI conversation'::character varying NOT NULL,
    context_version character varying(32) NOT NULL,
    next_turn_no bigint DEFAULT 1 NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    CONSTRAINT pk_console_ai_conversation PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_console_ai_conversation_turn_no CHECK ((next_turn_no > 0))
);
CREATE INDEX idx_console_ai_conversation_expiry ON batch.console_ai_conversation USING btree (expires_at);
CREATE INDEX idx_console_ai_conversation_owner_updated ON batch.console_ai_conversation USING btree (tenant_id, owner_user_id, updated_at DESC, id DESC);
COMMENT ON TABLE batch.console_ai_conversation IS 'Console AI 用户会话。持久化默认关闭；启用时按租户、所有者隔离并按 expires_at 清理。';
COMMENT ON COLUMN batch.console_ai_conversation.context_version IS '创建会话时采用的页面上下文契约版本，用于历史会话兼容。';

CREATE SEQUENCE batch.console_ai_diagnosis_feedback_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.console_ai_diagnosis_feedback (
    id bigint DEFAULT nextval('batch.console_ai_diagnosis_feedback_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    operator_id character varying(64) NOT NULL,
    scenario character varying(32) NOT NULL,
    target_type character varying(32) NOT NULL,
    snapshot_ref character varying(32) NOT NULL,
    rating character varying(16) NOT NULL,
    reason_code character varying(32) NOT NULL,
    model_invoked boolean DEFAULT false NOT NULL,
    degraded boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT console_ai_diagnosis_feedback_pkey PRIMARY KEY (id),
    CONSTRAINT uq_console_ai_diag_feedback_op_snap UNIQUE (tenant_id, operator_id, snapshot_ref),
    CONSTRAINT ck_console_ai_diag_feedback_rating CHECK ((rating IN ('HELPFUL', 'NOT_HELPFUL'))),
    CONSTRAINT ck_console_ai_diag_feedback_reason CHECK ((reason_code IN ('ACCURATE_ROOT_CAUSE', 'USEFUL_CHECK_ORDER', 'MISSED_EVIDENCE', 'INCORRECT_RANKING', 'STALE_SNAPSHOT', 'OTHER')))
);
ALTER SEQUENCE batch.console_ai_diagnosis_feedback_id_seq OWNED BY batch.console_ai_diagnosis_feedback.id;
CREATE INDEX idx_console_ai_diag_feedback_tenant_created ON batch.console_ai_diagnosis_feedback USING btree (tenant_id, created_at DESC);
COMMENT ON TABLE batch.console_ai_diagnosis_feedback IS 'Console AI 诊断有效性反馈表；仅记录受控场景/对象枚举、脱敏 snapshot_ref 与有限原因码，不存业务原文，按租户 RLS 隔离。';
COMMENT ON COLUMN batch.console_ai_diagnosis_feedback.scenario IS '诊断场景枚举（JOB_FAILED / JOB_STUCK / WORKFLOW_RUN / DEAD_LETTER / FILE_PIPELINE / CONFIG_RELEASE_DIFF / DAILY_HANDOVER）。';
COMMENT ON COLUMN batch.console_ai_diagnosis_feedback.target_type IS '诊断目标类型枚举（JOB_INSTANCE / WORKFLOW_RUN / DEAD_LETTER / FILE_RECORD / CONFIG_RELEASE / DAILY_REPORT）。';
COMMENT ON COLUMN batch.console_ai_diagnosis_feedback.model_invoked IS '本次诊断是否实际触发了受控外部模型排序调用（false 表示纯模板事实卡或零调用短路）。';
COMMENT ON COLUMN batch.console_ai_diagnosis_feedback.degraded IS '本次诊断是否发生降级回退至确定性模板事实卡。';

CREATE TABLE batch.console_ai_monthly_usage (
    tenant_id character varying(64) NOT NULL,
    billing_month date NOT NULL,
    request_count bigint DEFAULT 0 NOT NULL,
    prompt_tokens bigint DEFAULT 0 NOT NULL,
    completion_tokens bigint DEFAULT 0 NOT NULL,
    estimated_cost_usd numeric(18,8) DEFAULT 0 NOT NULL,
    reserved_cost_usd numeric(18,8) DEFAULT 0 NOT NULL,
    reserved_updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_console_ai_monthly_usage PRIMARY KEY (tenant_id, billing_month),
    CONSTRAINT ck_console_ai_monthly_usage_month CHECK ((billing_month = (date_trunc('month'::text, (billing_month)::timestamp with time zone))::date)),
    CONSTRAINT ck_console_ai_monthly_usage_totals CHECK (((request_count >= 0) AND (prompt_tokens >= 0) AND (completion_tokens >= 0) AND (estimated_cost_usd >= (0)::numeric) AND (reserved_cost_usd >= (0)::numeric)))
);
COMMENT ON TABLE batch.console_ai_monthly_usage IS 'Console AI 租户月度 token 与配置费率估算台账；不代表供应商最终账单。';

CREATE TABLE batch.console_ai_object_cleanup (
    tenant_id character varying(64) NOT NULL,
    object_key character varying(256) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    attempt_count integer DEFAULT 0 NOT NULL,
    CONSTRAINT pk_console_ai_object_cleanup PRIMARY KEY (tenant_id, object_key)
);
COMMENT ON TABLE batch.console_ai_object_cleanup IS 'AI 附件对象删除失败后的持久化重试队列';

CREATE TABLE batch.console_festive_config (
    id smallint NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    updated_by character varying(128) DEFAULT 'system'::character varying NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT console_festive_config_pkey PRIMARY KEY (id),
    CONSTRAINT console_festive_config_id_check CHECK ((id = 1))
);
COMMENT ON TABLE batch.console_festive_config IS '平台全站节日氛围总开关（单例行，跨所有租户与登录页生效，默认开启）';
COMMENT ON COLUMN batch.console_festive_config.id IS '固定单例主键（恒为 1）';
COMMENT ON COLUMN batch.console_festive_config.enabled IS '是否启用全站节日氛围特效';
COMMENT ON COLUMN batch.console_festive_config.updated_by IS '最近更新操作人';
COMMENT ON COLUMN batch.console_festive_config.updated_at IS '最近更新时间';

CREATE TABLE batch.console_maintenance_state (
    id smallint NOT NULL,
    enabled boolean DEFAULT false NOT NULL,
    read_only boolean DEFAULT false NOT NULL,
    message character varying(2048),
    eta_at timestamp with time zone,
    affected_services jsonb DEFAULT '[]'::jsonb NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    updated_by character varying(64),
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    starts_at timestamp with time zone,
    CONSTRAINT console_maintenance_state_pkey PRIMARY KEY (id),
    CONSTRAINT ck_console_maintenance_state_services_array CHECK ((jsonb_typeof(affected_services) = 'array'::text)),
    CONSTRAINT ck_console_maintenance_state_singleton CHECK ((id = 1)),
    CONSTRAINT ck_console_maintenance_state_version CHECK ((version >= 0))
);
COMMENT ON TABLE batch.console_maintenance_state IS 'Console 维护状态唯一事实源；所有 Console 副本从该单例读取并按 version 收敛。';
COMMENT ON COLUMN batch.console_maintenance_state.affected_services IS '受影响子系统 code JSON 数组；仅用于维护公告展示。';
COMMENT ON COLUMN batch.console_maintenance_state.version IS '维护状态乐观锁版本；更新必须使用 version CAS。';
COMMENT ON COLUMN batch.console_maintenance_state.starts_at IS '计划维护开始时间；NULL 表示启用维护时立即生效。';

CREATE SEQUENCE batch.console_operation_audit_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.console_operation_audit (
    id bigint DEFAULT nextval('batch.console_operation_audit_id_seq'::regclass) NOT NULL,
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
    CONSTRAINT console_operation_audit_pkey PRIMARY KEY (id),
    CONSTRAINT ck_console_operation_audit_result CHECK ((result IN ('SUCCESS', 'FAILED')))
);
ALTER SEQUENCE batch.console_operation_audit_id_seq OWNED BY batch.console_operation_audit.id;
CREATE INDEX idx_console_operation_audit_action_time ON batch.console_operation_audit USING btree (action, created_at DESC);
CREATE INDEX idx_console_operation_audit_operator_time ON batch.console_operation_audit USING btree (operator_id, created_at DESC) WHERE (operator_id IS NOT NULL);
CREATE INDEX idx_console_operation_audit_tenant_time ON batch.console_operation_audit USING btree (tenant_id, created_at DESC);
CREATE INDEX idx_console_operation_audit_trace ON batch.console_operation_audit USING btree (trace_id) WHERE (trace_id IS NOT NULL);
CREATE UNIQUE INDEX uq_terminal_notification_retry_audit_request ON batch.console_operation_audit USING btree (tenant_id, aggregate_id, request_id) WHERE (((aggregate_type)::text = 'NOTIFICATION_DELIVERY'::text) AND ((action)::text = 'NOTIFICATION_DELIVERY_RETRY'::text));
COMMENT ON TABLE batch.console_operation_audit IS '通用控制台用户操作审计(由 @AuditAction Aspect 同事务写入)';
COMMENT ON COLUMN batch.console_operation_audit.aggregate_type IS '审计聚合根类型。';
COMMENT ON COLUMN batch.console_operation_audit.params IS '脱敏后的操作参数 JSON。';
COMMENT ON COLUMN batch.console_operation_audit.trace_id IS '控制台操作链路标识。';
COMMENT ON COLUMN batch.console_operation_audit.ip_hash IS '来源 IP 的不可逆审计哈希。';
COMMENT ON COLUMN batch.console_operation_audit.ua_hash IS '浏览器 User-Agent 的不可逆审计哈希。';
COMMENT ON COLUMN batch.console_operation_audit.event_version IS '审计事件契约版本。';

CREATE TABLE batch.console_usage_daily (
    id bigint GENERATED BY DEFAULT AS IDENTITY,
    stat_date date NOT NULL,
    tenant_id character varying(64) NOT NULL,
    source character varying(32) NOT NULL,
    metric_code character varying(96) NOT NULL,
    page_code character varying(128) DEFAULT ''::character varying NOT NULL,
    app_version character varying(64) DEFAULT ''::character varying NOT NULL,
    event_count bigint DEFAULT 0 NOT NULL,
    success_count bigint DEFAULT 0 NOT NULL,
    failure_count bigint DEFAULT 0 NOT NULL,
    last_seen_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_console_usage_daily PRIMARY KEY (stat_date, tenant_id, source, metric_code, page_code, app_version),
    CONSTRAINT ck_console_usage_daily_counts CHECK (((event_count >= 0) AND (success_count >= 0) AND (failure_count >= 0) AND ((success_count + failure_count) <= event_count))),
    CONSTRAINT ck_console_usage_daily_source CHECK ((source IN ('OPERATION_AUDIT', 'BUSINESS_RESULT', 'FRONTEND')))
) PARTITION BY RANGE (stat_date);
CREATE INDEX idx_console_usage_daily_metric_date ON batch.console_usage_daily USING btree (metric_code, stat_date DESC);
CREATE INDEX idx_console_usage_daily_tenant_date ON batch.console_usage_daily USING btree (tenant_id, stat_date DESC);

DO $$
DECLARE
    month_start DATE;
    month_end DATE;
    partition_name TEXT;
BEGIN
    FOR month_start IN
        SELECT generate_series(
            date_trunc('month', CURRENT_DATE - INTERVAL '1 month')::date,
            date_trunc('month', CURRENT_DATE + INTERVAL '14 months')::date,
            INTERVAL '1 month')::date
    LOOP
        month_end := (month_start + INTERVAL '1 month')::date;
        partition_name := format('console_usage_daily_%s', to_char(month_start, 'YYYYMM'));
        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS batch.%I PARTITION OF batch.console_usage_daily FOR VALUES FROM (%L) TO (%L)',
            partition_name, month_start, month_end);
    END LOOP;
END $$;

CREATE TABLE IF NOT EXISTS batch.console_usage_daily_default
    PARTITION OF batch.console_usage_daily DEFAULT;
COMMENT ON TABLE batch.console_usage_daily_default IS '使用率日聚合的默认分区，用于承接尚未创建专用月份分区的数据。';
COMMENT ON TABLE batch.console_usage_daily IS '后端派生的日使用率聚合，仅用于趋势和运营分析，不作为审计或计费事实源。';
COMMENT ON COLUMN batch.console_usage_daily.metric_code IS '后端维护的稳定指标编码，不直接复制任意客户端输入。';
COMMENT ON COLUMN batch.console_usage_daily.app_version IS '前端或客户端版本，用于按版本比较使用情况，可为空语义以空字符串保存。';

CREATE TABLE batch.console_ai_conversation_share (
    share_token character varying(64) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    conversation_id character varying(128) NOT NULL,
    owner_user_id character varying(64) NOT NULL,
    title character varying(160) DEFAULT 'AI conversation'::character varying NOT NULL,
    max_turn_no bigint NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    revoked_at timestamp with time zone,
    CONSTRAINT pk_console_ai_conversation_share PRIMARY KEY (tenant_id, share_token),
    CONSTRAINT ck_console_ai_share_expiry CHECK ((expires_at > created_at)),
    CONSTRAINT ck_console_ai_share_turn_no CHECK ((max_turn_no > 0)),
    CONSTRAINT fk_console_ai_share_conversation FOREIGN KEY (tenant_id, conversation_id) REFERENCES batch.console_ai_conversation(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_console_ai_share_expiry ON batch.console_ai_conversation_share USING btree (expires_at);
CREATE INDEX idx_console_ai_share_owner_conv ON batch.console_ai_conversation_share USING btree (tenant_id, conversation_id, owner_user_id, created_at DESC);
COMMENT ON TABLE batch.console_ai_conversation_share IS 'Console AI 同租户只读分享快照；按租户 RLS 隔离，仅允许同租户已登录成员查看 max_turn_no 之前的历史轮次，支持到期自动失效与主动撤销。';
COMMENT ON COLUMN batch.console_ai_conversation_share.share_token IS '256 位密码学随机 URL 安全分享令牌。';
COMMENT ON COLUMN batch.console_ai_conversation_share.max_turn_no IS '创建分享时的最大轮次边界，防止创建者后续追加的私有提问泄露到历史分享链接。';
COMMENT ON COLUMN batch.console_ai_conversation_share.revoked_at IS '主动撤销时间；非空后分享链接立即失效。';

CREATE TABLE batch.console_ai_turn (
    id bigint GENERATED BY DEFAULT AS IDENTITY,
    tenant_id character varying(64) NOT NULL,
    conversation_id character varying(128) NOT NULL,
    turn_no bigint NOT NULL,
    context_version character varying(32) NOT NULL,
    prompt_text text NOT NULL,
    response_text text,
    turn_status character varying(16) DEFAULT 'IN_PROGRESS'::character varying NOT NULL,
    prompt_decision character varying(32),
    model_name character varying(128),
    prompt_tokens integer,
    completion_tokens integer,
    estimated_cost_usd numeric(18,8),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    completed_at timestamp with time zone,
    client_turn_id uuid,
    auth_scope character varying(32),
    resource_type character varying(32),
    resource_id character varying(64),
    CONSTRAINT console_ai_turn_pkey PRIMARY KEY (id),
    CONSTRAINT uk_console_ai_turn_sequence UNIQUE (tenant_id, conversation_id, turn_no),
    CONSTRAINT ck_console_ai_turn_auth_scope CHECK (((auth_scope IS NULL) OR (auth_scope IN ('PUBLIC', 'TENANT', 'ADMIN')))),
    CONSTRAINT ck_console_ai_turn_status CHECK ((turn_status IN ('IN_PROGRESS', 'COMPLETE', 'FAILED', 'REJECTED'))),
    CONSTRAINT ck_console_ai_turn_tokens CHECK ((((prompt_tokens IS NULL) OR (prompt_tokens >= 0)) AND ((completion_tokens IS NULL) OR (completion_tokens >= 0)) AND ((estimated_cost_usd IS NULL) OR (estimated_cost_usd >= (0)::numeric)))),
    CONSTRAINT fk_console_ai_turn_conversation FOREIGN KEY (tenant_id, conversation_id) REFERENCES batch.console_ai_conversation(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_console_ai_turn_history ON batch.console_ai_turn USING btree (tenant_id, conversation_id, turn_no DESC);
CREATE UNIQUE INDEX uk_console_ai_turn_client_id ON batch.console_ai_turn USING btree (tenant_id, client_turn_id) WHERE (client_turn_id IS NOT NULL);
COMMENT ON TABLE batch.console_ai_turn IS 'Console AI 对话轮次，仅会话持久化显式开启时保存 prompt/response；页面上下文正文不写入本表。';
COMMENT ON COLUMN batch.console_ai_turn.context_version IS '本轮请求采用的页面上下文契约版本。';
COMMENT ON COLUMN batch.console_ai_turn.turn_status IS '对话轮次状态：IN_PROGRESS、COMPLETE、FAILED 或 REJECTED。';
COMMENT ON COLUMN batch.console_ai_turn.model_name IS '处理本轮请求的模型名称；未完成或未调用模型时为空。';
COMMENT ON COLUMN batch.console_ai_turn.auth_scope IS '轮次最小授权来源范围（PUBLIC=公开帮助文档，TENANT=同租户普通业务，ADMIN=管理员专属诊断；NULL 表示历史未标记轮次，非管理员读取时 fail-closed）。';
COMMENT ON COLUMN batch.console_ai_turn.resource_type IS '轮次绑定的白名单业务对象类型（WORKFLOW_RUN / JOB_INSTANCE / DEAD_LETTER），用于读取历史与分享时二次复核对象可见性。';
COMMENT ON COLUMN batch.console_ai_turn.resource_id IS '轮次绑定的业务对象 ID（仅服务端授权复核使用，不直接外发外部模型）。';

CREATE TABLE batch.console_ai_attachment (
    tenant_id character varying(64) NOT NULL,
    id uuid NOT NULL,
    owner_user_id character varying(64) NOT NULL,
    client_attachment_id uuid NOT NULL,
    input_sha256 character varying(64) NOT NULL,
    object_key character varying(256) NOT NULL,
    media_type character varying(32),
    byte_size bigint,
    width integer,
    height integer,
    status character varying(16) DEFAULT 'UPLOADING'::character varying NOT NULL,
    conversation_id character varying(128),
    turn_no bigint,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    CONSTRAINT pk_console_ai_attachment PRIMARY KEY (tenant_id, id),
    CONSTRAINT uk_console_ai_attachment_client UNIQUE (tenant_id, owner_user_id, client_attachment_id),
    CONSTRAINT uk_console_ai_attachment_object UNIQUE (object_key),
    CONSTRAINT ck_console_ai_attachment_binding CHECK (((((status)::text = 'BOUND'::text) AND (conversation_id IS NOT NULL) AND (turn_no IS NOT NULL)) OR (((status)::text <> 'BOUND'::text) AND (conversation_id IS NULL) AND (turn_no IS NULL)))),
    CONSTRAINT ck_console_ai_attachment_size CHECK (((byte_size > 0) AND (((status)::text = 'UPLOADING'::text) OR ((width > 0) AND (height > 0) AND (media_type IN ('image/png', 'image/jpeg')))))),
    CONSTRAINT ck_console_ai_attachment_status CHECK ((status IN ('UPLOADING', 'DRAFT', 'BOUND'))),
    CONSTRAINT fk_console_ai_attachment_turn FOREIGN KEY (tenant_id, conversation_id, turn_no) REFERENCES batch.console_ai_turn(tenant_id, conversation_id, turn_no) ON DELETE CASCADE
);
CREATE INDEX idx_console_ai_attachment_expiry ON batch.console_ai_attachment USING btree (tenant_id, expires_at);
CREATE INDEX idx_console_ai_attachment_turn ON batch.console_ai_attachment USING btree (tenant_id, conversation_id, turn_no);
COMMENT ON TABLE batch.console_ai_attachment IS 'AI 会话私有附件元数据；对象正文存放在隔离的对象存储空间';
COMMENT ON COLUMN batch.console_ai_attachment.media_type IS '归一化后允许发送给模型的媒体类型，目前仅支持 image/png 和 image/jpeg';
COMMENT ON COLUMN batch.console_ai_attachment.status IS '附件生命周期状态：UPLOADING 上传中、DRAFT 待绑定、BOUND 已绑定到会话轮次';
