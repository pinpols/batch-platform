-- =========================================================
-- V8 - 作业/工作流监控策略、告警事件、通知渠道、Webhook 与终端推送
-- 说明：依赖 V3–V7；覆盖 SLA/失败监控策略、告警路由与回执、通知/Webhook 投递与 Web Push 意图账本。
-- 范围：共 18 张基表（由 V1–V406 全量结构基线等价收口，后续变更请递增 V13+）
-- =========================================================

CREATE SEQUENCE batch.alert_escalation_notification_outbox_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.alert_escalation_notification_outbox (
    id bigint DEFAULT nextval('batch.alert_escalation_notification_outbox_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    alert_event_id bigint NOT NULL,
    escalation_tier integer NOT NULL,
    stream character varying(64) NOT NULL,
    event_type character varying(64) NOT NULL,
    payload_json jsonb NOT NULL,
    publish_status character varying(32) DEFAULT 'NEW'::character varying NOT NULL,
    attempt_count integer DEFAULT 0 NOT NULL,
    next_publish_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_error character varying(1024),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    claim_token uuid,
    CONSTRAINT alert_escalation_notification_outbox_pkey PRIMARY KEY (id),
    CONSTRAINT uk_alert_escalation_notification_outbox UNIQUE (tenant_id, alert_event_id, escalation_tier),
    CONSTRAINT ck_alert_escalation_notification_outbox_attempt CHECK ((attempt_count >= 0)),
    CONSTRAINT ck_alert_escalation_notification_outbox_status CHECK ((publish_status IN ('NEW', 'PUBLISHING', 'PUBLISHED', 'FAILED', 'GIVE_UP'))),
    CONSTRAINT ck_alert_escalation_notification_outbox_tier CHECK ((escalation_tier > 0))
);
ALTER SEQUENCE batch.alert_escalation_notification_outbox_id_seq OWNED BY batch.alert_escalation_notification_outbox.id;
CREATE INDEX idx_alert_escalation_notification_outbox_poll ON batch.alert_escalation_notification_outbox USING btree (publish_status, next_publish_at, id);
COMMENT ON TABLE batch.alert_escalation_notification_outbox IS '告警升级通知 Outbox；与 escalation_notified_tier 水位线同事务写入，再异步投递 Console 通知链路。';
COMMENT ON COLUMN batch.alert_escalation_notification_outbox.alert_event_id IS '对应 batch.alert_event.id。';
COMMENT ON COLUMN batch.alert_escalation_notification_outbox.escalation_tier IS '本次已获得 CAS 所有权的升级层级。';
COMMENT ON COLUMN batch.alert_escalation_notification_outbox.event_type IS '投递到 Console 通知链路的事件类型，当前为 ALERT_ESCALATED。';
COMMENT ON COLUMN batch.alert_escalation_notification_outbox.payload_json IS 'ALERT_ESCALATED 通知载荷 JSON。';
COMMENT ON COLUMN batch.alert_escalation_notification_outbox.publish_status IS '发布状态机：NEW、PUBLISHING、PUBLISHED、FAILED、GIVE_UP。';
COMMENT ON COLUMN batch.alert_escalation_notification_outbox.claim_token IS '本轮发布者凭据；领取时生成，状态复位与成功/失败/放弃回写必须匹配。';

CREATE SEQUENCE batch.alert_event_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.alert_event (
    id bigint DEFAULT nextval('batch.alert_event_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    service_name character varying(64) NOT NULL,
    alert_type character varying(64) NOT NULL,
    severity character varying(16) NOT NULL,
    title character varying(512) NOT NULL,
    detail_json jsonb,
    dedup_fingerprint character varying(128) NOT NULL,
    occurrence_count integer DEFAULT 1 NOT NULL,
    first_seen_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_seen_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    trace_id character varying(128),
    status character varying(32) DEFAULT 'OPEN'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    escalation_tier integer DEFAULT 0 NOT NULL,
    escalated_at timestamp with time zone,
    escalation_notified_tier integer DEFAULT 0 NOT NULL,
    closed_at timestamp with time zone,
    close_reason character varying(32),
    am_last_reemit_at timestamp with time zone,
    CONSTRAINT alert_event_pkey PRIMARY KEY (id),
    CONSTRAINT uk_alert_event_dedup UNIQUE (tenant_id, dedup_fingerprint),
    CONSTRAINT ck_alert_event_occurrence CHECK ((occurrence_count > 0)),
    CONSTRAINT ck_alert_event_severity CHECK ((severity IN ('INFO', 'WARN', 'ERROR', 'CRITICAL'))),
    CONSTRAINT ck_alert_event_status CHECK ((status IN ('OPEN', 'ACKED', 'SUPPRESSED', 'CLOSED')))
);
ALTER SEQUENCE batch.alert_event_id_seq OWNED BY batch.alert_event.id;
CREATE INDEX idx_alert_event_escalation_notify ON batch.alert_event USING btree (escalation_tier, escalation_notified_tier) WHERE ((status)::text = 'OPEN'::text);
CREATE INDEX idx_alert_event_escalation_scan ON batch.alert_event USING btree (last_seen_at) WHERE ((status)::text = 'OPEN'::text);
CREATE INDEX idx_alert_event_tenant_last_seen ON batch.alert_event USING btree (tenant_id, last_seen_at DESC);
CREATE INDEX idx_alert_event_type_severity ON batch.alert_event USING btree (tenant_id, alert_type, severity);
COMMENT ON TABLE batch.alert_event IS '告警事件权威记录；去重、升级、路由和通知均以此为输入。';
COMMENT ON COLUMN batch.alert_event.alert_type IS '告警类型。';
COMMENT ON COLUMN batch.alert_event.detail_json IS '告警详情 JSON。';
COMMENT ON COLUMN batch.alert_event.dedup_fingerprint IS '告警去重指纹。';
COMMENT ON COLUMN batch.alert_event.trace_id IS '关联运行链路标识。';
COMMENT ON COLUMN batch.alert_event.status IS '告警生命周期状态。';
COMMENT ON COLUMN batch.alert_event.closed_at IS '本次关闭意图的数据库时刻；历史空值不自动制造恢复通知。';
COMMENT ON COLUMN batch.alert_event.close_reason IS '关闭原因：MANUAL 为人工关闭，RECOVERED 为当前违约恢复，POLICY_DISABLED 为规则主动撤销。';
COMMENT ON COLUMN batch.alert_event.am_last_reemit_at IS '最近一次周期重发尝试时刻，仅用于公平轮询，不表示最终渠道送达。';

CREATE SEQUENCE batch.alert_routing_config_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.alert_routing_config (
    id bigint DEFAULT nextval('batch.alert_routing_config_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    route_code character varying(128) NOT NULL,
    route_name character varying(256) NOT NULL,
    team character varying(128) NOT NULL,
    alert_group character varying(128) NOT NULL,
    severity character varying(16) NOT NULL,
    receiver character varying(256) NOT NULL,
    group_by character varying(512),
    group_wait_seconds integer DEFAULT 30 NOT NULL,
    group_interval_seconds integer DEFAULT 300 NOT NULL,
    repeat_interval_seconds integer DEFAULT 3600 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(1024),
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    is_deleted boolean DEFAULT false NOT NULL,
    CONSTRAINT alert_routing_config_pkey PRIMARY KEY (id),
    CONSTRAINT uk_alert_routing_config UNIQUE (tenant_id, route_code),
    CONSTRAINT ck_alert_routing_severity CHECK ((severity IN ('INFO', 'WARN', 'ERROR', 'CRITICAL')))
);
ALTER SEQUENCE batch.alert_routing_config_id_seq OWNED BY batch.alert_routing_config.id;
CREATE INDEX idx_alert_routing_config_active ON batch.alert_routing_config USING btree (tenant_id, route_code) WHERE (is_deleted = false);
CREATE INDEX idx_alert_routing_config_team ON batch.alert_routing_config USING btree (tenant_id, team);
CREATE INDEX idx_alert_routing_config_tenant ON batch.alert_routing_config USING btree (tenant_id);
CREATE INDEX idx_alert_routing_tenant_id_desc ON batch.alert_routing_config USING btree (tenant_id, id DESC);
COMMENT ON TABLE batch.alert_routing_config IS '告警路由和聚合配置；决定接收者、静默与重复通知。';
COMMENT ON COLUMN batch.alert_routing_config.group_interval_seconds IS '同组告警聚合窗口秒数。';
COMMENT ON COLUMN batch.alert_routing_config.repeat_interval_seconds IS '未恢复告警重复通知间隔秒数。';
COMMENT ON COLUMN batch.alert_routing_config.is_deleted IS '软删除标记(同上); recreate 同 route_code 走 upsert 自动复活';

CREATE SEQUENCE batch.console_push_approval_notification_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.console_push_approval_notification (
    id bigint DEFAULT nextval('batch.console_push_approval_notification_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    approval_no character varying(128) NOT NULL,
    notified_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT console_push_approval_notification_pkey PRIMARY KEY (id),
    CONSTRAINT uq_console_push_approval_notification UNIQUE (tenant_id, approval_no)
);
ALTER SEQUENCE batch.console_push_approval_notification_id_seq OWNED BY batch.console_push_approval_notification.id;
CREATE INDEX idx_console_push_approval_notification_notified_at ON batch.console_push_approval_notification USING btree (notified_at);
COMMENT ON TABLE batch.console_push_approval_notification IS '审批待办的 Console Push 投递记录。';

CREATE SEQUENCE batch.console_push_subscription_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.console_push_subscription (
    id bigint DEFAULT nextval('batch.console_push_subscription_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    username character varying(128) NOT NULL,
    endpoint text NOT NULL,
    p256dh_key text NOT NULL,
    auth_secret text NOT NULL,
    user_agent character varying(512),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    last_pushed_at timestamp with time zone,
    last_seen_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT console_push_subscription_pkey PRIMARY KEY (id),
    CONSTRAINT uq_console_push_subscription UNIQUE (tenant_id, username, endpoint)
);
ALTER SEQUENCE batch.console_push_subscription_id_seq OWNED BY batch.console_push_subscription.id;
CREATE INDEX idx_console_push_sub_endpoint ON batch.console_push_subscription USING btree (endpoint);
CREATE INDEX idx_console_push_sub_tenant_user ON batch.console_push_subscription USING btree (tenant_id, username);
COMMENT ON TABLE batch.console_push_subscription IS 'Console PWA Web Push 订阅；保存浏览器端点和加密公钥。';
COMMENT ON COLUMN batch.console_push_subscription.endpoint IS '浏览器推送服务 URL — Apple/Google/Mozilla 不同;Apple 是 web.push.apple.com/...';
COMMENT ON COLUMN batch.console_push_subscription.p256dh_key IS 'ECDH P-256 公钥(base64-url),用于加密 payload;前端 PushSubscription.keys.p256dh';
COMMENT ON COLUMN batch.console_push_subscription.auth_secret IS '消息认证密钥(base64-url);前端 PushSubscription.keys.auth';

CREATE SEQUENCE batch.event_delivery_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.event_delivery_log (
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
    CONSTRAINT event_delivery_log_pkey PRIMARY KEY (id),
    CONSTRAINT ck_event_delivery_status CHECK ((delivery_status IN ('PUBLISHED', 'FAILED', 'GIVE_UP'))),
    CONSTRAINT fk_event_delivery_log_outbox_event_reference FOREIGN KEY (tenant_id, outbox_event_id, outbox_event_created_at) REFERENCES batch.outbox_event(tenant_id, id, created_at)
);
ALTER SEQUENCE batch.event_delivery_log_id_seq OWNED BY batch.event_delivery_log.id;
CREATE INDEX idx_event_delivery_log_outbox_event_id ON batch.event_delivery_log USING btree (outbox_event_id);
CREATE INDEX idx_event_delivery_log_outbox_reference ON batch.event_delivery_log USING btree (tenant_id, outbox_event_id, outbox_event_created_at);
CREATE INDEX idx_event_delivery_log_outbox_tenant ON batch.event_delivery_log USING btree (outbox_event_id, tenant_id);
CREATE INDEX idx_event_delivery_log_tenant_id_desc ON batch.event_delivery_log USING btree (tenant_id, id DESC);
CREATE INDEX idx_event_delivery_log_tenant_status ON batch.event_delivery_log USING btree (tenant_id, delivery_status, created_at DESC);
CREATE INDEX idx_event_delivery_log_trace_id ON batch.event_delivery_log USING btree (trace_id);
COMMENT ON TABLE batch.event_delivery_log IS 'Outbox 事件投递明细；用于消费者和 Topic 投递诊断。';
COMMENT ON COLUMN batch.event_delivery_log.event_type IS '投递事件类型。';
COMMENT ON COLUMN batch.event_delivery_log.event_key IS '投递事件幂等键。';
COMMENT ON COLUMN batch.event_delivery_log.delivery_status IS '投递状态。';
COMMENT ON COLUMN batch.event_delivery_log.delivery_summary IS '投递结果摘要 JSON。';
COMMENT ON COLUMN batch.event_delivery_log.trace_id IS '投递链路标识。';
COMMENT ON COLUMN batch.event_delivery_log.error_key IS '同 job_task.error_key';
COMMENT ON COLUMN batch.event_delivery_log.error_args IS '同 job_task.error_args';
COMMENT ON COLUMN batch.event_delivery_log.outbox_event_created_at IS '被引用 Outbox 事件的分区身份；属于 fk_event_delivery_log_outbox_event_reference 的组成部分。';

CREATE SEQUENCE batch.event_outbox_retry_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.event_outbox_retry (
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
    CONSTRAINT event_outbox_retry_pkey PRIMARY KEY (id),
    CONSTRAINT ck_event_outbox_retry_status CHECK ((retry_status IN ('WAITING', 'RUNNING', 'SUCCESS', 'FAILED', 'EXHAUSTED', 'CANCELLED'))),
    CONSTRAINT fk_event_outbox_retry_outbox_event_reference FOREIGN KEY (tenant_id, outbox_event_id, outbox_event_created_at) REFERENCES batch.outbox_event(tenant_id, id, created_at)
);
ALTER SEQUENCE batch.event_outbox_retry_id_seq OWNED BY batch.event_outbox_retry.id;
CREATE INDEX idx_event_outbox_retry_outbox_reference ON batch.event_outbox_retry USING btree (tenant_id, outbox_event_id, outbox_event_created_at);
CREATE INDEX idx_event_outbox_retry_outbox_tenant ON batch.event_outbox_retry USING btree (outbox_event_id, tenant_id);
CREATE INDEX idx_event_outbox_retry_tenant_id_desc ON batch.event_outbox_retry USING btree (tenant_id, id DESC);
CREATE INDEX idx_event_outbox_retry_tenant_status ON batch.event_outbox_retry USING btree (tenant_id, retry_status, created_at DESC);
COMMENT ON TABLE batch.event_outbox_retry IS 'Outbox 发布失败重试计划。';
COMMENT ON COLUMN batch.event_outbox_retry.retry_attempt IS '当前 Outbox 重试次数。';
COMMENT ON COLUMN batch.event_outbox_retry.retry_status IS 'Outbox 重试状态。';
COMMENT ON COLUMN batch.event_outbox_retry.retry_reason IS '本次重试原因。';
COMMENT ON COLUMN batch.event_outbox_retry.next_retry_at IS '下一次允许发布重试的时点。';
COMMENT ON COLUMN batch.event_outbox_retry.trace_id IS 'Outbox 重试链路标识。';
COMMENT ON COLUMN batch.event_outbox_retry.outbox_event_created_at IS '被引用 Outbox 事件的分区身份；属于 fk_event_outbox_retry_outbox_event_reference 的组成部分。';

CREATE TABLE batch.job_monitoring_alert_claim (
    tenant_id character varying(64) NOT NULL,
    job_instance_id bigint NOT NULL,
    violation_type character varying(32) NOT NULL,
    claimed_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_job_monitoring_alert_claim PRIMARY KEY (tenant_id, job_instance_id, violation_type),
    CONSTRAINT ck_job_monitoring_alert_claim_type CHECK ((violation_type IN ('RUNNING_TOO_LONG', 'NOT_STARTED', 'COMPLETED_LATE', 'NOT_COMPLETED_BY_DEADLINE', 'FAILED_PARTITION')))
);
COMMENT ON TABLE batch.job_monitoring_alert_claim IS '异步作业监控告警的幂等 claim；与 job_instance 生命周期写入隔离。';
COMMENT ON COLUMN batch.job_monitoring_alert_claim.violation_type IS '告警违规类型；与租户和作业实例共同构成幂等 claim 主键。';

CREATE SEQUENCE batch.job_monitoring_policy_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.job_monitoring_policy (
    id bigint DEFAULT nextval('batch.job_monitoring_policy_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_definition_id bigint NOT NULL,
    soft_runtime_seconds integer DEFAULT 0 NOT NULL,
    start_grace_seconds integer DEFAULT 0 NOT NULL,
    completion_deadline_seconds integer DEFAULT 0 NOT NULL,
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    completion_deadline_updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    soft_runtime_severity character varying(16) DEFAULT 'WARN'::character varying NOT NULL,
    start_grace_severity character varying(16) DEFAULT 'WARN'::character varying NOT NULL,
    completion_deadline_severity character varying(16) DEFAULT 'WARN'::character varying NOT NULL,
    completion_deadline_local_time time without time zone,
    completion_deadline_day_offset smallint DEFAULT 0 NOT NULL,
    dependency_completion_window_seconds integer DEFAULT 0 NOT NULL,
    soft_runtime_updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    start_grace_updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT job_monitoring_policy_pkey PRIMARY KEY (id),
    CONSTRAINT uk_job_monitoring_policy_tenant_definition UNIQUE (tenant_id, job_definition_id),
    CONSTRAINT ck_job_monitoring_policy_completion_day_offset CHECK (((completion_deadline_day_offset >= 0) AND (completion_deadline_day_offset <= 1))),
    CONSTRAINT ck_job_monitoring_policy_completion_deadline CHECK ((completion_deadline_seconds >= 0)),
    CONSTRAINT ck_job_monitoring_policy_completion_deadline_severity CHECK ((completion_deadline_severity IN ('WARN', 'ERROR', 'CRITICAL'))),
    CONSTRAINT ck_job_monitoring_policy_dependency_completion_window CHECK ((dependency_completion_window_seconds >= 0)),
    CONSTRAINT ck_job_monitoring_policy_soft_runtime CHECK ((soft_runtime_seconds >= 0)),
    CONSTRAINT ck_job_monitoring_policy_soft_runtime_severity CHECK ((soft_runtime_severity IN ('WARN', 'ERROR', 'CRITICAL'))),
    CONSTRAINT ck_job_monitoring_policy_start_grace CHECK ((start_grace_seconds >= 0)),
    CONSTRAINT ck_job_monitoring_policy_start_grace_severity CHECK ((start_grace_severity IN ('WARN', 'ERROR', 'CRITICAL'))),
    CONSTRAINT fk_job_monitoring_policy_job_definition_tenant FOREIGN KEY (tenant_id, job_definition_id) REFERENCES batch.job_definition(tenant_id, id) ON DELETE CASCADE
);
ALTER SEQUENCE batch.job_monitoring_policy_id_seq OWNED BY batch.job_monitoring_policy.id;
COMMENT ON TABLE batch.job_monitoring_policy IS '按租户配置的作业监控阈值。零表示关闭对应监控；硬执行超时仍由 job_definition.timeout_seconds 控制。';
COMMENT ON COLUMN batch.job_monitoring_policy.soft_runtime_seconds IS '运行耗时告警阈值；触发告警不会中断作业执行。';
COMMENT ON COLUMN batch.job_monitoring_policy.start_grace_seconds IS '从计划触发时刻到 Worker 启动的允许延迟；仅实例具有 scheduledAt 时适用。';
COMMENT ON COLUMN batch.job_monitoring_policy.completion_deadline_seconds IS '为兼容旧配置而保留的已弃用字段；定时作业未按时完成告警已改用 completion_deadline_local_time 和 completion_deadline_day_offset。现有秒数值不会自动转换。';
COMMENT ON COLUMN batch.job_monitoring_policy.completion_deadline_updated_at IS '完成期限策略最近一次变更时间；普通作业编辑和其他监控阈值变更不会重置完成过晚的基准。';
COMMENT ON COLUMN batch.job_monitoring_policy.soft_runtime_severity IS '运行时长软阈值违规告警级别；默认 WARN 以保持现有行为。';
COMMENT ON COLUMN batch.job_monitoring_policy.start_grace_severity IS '定时作业错过启动宽限期时使用的告警级别。';
COMMENT ON COLUMN batch.job_monitoring_policy.completion_deadline_severity IS '作业晚于配置截止时间完成时使用的告警级别。';
COMMENT ON COLUMN batch.job_monitoring_policy.completion_deadline_local_time IS '定时作业的本地完成截止时刻，按 job_definition.timezone 解释；NULL 表示关闭此定时作业告警。';
COMMENT ON COLUMN batch.job_monitoring_policy.completion_deadline_day_offset IS '本地完成截止日期相对计划触发日的日历日偏移：0 表示当天，1 表示次日。';
COMMENT ON COLUMN batch.job_monitoring_policy.dependency_completion_window_seconds IS '依赖作业从上游 EFFECTIVE 就绪时刻起允许的最长完成秒数；零表示关闭此规则。';
COMMENT ON COLUMN batch.job_monitoring_policy.soft_runtime_updated_at IS '运行耗时阈值最近生效时刻；仅阈值改变时刷新，严重级别和其他规则编辑不重置。';
COMMENT ON COLUMN batch.job_monitoring_policy.start_grace_updated_at IS '启动宽限阈值最近生效时刻；不补报此前已完成的启动行为。';

CREATE SEQUENCE batch.notification_channel_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.notification_channel (
    id bigint DEFAULT nextval('batch.notification_channel_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    channel_code character varying(64) NOT NULL,
    channel_name character varying(128) NOT NULL,
    channel_type character varying(32) NOT NULL,
    config_json jsonb DEFAULT '{}'::jsonb NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    is_deleted boolean DEFAULT false NOT NULL,
    CONSTRAINT notification_channel_pkey PRIMARY KEY (id),
    CONSTRAINT uk_notification_channel_tenant_code UNIQUE (tenant_id, channel_code),
    CONSTRAINT ck_notification_channel_type CHECK ((channel_type IN ('EMAIL', 'DINGTALK', 'WECOM', 'WEBHOOK', 'SMS')))
);
ALTER SEQUENCE batch.notification_channel_id_seq OWNED BY batch.notification_channel.id;
CREATE INDEX idx_notification_channel_active ON batch.notification_channel USING btree (tenant_id, channel_code) WHERE (is_deleted = false);
COMMENT ON TABLE batch.notification_channel IS '通知通道配置；敏感凭据只能使用引用或加密载荷。';
COMMENT ON COLUMN batch.notification_channel.channel_type IS '通知协议或渠道类型。';
COMMENT ON COLUMN batch.notification_channel.config_json IS '通道配置 JSON；敏感值必须加密或引用化。';
COMMENT ON COLUMN batch.notification_channel.is_deleted IS '软删除标记(同上); recreate 同 channel_code 走 upsert 自动复活';

CREATE SEQUENCE batch.webhook_subscription_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.webhook_subscription (
    id bigint DEFAULT nextval('batch.webhook_subscription_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    name character varying(128) NOT NULL,
    callback_url character varying(1024) NOT NULL,
    event_types character varying(512) NOT NULL,
    secret character varying(256),
    enabled boolean DEFAULT true NOT NULL,
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    is_deleted boolean DEFAULT false NOT NULL,
    CONSTRAINT webhook_subscription_pkey PRIMARY KEY (id),
    CONSTRAINT uk_webhook_subscription_tenant_name UNIQUE (tenant_id, name)
);
ALTER SEQUENCE batch.webhook_subscription_id_seq OWNED BY batch.webhook_subscription.id;
CREATE INDEX idx_webhook_subscription_active ON batch.webhook_subscription USING btree (tenant_id, name) WHERE (is_deleted = false);
CREATE UNIQUE INDEX uq_webhook_subscription_tenant_id_id ON batch.webhook_subscription USING btree (tenant_id, id);
COMMENT ON TABLE batch.webhook_subscription IS 'Webhook 订阅配置；回调端点经过 SSRF 安全校验。';
COMMENT ON COLUMN batch.webhook_subscription.callback_url IS 'Webhook 回调地址；写入前必须经过 SSRF 校验。';
COMMENT ON COLUMN batch.webhook_subscription.event_types IS '订阅的事件类型集合。';
COMMENT ON COLUMN batch.webhook_subscription.secret IS 'Webhook 签名密钥的受保护值或引用。';
COMMENT ON COLUMN batch.webhook_subscription.is_deleted IS '软删除标记(同上); recreate 同 name 走 upsert 自动复活';

CREATE TABLE batch.workflow_monitoring_policy (
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    soft_runtime_seconds integer DEFAULT 0 NOT NULL,
    soft_runtime_severity character varying(16) DEFAULT 'WARN'::character varying NOT NULL,
    start_grace_seconds integer DEFAULT 0 NOT NULL,
    start_grace_severity character varying(16) DEFAULT 'WARN'::character varying NOT NULL,
    completion_deadline_local_time time without time zone,
    completion_deadline_day_offset integer DEFAULT 0 NOT NULL,
    completion_deadline_severity character varying(16) DEFAULT 'WARN'::character varying NOT NULL,
    policy_effective_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_workflow_monitoring_policy PRIMARY KEY (tenant_id, workflow_definition_id),
    CONSTRAINT ck_workflow_monitoring_policy_severities CHECK (((soft_runtime_severity IN ('WARN', 'ERROR', 'CRITICAL')) AND (start_grace_severity IN ('WARN', 'ERROR', 'CRITICAL')) AND (completion_deadline_severity IN ('WARN', 'ERROR', 'CRITICAL')))),
    CONSTRAINT ck_workflow_monitoring_policy_thresholds CHECK (((soft_runtime_seconds >= 0) AND (start_grace_seconds >= 0) AND (completion_deadline_day_offset = ANY (ARRAY[0, 1])))),
    CONSTRAINT fk_workflow_monitoring_policy_definition FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id) ON DELETE CASCADE
);
COMMENT ON TABLE batch.workflow_monitoring_policy IS 'Workflow 根运行的软时限策略；不改变运行状态或硬超时，不继承为子 Job 策略。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.tenant_id IS '策略所属租户。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.workflow_definition_id IS '同租户 Workflow 定义身份。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.soft_runtime_seconds IS '根运行开始后允许的总耗时秒数，包含编排等待；零为关闭。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.soft_runtime_severity IS '根运行耗时超限的告警级别。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.start_grace_seconds IS '真实计划或就绪资格时刻后的启动宽限秒数；零为关闭。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.start_grace_severity IS '根运行开始过晚的告警级别。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.completion_deadline_local_time IS '按 Workflow 时区解释的最晚完成钟点；空为关闭。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.completion_deadline_day_offset IS '最晚完成日相对计划触发日的偏移，零为当日，一为次日。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.completion_deadline_severity IS '根运行完成过晚的告警级别。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.policy_effective_at IS '阈值或截止策略最近生效时刻；不补报此前已结束的历史运行。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.created_at IS '策略首次保存时刻。';
COMMENT ON COLUMN batch.workflow_monitoring_policy.updated_at IS '策略最近保存时刻。';

CREATE TABLE batch.workflow_terminal_notification_receipt (
    tenant_id character varying(64) NOT NULL,
    event_key character varying(256) NOT NULL,
    payload_json jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT workflow_terminal_notification_receipt_pkey PRIMARY KEY (tenant_id, event_key)
);
CREATE INDEX idx_terminal_notification_receipt_archive_candidate ON batch.workflow_terminal_notification_receipt USING btree (tenant_id, created_at, event_key);
COMMENT ON TABLE batch.workflow_terminal_notification_receipt IS 'Workflow 终态通知消费回执；与收件人待投递记录同事务提交，重投不重新展开订阅。';
COMMENT ON COLUMN batch.workflow_terminal_notification_receipt.tenant_id IS '事件所属租户。';
COMMENT ON COLUMN batch.workflow_terminal_notification_receipt.event_key IS '稳定的租户/WorkflowRun/terminal 事件身份。';
COMMENT ON COLUMN batch.workflow_terminal_notification_receipt.payload_json IS '首次消费的不可变终态载荷。';
COMMENT ON COLUMN batch.workflow_terminal_notification_receipt.created_at IS '首次消费提交时间。';

CREATE TABLE batch.alert_notification_receipt (
    tenant_id character varying(64) NOT NULL,
    dedup_fingerprint character varying(128) NOT NULL,
    receiver_code character varying(128) NOT NULL,
    firing_delivered_at timestamp with time zone,
    resolved_delivered_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_alert_notification_receipt PRIMARY KEY (tenant_id, dedup_fingerprint, receiver_code),
    CONSTRAINT ck_alert_notification_receipt_delivered CHECK (((firing_delivered_at IS NOT NULL) OR (resolved_delivered_at IS NOT NULL))),
    CONSTRAINT fk_alert_notification_receipt_event FOREIGN KEY (tenant_id, dedup_fingerprint) REFERENCES batch.alert_event(tenant_id, dedup_fingerprint) ON DELETE CASCADE
);
COMMENT ON TABLE batch.alert_notification_receipt IS '告警最终通知成功回执；保留每个实体和接收渠道的发生/恢复证据，跟随原告警删除。';
COMMENT ON COLUMN batch.alert_notification_receipt.tenant_id IS '通知所属租户，与原告警复合外键绑定。';
COMMENT ON COLUMN batch.alert_notification_receipt.dedup_fingerprint IS '原告警的稳定去重指纹，不使用 Alertmanager 自身的指纹替代。';
COMMENT ON COLUMN batch.alert_notification_receipt.receiver_code IS '已成功投递的 Alertmanager 接收渠道。';
COMMENT ON COLUMN batch.alert_notification_receipt.firing_delivered_at IS '发生通知首次明确成功的数据库时刻，空表示尚无送达证据。';
COMMENT ON COLUMN batch.alert_notification_receipt.resolved_delivered_at IS '恢复通知最近一次明确成功的数据库时刻，与发生回执分别保存。';
COMMENT ON COLUMN batch.alert_notification_receipt.created_at IS '首条成功回执的写入时刻。';
COMMENT ON COLUMN batch.alert_notification_receipt.updated_at IS '最近成功回执的写入时刻。';

CREATE SEQUENCE batch.subscription_rule_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.subscription_rule (
    id bigint DEFAULT nextval('batch.subscription_rule_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    rule_name character varying(128) NOT NULL,
    channel_code character varying(64) NOT NULL,
    event_types character varying(512) NOT NULL,
    severity_filter character varying(128),
    job_code_filter character varying(512),
    enabled boolean DEFAULT true NOT NULL,
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT subscription_rule_pkey PRIMARY KEY (id),
    CONSTRAINT uk_subscription_rule_tenant_name UNIQUE (tenant_id, rule_name),
    CONSTRAINT fk_subscription_rule_channel_tenant FOREIGN KEY (tenant_id, channel_code) REFERENCES batch.notification_channel(tenant_id, channel_code) ON DELETE RESTRICT
);
ALTER SEQUENCE batch.subscription_rule_id_seq OWNED BY batch.subscription_rule.id;
CREATE INDEX idx_subscription_rule_tenant_channel ON batch.subscription_rule USING btree (tenant_id, channel_code);
COMMENT ON TABLE batch.subscription_rule IS '通知订阅规则；按事件、级别和作业筛选通知。';
COMMENT ON COLUMN batch.subscription_rule.event_types IS '订阅的事件类型集合。';

CREATE SEQUENCE batch.console_push_job_delivery_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.console_push_job_delivery (
    id bigint DEFAULT nextval('batch.console_push_job_delivery_id_seq'::regclass) NOT NULL,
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
    CONSTRAINT console_push_job_delivery_pkey PRIMARY KEY (id),
    CONSTRAINT uq_job_push_recipient UNIQUE NULLS NOT DISTINCT (tenant_id, terminal_event_key, subscription_id),
    CONSTRAINT ck_job_push_claim CHECK (((delivery_claim_token IS NULL) = (delivery_claim_until IS NULL))),
    CONSTRAINT ck_job_push_record CHECK (((((record_type)::text = 'DECISION'::text) AND (subscription_id IS NULL) AND (subscription_fingerprint IS NULL) AND (decision IS NOT NULL) AND (delivery_status IS NULL)) OR (((record_type)::text = 'DEVICE'::text) AND (subscription_id IS NOT NULL) AND (subscription_id > 0) AND (subscription_fingerprint IS NOT NULL) AND (length((subscription_fingerprint)::text) = 64) AND (operator_id IS NOT NULL) AND (length((operator_id)::text) > 0) AND (decision IS NULL) AND (delivery_status IS NOT NULL)))),
    CONSTRAINT console_push_job_delivery_attempt_check CHECK ((attempt >= 0)),
    CONSTRAINT console_push_job_delivery_decision_check CHECK ((decision IN ('DISABLED', 'DRY_RUN', 'NO_OPERATOR', 'NO_SUBSCRIPTIONS', 'QUEUED'))),
    CONSTRAINT console_push_job_delivery_delivery_status_check CHECK ((delivery_status IN ('PENDING', 'IN_FLIGHT', 'ACCEPTED', 'GONE', 'EXHAUSTED'))),
    CONSTRAINT console_push_job_delivery_record_type_check CHECK ((record_type IN ('DECISION', 'DEVICE'))),
    CONSTRAINT fk_job_push_receipt FOREIGN KEY (tenant_id, terminal_event_key) REFERENCES batch.workflow_terminal_notification_receipt(tenant_id, event_key)
);
ALTER SEQUENCE batch.console_push_job_delivery_id_seq OWNED BY batch.console_push_job_delivery.id;
CREATE INDEX idx_job_push_in_flight ON batch.console_push_job_delivery USING btree (tenant_id, delivery_claim_until, id) WHERE ((delivery_status)::text = 'IN_FLIGHT'::text);
CREATE INDEX idx_job_push_pending ON batch.console_push_job_delivery USING btree (tenant_id, next_retry_at, id) WHERE (((record_type)::text = 'DEVICE'::text) AND ((delivery_status)::text = 'PENDING'::text));
COMMENT ON TABLE batch.console_push_job_delivery IS 'Job 终态 Web Push 首次接纳决定及冻结设备投递；provider 接纳不代表浏览器已读。';
COMMENT ON COLUMN batch.console_push_job_delivery.id IS '决定或设备意图的持久身份。';
COMMENT ON COLUMN batch.console_push_job_delivery.tenant_id IS 'Job 事实与收件设备所属租户。';
COMMENT ON COLUMN batch.console_push_job_delivery.terminal_event_key IS '原 Job 终态事实键，与消费回执同租户关联。';
COMMENT ON COLUMN batch.console_push_job_delivery.job_instance_id IS '原 Job 实例身份，不代替 Workflow 根身份。';
COMMENT ON COLUMN batch.console_push_job_delivery.operator_id IS '事实中冻结的提交人；不从当前配置重新推算。';
COMMENT ON COLUMN batch.console_push_job_delivery.record_type IS '不可变首次决定或逐设备待投递意图。';
COMMENT ON COLUMN batch.console_push_job_delivery.subscription_id IS '首次选中的设备订阅；不设外键以允许用户撤销订阅且保留投递证据。';
COMMENT ON COLUMN batch.console_push_job_delivery.subscription_fingerprint IS '原 tenant/user/device/endpoint/keys 的 SHA-256 摘要，不复制设备凭据。';
COMMENT ON COLUMN batch.console_push_job_delivery.decision IS '首次接纳时的不可变开关/无目标/已排队决定；不是当前送达状态。';
COMMENT ON COLUMN batch.console_push_job_delivery.event_type IS 'Job 原终态的推送展示分类，不是新业务事件总线编码。';
COMMENT ON COLUMN batch.console_push_job_delivery.payload_json IS '首次接纳冻结的通知载荷，不含 endpoint 或设备密钥。';
COMMENT ON COLUMN batch.console_push_job_delivery.delivery_status IS '设备投递状态；ACCEPTED 只表示 provider 已接纳。';
COMMENT ON COLUMN batch.console_push_job_delivery.attempt IS '设备投递尝试次数。';
COMMENT ON COLUMN batch.console_push_job_delivery.next_retry_at IS '下次允许尝试时间，空值表示不自动重投。';
COMMENT ON COLUMN batch.console_push_job_delivery.delivery_claim_token IS '认领身份，旧执行者回写必须被围栏拒绝。';
COMMENT ON COLUMN batch.console_push_job_delivery.delivery_claim_until IS '在途认领期限，过期不代表远端未接纳。';
COMMENT ON COLUMN batch.console_push_job_delivery.http_status IS '已观察到的 provider HTTP 状态；未观察到则为空。';
COMMENT ON COLUMN batch.console_push_job_delivery.error_message IS '有界脱敏的失败/未知结果原因。';
COMMENT ON COLUMN batch.console_push_job_delivery.created_at IS '首次接纳或创建设备意图的时间。';

CREATE SEQUENCE batch.notification_delivery_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.notification_delivery_log (
    id bigint DEFAULT nextval('batch.notification_delivery_log_id_seq'::regclass) NOT NULL,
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
    CONSTRAINT notification_delivery_log_pkey PRIMARY KEY (id),
    CONSTRAINT ck_notification_delivery_status CHECK ((delivery_status IN ('PENDING', 'SUCCESS', 'FAILED', 'EXHAUSTED'))),
    CONSTRAINT fk_notification_terminal_receipt FOREIGN KEY (tenant_id, terminal_event_key) REFERENCES batch.workflow_terminal_notification_receipt(tenant_id, event_key)
);
ALTER SEQUENCE batch.notification_delivery_log_id_seq OWNED BY batch.notification_delivery_log.id;
CREATE INDEX idx_notification_delivery_log_tenant ON batch.notification_delivery_log USING btree (tenant_id, created_at DESC);
CREATE INDEX idx_notification_terminal_pending ON batch.notification_delivery_log USING btree (next_retry_at, id) WHERE ((terminal_event_key IS NOT NULL) AND (next_retry_at IS NOT NULL));
CREATE INDEX idx_notification_terminal_receipt ON batch.notification_delivery_log USING btree (tenant_id, terminal_event_key) WHERE (terminal_event_key IS NOT NULL);
CREATE UNIQUE INDEX uk_notification_terminal_recipient ON batch.notification_delivery_log USING btree (tenant_id, rule_id, terminal_event_key) WHERE (terminal_event_key IS NOT NULL);
COMMENT ON TABLE batch.notification_delivery_log IS '通知投递尝试明细。';
COMMENT ON COLUMN batch.notification_delivery_log.event_type IS '通知对应的业务事件类型。';
COMMENT ON COLUMN batch.notification_delivery_log.payload_json IS '通知渲染载荷 JSON。';
COMMENT ON COLUMN batch.notification_delivery_log.delivery_status IS '通知投递状态。';
COMMENT ON COLUMN batch.notification_delivery_log.error_key IS '同 pipeline_step_run.error_key';
COMMENT ON COLUMN batch.notification_delivery_log.error_args IS '同 pipeline_step_run.error_args';
COMMENT ON COLUMN batch.notification_delivery_log.terminal_event_key IS '可靠 Workflow 终态投递的稳定事件身份。';
COMMENT ON COLUMN batch.notification_delivery_log.next_retry_at IS '可靠终态通知下次投递时间；空值表示无需自动投递。';
COMMENT ON COLUMN batch.notification_delivery_log.delivery_claim_token IS '本轮投递认领 token，回写必须匹配。';
COMMENT ON COLUMN batch.notification_delivery_log.delivery_claim_until IS '认领租约截止时间，过期可恢复。';

CREATE SEQUENCE batch.webhook_delivery_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.webhook_delivery_log (
    id bigint DEFAULT nextval('batch.webhook_delivery_log_id_seq'::regclass) NOT NULL,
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
    CONSTRAINT webhook_delivery_log_pkey PRIMARY KEY (id),
    CONSTRAINT ck_webhook_delivery_status CHECK ((delivery_status IN ('PENDING', 'SUCCESS', 'FAILED', 'EXHAUSTED', 'GIVE_UP'))),
    CONSTRAINT fk_webhook_delivery_log_subscription_tenant FOREIGN KEY (tenant_id, subscription_id) REFERENCES batch.webhook_subscription(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_webhook_terminal_receipt FOREIGN KEY (tenant_id, terminal_event_key) REFERENCES batch.workflow_terminal_notification_receipt(tenant_id, event_key)
);
ALTER SEQUENCE batch.webhook_delivery_log_id_seq OWNED BY batch.webhook_delivery_log.id;
CREATE INDEX idx_webhook_delivery_log_legacy_retry ON batch.webhook_delivery_log USING btree (next_retry_at, id) WHERE ((terminal_event_key IS NULL) AND (next_retry_at IS NOT NULL));
CREATE INDEX idx_webhook_delivery_log_sub ON batch.webhook_delivery_log USING btree (subscription_id);
CREATE INDEX idx_webhook_delivery_log_tenant ON batch.webhook_delivery_log USING btree (tenant_id, created_at DESC);
CREATE INDEX idx_webhook_terminal_pending ON batch.webhook_delivery_log USING btree (next_retry_at, id) WHERE ((terminal_event_key IS NOT NULL) AND (next_retry_at IS NOT NULL));
CREATE INDEX idx_webhook_terminal_receipt ON batch.webhook_delivery_log USING btree (tenant_id, terminal_event_key) WHERE (terminal_event_key IS NOT NULL);
CREATE UNIQUE INDEX uk_webhook_terminal_recipient ON batch.webhook_delivery_log USING btree (tenant_id, subscription_id, terminal_event_key) WHERE (terminal_event_key IS NOT NULL);
COMMENT ON TABLE batch.webhook_delivery_log IS 'Webhook 调用尝试和重试诊断。';
COMMENT ON COLUMN batch.webhook_delivery_log.event_type IS 'Webhook 对应的业务事件类型。';
COMMENT ON COLUMN batch.webhook_delivery_log.payload_json IS 'Webhook 请求载荷 JSON。';
COMMENT ON COLUMN batch.webhook_delivery_log.http_status IS '下游 HTTP 响应状态码。';
COMMENT ON COLUMN batch.webhook_delivery_log.delivery_status IS 'Webhook 投递状态。';
COMMENT ON COLUMN batch.webhook_delivery_log.next_retry_at IS '下一次 Webhook 重试时点。';
COMMENT ON COLUMN batch.webhook_delivery_log.terminal_event_key IS '可靠 Workflow 终态投递的稳定事件身份。';
COMMENT ON COLUMN batch.webhook_delivery_log.delivery_claim_token IS '本轮投递认领 token，回写必须匹配。';
COMMENT ON COLUMN batch.webhook_delivery_log.delivery_claim_until IS '认领租约截止时间，过期可恢复。';
