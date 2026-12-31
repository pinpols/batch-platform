-- =========================================================
-- V4 - 业务日历、节假日、批次窗口、批次日运行与补跑治理
-- 说明：依赖 V3 租户与基础配置；覆盖业务日历、依赖等待、灾难日覆盖、批次日实例与补跑控制表。
-- 范围：共 13 张基表（由 V1–V406 全量结构基线等价收口，后续变更请递增 V13+）
-- =========================================================

CREATE SEQUENCE batch.batch_day_catchup_control_event_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.batch_day_catchup_control_event (
    id bigint DEFAULT nextval('batch.batch_day_catchup_control_event_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    action character varying(16) NOT NULL,
    operator_id character varying(128) NOT NULL,
    reason character varying(1024) NOT NULL,
    occurred_at timestamp with time zone NOT NULL,
    CONSTRAINT batch_day_catchup_control_event_pkey PRIMARY KEY (id),
    CONSTRAINT ck_batch_day_catchup_control_event_action CHECK ((action IN ('PAUSE', 'RESUME')))
);
ALTER SEQUENCE batch.batch_day_catchup_control_event_id_seq OWNED BY batch.batch_day_catchup_control_event.id;
CREATE INDEX idx_batch_day_catchup_control_event_recent ON batch.batch_day_catchup_control_event USING btree (tenant_id, calendar_code, occurred_at DESC, id DESC);
COMMENT ON TABLE batch.batch_day_catchup_control_event IS '日切补齐暂停/恢复的操作者和原因审计历史';

CREATE TABLE batch.batch_day_catchup_operation (
    tenant_id character varying(64) NOT NULL,
    request_key_hash character varying(64) NOT NULL,
    request_hash character varying(64) NOT NULL,
    request_json jsonb NOT NULL,
    snapshot_json jsonb NOT NULL,
    items_json jsonb NOT NULL,
    operation_status character varying(16) NOT NULL,
    revision bigint DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT batch_day_catchup_operation_pkey PRIMARY KEY (tenant_id, request_key_hash),
    CONSTRAINT ck_batch_day_catchup_items_array CHECK ((jsonb_typeof(items_json) = 'array'::text)),
    CONSTRAINT ck_batch_day_catchup_key_hash CHECK (((request_key_hash)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT ck_batch_day_catchup_request_hash CHECK (((request_hash)::text ~ '^[0-9a-f]{64}$'::text)),
    CONSTRAINT ck_batch_day_catchup_request_object CHECK ((jsonb_typeof(request_json) = 'object'::text)),
    CONSTRAINT ck_batch_day_catchup_revision CHECK ((revision >= 0)),
    CONSTRAINT ck_batch_day_catchup_snapshot_object CHECK ((jsonb_typeof(snapshot_json) = 'object'::text)),
    CONSTRAINT ck_batch_day_catchup_status CHECK ((operation_status IN ('PREPARED', 'RUNNING', 'COMPLETE', 'UNKNOWN', 'ABANDONED')))
);
COMMENT ON TABLE batch.batch_day_catchup_operation IS '批量日补跑原请求、冻结候选与逐项对账状态；结果不明时不得据当前候选重新提交。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.tenant_id IS '发起请求的租户，也是行级隔离边界。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.request_key_hash IS '原请求幂等键的不可逆摘要，租户内唯一。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.request_hash IS '规范化原请求的摘要，用于拒绝同键不同载荷。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.request_json IS '规范化原请求；仅保存恢复所需的信息。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.snapshot_json IS '首次受理时冻结的业务日、日历、策略和候选上下文。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.items_json IS '冻结的逐项身份和已确认结果；不明结果不能视为未提交。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.operation_status IS 'PREPARED、RUNNING、COMPLETE、UNKNOWN 或未建档原请求已围栏的 ABANDONED。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.revision IS '并发更新使用的版本围栏。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.created_at IS '原请求记录创建时间。';
COMMENT ON COLUMN batch.batch_day_catchup_operation.updated_at IS '请求或对账状态最后更新时间。';

CREATE SEQUENCE batch.batch_day_instance_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.batch_day_instance (
    id bigint DEFAULT nextval('batch.batch_day_instance_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    day_status character varying(32) DEFAULT 'OPEN'::character varying NOT NULL,
    open_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    cutoff_at timestamp with time zone,
    settled_at timestamp with time zone,
    sla_deadline_at timestamp with time zone,
    late_count integer DEFAULT 0 NOT NULL,
    catchup_count integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    timezone_snapshot character varying(64) DEFAULT 'UTC'::character varying NOT NULL,
    frozen boolean DEFAULT false NOT NULL,
    operation_reason character varying(256),
    operated_by character varying(128),
    operated_at timestamp with time zone,
    dst_policy_snapshot character varying(96) DEFAULT 'gap=RUN_AT_NEXT_VALID_TIME;overlap=RUN_ONCE_EARLIER_OFFSET'::character varying NOT NULL,
    dry_run boolean DEFAULT false NOT NULL,
    CONSTRAINT batch_day_instance_pkey PRIMARY KEY (id),
    CONSTRAINT uk_batch_day_instance UNIQUE (tenant_id, calendar_code, biz_date),
    CONSTRAINT ck_batch_day_instance_catchup_count CHECK ((catchup_count >= 0)),
    CONSTRAINT ck_batch_day_instance_late_count CHECK ((late_count >= 0)),
    CONSTRAINT ck_batch_day_instance_status CHECK ((day_status IN ('OPEN', 'CUTOFF', 'IN_FLIGHT', 'SETTLING', 'SETTLED', 'FAILED', 'SKIPPED', 'MANUAL_RELEASED')))
);
ALTER SEQUENCE batch.batch_day_instance_id_seq OWNED BY batch.batch_day_instance.id;
CREATE INDEX idx_batch_day_instance_frozen ON batch.batch_day_instance USING btree (tenant_id, frozen, biz_date DESC) WHERE (frozen = true);
CREATE INDEX idx_batch_day_instance_status ON batch.batch_day_instance USING btree (day_status, biz_date DESC);
COMMENT ON TABLE batch.batch_day_instance IS '租户日历批量日实例；批量日状态和跨日依赖裁决的权威来源。';
COMMENT ON COLUMN batch.batch_day_instance.day_status IS '批量日状态机。';
COMMENT ON COLUMN batch.batch_day_instance.version IS '批量日 CAS 乐观锁版本。';
COMMENT ON COLUMN batch.batch_day_instance.timezone_snapshot IS '创建时冻结的日历时区。';
COMMENT ON COLUMN batch.batch_day_instance.frozen IS '人工治理冻结标记；批量日冻结期间，cutoff 和 settle 调度器会跳过该日，直至解冻、重新打开或关闭。';
COMMENT ON COLUMN batch.batch_day_instance.operation_reason IS '最近一次人工治理操作的原因码或自由文本原因。';
COMMENT ON COLUMN batch.batch_day_instance.operated_by IS '最近一次人工治理操作的操作者 ID。';
COMMENT ON COLUMN batch.batch_day_instance.operated_at IS '最近一次人工治理操作的时间。';
COMMENT ON COLUMN batch.batch_day_instance.dst_policy_snapshot IS '创建时冻结的 DST 处理策略。';
COMMENT ON COLUMN batch.batch_day_instance.dry_run IS 'ADR-026 dry-run 整日演练标记';

CREATE TABLE batch.batch_day_open_cursor (
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    last_scanned_biz_date date NOT NULL,
    last_scan_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_batch_day_open_cursor PRIMARY KEY (tenant_id, calendar_code)
);
COMMENT ON TABLE batch.batch_day_open_cursor IS '每租户/日历的原始业务日扫描位置，和批量日创建同事务推进，支持停机恢复及节假日滚动续扫';
COMMENT ON COLUMN batch.batch_day_open_cursor.last_scanned_biz_date IS '已评估的最后一个原始业务日；与节假日滚动后的有效 biz_date 分开，避免滚动目标提前导致漏扫';

CREATE SEQUENCE batch.batch_day_operation_audit_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.batch_day_operation_audit (
    id bigint DEFAULT nextval('batch.batch_day_operation_audit_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    operation_type character varying(64) NOT NULL,
    from_status character varying(32),
    to_status character varying(32),
    from_frozen boolean,
    to_frozen boolean,
    operator_id character varying(128) NOT NULL,
    operator_type character varying(32) NOT NULL,
    reason_code character varying(128),
    comment character varying(1024),
    approval_id bigint,
    request_payload jsonb,
    trace_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT batch_day_operation_audit_pkey PRIMARY KEY (id)
);
ALTER SEQUENCE batch.batch_day_operation_audit_id_seq OWNED BY batch.batch_day_operation_audit.id;
CREATE INDEX idx_batch_day_op_audit_tenant_calendar_date ON batch.batch_day_operation_audit USING btree (tenant_id, calendar_code, biz_date, created_at DESC);
CREATE INDEX idx_batch_day_op_audit_tenant_op_date ON batch.batch_day_operation_audit USING btree (tenant_id, operation_type, created_at DESC);
COMMENT ON TABLE batch.batch_day_operation_audit IS '批量日维度高风险治理操作审计 — Console 操作历史与运维查询的权威源';
COMMENT ON COLUMN batch.batch_day_operation_audit.operation_type IS 'BATCH_DAY_FREEZE / RELEASE / SKIP / REOPEN / CLOSE / OPEN / CUTOFF / CATCH_UP 等';
COMMENT ON COLUMN batch.batch_day_operation_audit.from_status IS '批量日操作前状态。';
COMMENT ON COLUMN batch.batch_day_operation_audit.to_status IS '批量日操作后状态。';
COMMENT ON COLUMN batch.batch_day_operation_audit.operator_type IS 'REQUEST(API/Console) / SYSTEM(scheduler/触发兜底)';
COMMENT ON COLUMN batch.batch_day_operation_audit.request_payload IS '操作请求快照 (JSONB) — 用于排障/重放';
COMMENT ON COLUMN batch.batch_day_operation_audit.trace_id IS '批量日操作链路标识。';

CREATE SEQUENCE batch.batch_window_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.batch_window (
    id bigint DEFAULT nextval('batch.batch_window_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    window_code character varying(128) NOT NULL,
    window_name character varying(256) NOT NULL,
    timezone character varying(64) NOT NULL,
    start_time time without time zone NOT NULL,
    end_time time without time zone NOT NULL,
    end_strategy character varying(32) DEFAULT 'FINISH_RUNNING'::character varying NOT NULL,
    out_of_window_action character varying(32) DEFAULT 'WAIT'::character varying NOT NULL,
    allow_cross_day boolean DEFAULT false NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT batch_window_pkey PRIMARY KEY (id),
    CONSTRAINT uk_batch_window_tenant_code UNIQUE (tenant_id, window_code),
    CONSTRAINT ck_batch_window_action CHECK ((out_of_window_action IN ('WAIT', 'FAIL'))),
    CONSTRAINT ck_batch_window_end_strategy CHECK ((end_strategy IN ('STOP', 'FINISH_RUNNING', 'CONTINUE')))
);
ALTER SEQUENCE batch.batch_window_id_seq OWNED BY batch.batch_window.id;
CREATE INDEX idx_batch_window_enabled ON batch.batch_window USING btree (tenant_id, enabled);
CREATE INDEX idx_batch_window_tenant_id_desc ON batch.batch_window USING btree (tenant_id, id DESC);
COMMENT ON TABLE batch.batch_window IS '租户作业可运行时间窗口配置；由调度器判定是否允许派发。';
COMMENT ON COLUMN batch.batch_window.window_code IS '批量窗口稳定编码。';
COMMENT ON COLUMN batch.batch_window.window_name IS '批量窗口展示名称。';
COMMENT ON COLUMN batch.batch_window.timezone IS '窗口解释时区。';
COMMENT ON COLUMN batch.batch_window.end_strategy IS '窗口结束处理策略。';
COMMENT ON COLUMN batch.batch_window.out_of_window_action IS '窗口外请求的处置策略。';

CREATE SEQUENCE batch.calendar_dependency_wait_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.calendar_dependency_wait (
    id bigint DEFAULT nextval('batch.calendar_dependency_wait_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    wait_status character varying(16) DEFAULT 'WAITING'::character varying NOT NULL,
    blocked_reason character varying(512) NOT NULL,
    first_waiting_at timestamp with time zone NOT NULL,
    last_checked_at timestamp with time zone NOT NULL,
    attempt_count integer DEFAULT 1 NOT NULL,
    cutoff_at timestamp with time zone,
    sla_deadline_at timestamp with time zone,
    timezone_snapshot character varying(64) NOT NULL,
    dst_policy_snapshot character varying(128) NOT NULL,
    opened_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    timeout_alerted_at timestamp with time zone,
    dependency_snapshot jsonb,
    manual_action character varying(16),
    manual_operator_id character varying(128),
    manual_reason character varying(1024),
    manual_requested_at timestamp with time zone,
    CONSTRAINT calendar_dependency_wait_pkey PRIMARY KEY (id),
    CONSTRAINT uk_calendar_dependency_wait UNIQUE (tenant_id, calendar_code, biz_date),
    CONSTRAINT ck_calendar_dependency_wait_attempts CHECK ((attempt_count > 0)),
    CONSTRAINT ck_calendar_dependency_wait_manual_action CHECK (((manual_action IS NULL) OR (manual_action IN ('RELEASE', 'SKIP')))),
    CONSTRAINT ck_calendar_dependency_wait_manual_fields CHECK ((((manual_action IS NULL) AND (manual_operator_id IS NULL) AND (manual_reason IS NULL) AND (manual_requested_at IS NULL)) OR ((manual_action IS NOT NULL) AND (manual_operator_id IS NOT NULL) AND (manual_reason IS NOT NULL) AND (manual_requested_at IS NOT NULL)))),
    CONSTRAINT ck_calendar_dependency_wait_status CHECK ((wait_status IN ('WAITING', 'OPENED', 'SKIPPED')))
);
ALTER SEQUENCE batch.calendar_dependency_wait_id_seq OWNED BY batch.calendar_dependency_wait.id;
CREATE INDEX idx_calendar_dependency_wait_due ON batch.calendar_dependency_wait USING btree (tenant_id, calendar_code, wait_status, last_checked_at, id);
CREATE INDEX idx_calendar_dependency_wait_tenant_id ON batch.calendar_dependency_wait USING btree (tenant_id, id);
COMMENT ON TABLE batch.calendar_dependency_wait IS '跨日历依赖等待事实；保留原业务日、等待原因和尝试记录，供开启调度器重启后重检并恢复';
COMMENT ON COLUMN batch.calendar_dependency_wait.biz_date IS '等待期间固定的有效业务日；重检不按当前时钟重新计算，避免跨 cutoff 丢日';
COMMENT ON COLUMN batch.calendar_dependency_wait.wait_status IS 'WAITING 等待依赖；OPENED 已原子创建批量日；SKIPPED 被活动灾难日 SKIP 覆盖';
COMMENT ON COLUMN batch.calendar_dependency_wait.first_waiting_at IS '首次发现上游未就绪的时刻，用于等待时长和超时告警';
COMMENT ON COLUMN batch.calendar_dependency_wait.attempt_count IS '依赖重检次数；可用于等待时长/重试频率观测，不代表执行尝试';
COMMENT ON COLUMN batch.calendar_dependency_wait.timezone_snapshot IS '进入等待时使用的业务日历时区快照；恢复检查不随配置变化漂移';
COMMENT ON COLUMN batch.calendar_dependency_wait.dst_policy_snapshot IS '进入等待时使用的夏令时策略快照；恢复检查沿用原始时点解释规则';
COMMENT ON COLUMN batch.calendar_dependency_wait.timeout_alerted_at IS '首次超过等待超时并成功认领告警的时刻；CAS 防止周期扫描重复发射同一等待告警';
COMMENT ON COLUMN batch.calendar_dependency_wait.dependency_snapshot IS '首次等待时观察到的上游 calendar 与 rule 快照，仅用于审计；重检按当前启用配置裁决，允许修复配置后自动释放';
COMMENT ON COLUMN batch.calendar_dependency_wait.manual_action IS '管理员请求对该等待日执行 RELEASE（跳过依赖闸门）或 SKIP；由调度器在租户事务内落实';
COMMENT ON COLUMN batch.calendar_dependency_wait.manual_operator_id IS '请求人工依赖处置的 Console 操作人';
COMMENT ON COLUMN batch.calendar_dependency_wait.manual_reason IS '人工释放或跳过的必填原因';

CREATE SEQUENCE batch.calendar_group_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.calendar_group (
    id bigint DEFAULT nextval('batch.calendar_group_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    group_code character varying(128) NOT NULL,
    description character varying(512),
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT calendar_group_pkey PRIMARY KEY (id),
    CONSTRAINT uk_calendar_group_tenant_code UNIQUE (tenant_id, group_code)
);
ALTER SEQUENCE batch.calendar_group_id_seq OWNED BY batch.calendar_group.id;
COMMENT ON TABLE batch.calendar_group IS 'ADR-023 calendar 命名空间：多 calendar 共享假日 (calendar_holiday.scope=GROUP) 的归属组';

CREATE SEQUENCE batch.disaster_day_override_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.disaster_day_override (
    id bigint DEFAULT nextval('batch.disaster_day_override_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    action character varying(32) NOT NULL,
    reason character varying(1024) NOT NULL,
    approved_by character varying(128) NOT NULL,
    approved_at timestamp with time zone NOT NULL,
    effective_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    ttl_until timestamp with time zone NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT disaster_day_override_pkey PRIMARY KEY (id),
    CONSTRAINT ck_disaster_action CHECK ((action IN ('SKIP', 'DEFER_TO_NEXT_BIZDAY'))),
    CONSTRAINT ck_disaster_ttl_after_effective CHECK ((ttl_until > effective_at))
);
ALTER SEQUENCE batch.disaster_day_override_id_seq OWNED BY batch.disaster_day_override.id;
CREATE INDEX idx_disaster_lookup ON batch.disaster_day_override USING btree (tenant_id, calendar_code, biz_date, ttl_until);
CREATE UNIQUE INDEX uk_disaster_active ON batch.disaster_day_override USING btree (tenant_id, calendar_code, biz_date);
COMMENT ON TABLE batch.disaster_day_override IS 'ADR-023 灾难日热切换：突发停业不改 holiday 表，独立审计行';
COMMENT ON COLUMN batch.disaster_day_override.action IS 'SKIP: 当日 SKIPPED 不开批量日; DEFER_TO_NEXT_BIZDAY: 推迟到次日';

CREATE SEQUENCE batch.business_calendar_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.business_calendar (
    id bigint DEFAULT nextval('batch.business_calendar_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    calendar_name character varying(256) NOT NULL,
    timezone character varying(64) NOT NULL,
    holiday_roll_rule character varying(32) DEFAULT 'SKIP'::character varying NOT NULL,
    catch_up_policy character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    catch_up_max_days integer DEFAULT 0 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    cutoff_time time without time zone DEFAULT '06:00:00'::time without time zone NOT NULL,
    late_arrival_tolerance_min integer DEFAULT 60 NOT NULL,
    sla_offset_min integer DEFAULT 0 NOT NULL,
    day_rollover_policy character varying(32) DEFAULT 'ALLOW_OVERLAP'::character varying NOT NULL,
    dst_gap_policy character varying(32) DEFAULT 'RUN_AT_NEXT_VALID_TIME'::character varying NOT NULL,
    dst_overlap_policy character varying(32) DEFAULT 'RUN_ONCE_EARLIER_OFFSET'::character varying NOT NULL,
    group_code character varying(128),
    cutoff_schedule jsonb,
    description character varying(512),
    CONSTRAINT business_calendar_pkey PRIMARY KEY (id),
    CONSTRAINT uk_business_calendar_tenant_code UNIQUE (tenant_id, calendar_code),
    CONSTRAINT uk_business_calendar_tenant_group_id UNIQUE (tenant_id, group_code, id),
    CONSTRAINT uk_business_calendar_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_business_calendar_catchup_days CHECK ((catch_up_max_days >= 0)),
    CONSTRAINT ck_business_calendar_catchup_policy CHECK ((catch_up_policy IN ('NONE', 'AUTO', 'MANUAL_APPROVAL'))),
    CONSTRAINT ck_business_calendar_day_rollover_policy CHECK ((day_rollover_policy IN ('ALLOW_OVERLAP', 'WAIT_PREVIOUS_DAY', 'REJECT_IF_PREVIOUS_OPEN'))),
    CONSTRAINT ck_business_calendar_dst_gap_policy CHECK ((dst_gap_policy IN ('RUN_AT_NEXT_VALID_TIME', 'SKIP', 'FAIL_FAST'))),
    CONSTRAINT ck_business_calendar_dst_overlap_policy CHECK ((dst_overlap_policy IN ('RUN_ONCE_EARLIER_OFFSET', 'RUN_ONCE_LATER_OFFSET', 'RUN_TWICE'))),
    CONSTRAINT ck_business_calendar_late_arrival_tolerance_min CHECK ((late_arrival_tolerance_min >= 0)),
    CONSTRAINT ck_business_calendar_roll_rule CHECK ((holiday_roll_rule IN ('SKIP', 'NEXT_WORKDAY', 'PREV_WORKDAY'))),
    CONSTRAINT ck_business_calendar_sla_offset_min CHECK ((sla_offset_min >= 0)),
    CONSTRAINT fk_business_calendar_calendar_group_tenant FOREIGN KEY (tenant_id, group_code) REFERENCES batch.calendar_group(tenant_id, group_code)
);
ALTER SEQUENCE batch.business_calendar_id_seq OWNED BY batch.business_calendar.id;
CREATE INDEX idx_business_calendar_enabled ON batch.business_calendar USING btree (tenant_id, enabled);
CREATE INDEX idx_business_calendar_tenant_group_reference ON batch.business_calendar USING btree (tenant_id, group_code) WHERE (group_code IS NOT NULL);
CREATE INDEX idx_business_calendar_tenant_id_desc ON batch.business_calendar USING btree (tenant_id, id DESC);
COMMENT ON TABLE batch.business_calendar IS '租户业务日历配置；定义时区、截日、节假日和补跑规则。';
COMMENT ON COLUMN batch.business_calendar.timezone IS '日历日期解释所用 IANA 时区。';
COMMENT ON COLUMN batch.business_calendar.holiday_roll_rule IS '节假日遇到工作日的顺延规则。';
COMMENT ON COLUMN batch.business_calendar.catch_up_policy IS '错过批量日后的补跑策略。';
COMMENT ON COLUMN batch.business_calendar.cutoff_time IS '批量日切换时间。在该时间之前触发的批次，biz_date 归属前一个业务日。';
COMMENT ON COLUMN batch.business_calendar.late_arrival_tolerance_min IS 'cutoff 之后的容忍窗口（分钟），用于接收晚到数据。';
COMMENT ON COLUMN batch.business_calendar.sla_offset_min IS '批量日 SLA deadline = cutoff_time + sla_offset_min。';
COMMENT ON COLUMN batch.business_calendar.day_rollover_policy IS '业务日切换策略。';
COMMENT ON COLUMN batch.business_calendar.dst_gap_policy IS 'DST 跳时区间的处理策略。';
COMMENT ON COLUMN batch.business_calendar.dst_overlap_policy IS 'DST 重叠区间的处理策略。';
COMMENT ON COLUMN batch.business_calendar.group_code IS 'ADR-023 加入哪个 calendar_group；NULL = 不加入任何组（行为同前）';
COMMENT ON COLUMN batch.business_calendar.cutoff_schedule IS 'ADR-023 半天 / 多 cutoff schedule，JSONB { "default": "06:00", "overrides": [...] }; NULL = 用 cutoff_time 单值（向后兼容）';
COMMENT ON COLUMN batch.business_calendar.description IS '业务日历说明，供 Console Excel 导入/导出和配置包导入使用。';

CREATE TABLE batch.batch_day_catchup_control (
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    paused boolean DEFAULT false NOT NULL,
    paused_at timestamp with time zone,
    paused_by character varying(128),
    pause_reason character varying(1024),
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_batch_day_catchup_control PRIMARY KEY (tenant_id, calendar_code),
    CONSTRAINT ck_batch_day_catchup_control_state CHECK (((paused AND (paused_at IS NOT NULL) AND (paused_by IS NOT NULL) AND (pause_reason IS NOT NULL)) OR (NOT paused))),
    CONSTRAINT fk_batch_day_catchup_control_business_calendar FOREIGN KEY (tenant_id, calendar_code) REFERENCES batch.business_calendar(tenant_id, calendar_code)
);
COMMENT ON TABLE batch.batch_day_catchup_control IS '每租户/日历的停机补齐暂停状态；只暂停历史 catch-up，不影响当前业务日正常开启';

CREATE SEQUENCE batch.calendar_dependency_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.calendar_dependency (
    id bigint DEFAULT nextval('batch.calendar_dependency_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    upstream_code character varying(128) NOT NULL,
    downstream_code character varying(128) NOT NULL,
    rule character varying(32) DEFAULT 'WAIT_SETTLED'::character varying NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT calendar_dependency_pkey PRIMARY KEY (id),
    CONSTRAINT uk_calendar_dependency UNIQUE (tenant_id, upstream_code, downstream_code),
    CONSTRAINT ck_calendar_dependency_no_self_loop CHECK (((upstream_code)::text <> (downstream_code)::text)),
    CONSTRAINT ck_calendar_dependency_rule CHECK ((rule IN ('WAIT_SETTLED', 'WAIT_CUTOFF', 'SAME_DAY_PARALLEL'))),
    CONSTRAINT fk_calendar_dependency_downstream_calendar FOREIGN KEY (tenant_id, downstream_code) REFERENCES batch.business_calendar(tenant_id, calendar_code),
    CONSTRAINT fk_calendar_dependency_upstream_calendar FOREIGN KEY (tenant_id, upstream_code) REFERENCES batch.business_calendar(tenant_id, calendar_code)
);
ALTER SEQUENCE batch.calendar_dependency_id_seq OWNED BY batch.calendar_dependency.id;
CREATE INDEX idx_calendar_dependency_downstream ON batch.calendar_dependency USING btree (tenant_id, downstream_code, enabled);
COMMENT ON TABLE batch.calendar_dependency IS 'ADR-023 跨 calendar 串联依赖：A SETTLED 才起 B（中港美等跨境联动）';
COMMENT ON COLUMN batch.calendar_dependency.rule IS 'WAIT_SETTLED 表示上游 batch_day_instance.day_status 为 SETTLED。 WAIT_CUTOFF：上游 cutoff_at 已过； SAME_DAY_PARALLEL: 同日并行（占位）';

CREATE SEQUENCE batch.calendar_holiday_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.calendar_holiday (
    id bigint DEFAULT nextval('batch.calendar_holiday_id_seq'::regclass) NOT NULL,
    calendar_id bigint NOT NULL,
    biz_date date NOT NULL,
    day_type character varying(32) NOT NULL,
    holiday_name character varying(128),
    description character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    tenant_id character varying(64) NOT NULL,
    scope character varying(32) DEFAULT 'CALENDAR'::character varying NOT NULL,
    group_code character varying(128),
    CONSTRAINT calendar_holiday_pkey PRIMARY KEY (id),
    CONSTRAINT uk_calendar_holiday UNIQUE (tenant_id, calendar_id, biz_date),
    CONSTRAINT ck_calendar_holiday_day_type CHECK ((day_type IN ('HOLIDAY', 'WORKDAY_OVERRIDE'))),
    CONSTRAINT ck_calendar_holiday_group_code_required CHECK ((((scope)::text <> 'GROUP'::text) OR (group_code IS NOT NULL))),
    CONSTRAINT ck_calendar_holiday_scope CHECK ((scope IN ('CALENDAR', 'GROUP'))),
    CONSTRAINT fk_calendar_holiday_business_calendar_tenant FOREIGN KEY (tenant_id, calendar_id) REFERENCES batch.business_calendar(tenant_id, id),
    CONSTRAINT fk_calendar_holiday_calendar_group_tenant FOREIGN KEY (tenant_id, group_code) REFERENCES batch.calendar_group(tenant_id, group_code),
    CONSTRAINT fk_calendar_holiday_group_representative_calendar FOREIGN KEY (tenant_id, group_code, calendar_id) REFERENCES batch.business_calendar(tenant_id, group_code, id)
);
ALTER SEQUENCE batch.calendar_holiday_id_seq OWNED BY batch.calendar_holiday.id;
CREATE INDEX idx_calendar_holiday_biz_date ON batch.calendar_holiday USING btree (biz_date, day_type);
CREATE INDEX idx_calendar_holiday_scope_group ON batch.calendar_holiday USING btree (scope, group_code, biz_date) WHERE ((scope)::text = 'GROUP'::text);
CREATE INDEX idx_calendar_holiday_tenant ON batch.calendar_holiday USING btree (tenant_id, calendar_id, biz_date);
CREATE INDEX idx_calendar_holiday_tenant_group_calendar_reference ON batch.calendar_holiday USING btree (tenant_id, group_code, calendar_id) WHERE (group_code IS NOT NULL);
COMMENT ON TABLE batch.calendar_holiday IS '日历或日历组的节假日明细；批量日计算的输入。';
COMMENT ON COLUMN batch.calendar_holiday.day_type IS '日历日类型，例如工作日或节假日。';
COMMENT ON COLUMN batch.calendar_holiday.tenant_id IS 'V92: 多租隔离硬约束直列 (与 business_calendar.tenant_id 同源, 简化 SELECT 路径)';
COMMENT ON COLUMN batch.calendar_holiday.scope IS 'ADR-023 假日作用域：CALENDAR (单 calendar) / GROUP (整组共享)';
COMMENT ON COLUMN batch.calendar_holiday.group_code IS 'ADR-023 scope=GROUP 时所属 calendar_group.group_code；scope=CALENDAR 时 NULL';
