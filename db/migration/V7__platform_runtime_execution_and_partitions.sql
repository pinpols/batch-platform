-- =========================================================
-- V7 - 作业/工作流运行态、触发调度记录、分片/任务/日志、重跑补偿与月分区表
-- 说明：依赖 V3–V6；job_instance 与 outbox_event 按安装当前月份动态创建 [-23, +12] 月分区及 DEFAULT 分区。
-- 范围：共 40 张基表（由 V1–V406 全量结构基线等价收口，后续变更请递增 V13+）
-- =========================================================

CREATE SEQUENCE batch.approval_command_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.approval_command (
    id bigint DEFAULT nextval('batch.approval_command_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    approval_no character varying(128) NOT NULL,
    approval_type character varying(64) NOT NULL,
    action_type character varying(64) NOT NULL,
    target_type character varying(64) NOT NULL,
    target_id character varying(128),
    payload_json jsonb NOT NULL,
    approval_status character varying(32) NOT NULL,
    requester_id character varying(64),
    approver_id character varying(64),
    rejection_reason character varying(1024),
    approval_reason character varying(1024),
    source_trace_id character varying(128),
    source_idempotency_key character varying(128),
    approved_at timestamp with time zone,
    executed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    source_approval_reason character varying(1024),
    CONSTRAINT approval_command_pkey PRIMARY KEY (id),
    CONSTRAINT uk_approval_command_tenant_no UNIQUE (tenant_id, approval_no),
    CONSTRAINT ck_approval_command_action CHECK ((action_type IN ('CATCH_UP', 'COMPENSATION', 'DLQ_REPLAY', 'DOWNLOAD', 'RETRY', 'RERUN', 'WORKFLOW_RUN_REPLAY'))),
    CONSTRAINT ck_approval_command_status CHECK ((approval_status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXECUTED'))),
    CONSTRAINT ck_approval_command_type CHECK ((approval_type IN ('CATCH_UP', 'COMPENSATION', 'DLQ_REPLAY', 'DOWNLOAD', 'SELF_SERVICE')))
);
ALTER SEQUENCE batch.approval_command_id_seq OWNED BY batch.approval_command.id;
CREATE INDEX idx_approval_catch_up_latest ON batch.approval_command USING btree (tenant_id, target_id, id DESC) WHERE ((approval_type)::text = 'CATCH_UP'::text);
CREATE INDEX idx_approval_command_status ON batch.approval_command USING btree (tenant_id, approval_status, created_at DESC);
CREATE UNIQUE INDEX uk_approval_command_tenant_source_idempotency ON batch.approval_command USING btree (tenant_id, source_idempotency_key) WHERE (source_idempotency_key IS NOT NULL);
COMMENT ON TABLE batch.approval_command IS '高风险操作审批命令；审批结果驱动后续执行。';
COMMENT ON COLUMN batch.approval_command.approval_type IS '审批流程类型。';
COMMENT ON COLUMN batch.approval_command.action_type IS '待审批操作类型。';
COMMENT ON COLUMN batch.approval_command.target_type IS '审批目标对象类型。';
COMMENT ON COLUMN batch.approval_command.payload_json IS '待审批操作的受控载荷 JSON。';
COMMENT ON COLUMN batch.approval_command.approval_status IS '审批状态机。';
COMMENT ON COLUMN batch.approval_command.source_trace_id IS '发起审批的来源链路标识。';
COMMENT ON COLUMN batch.approval_command.source_idempotency_key IS '来源操作幂等键。';
COMMENT ON COLUMN batch.approval_command.source_approval_reason IS '提交审批时冻结的原始原因，用于来源幂等键及恢复回执核对。';

CREATE SEQUENCE batch.compensation_command_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.compensation_command (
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
    CONSTRAINT compensation_command_pkey PRIMARY KEY (id),
    CONSTRAINT uk_compensation_command_tenant_no UNIQUE (tenant_id, command_no),
    CONSTRAINT ck_compensation_command_status CHECK ((command_status IN ('PENDING', 'RUNNING', 'SUCCESS', 'FAILED'))),
    CONSTRAINT ck_compensation_command_type CHECK ((compensation_type IN ('JOB', 'WORKFLOW_NODE', 'STEP', 'PARTITION', 'FILE', 'BATCH', 'DLQ')))
);
ALTER SEQUENCE batch.compensation_command_id_seq OWNED BY batch.compensation_command.id;
CREATE INDEX idx_compensation_command_lookup ON batch.compensation_command USING btree (tenant_id, compensation_type, command_status, created_at DESC);
CREATE UNIQUE INDEX uk_compensation_command_running_target ON batch.compensation_command USING btree (tenant_id, compensation_type, target_id) WHERE (((command_status)::text = 'RUNNING'::text) AND (target_id IS NOT NULL));
CREATE UNIQUE INDEX uk_compensation_command_tenant_approval ON batch.compensation_command USING btree (tenant_id, approval_id) WHERE (approval_id IS NOT NULL);
COMMENT ON TABLE batch.compensation_command IS '补偿命令聚合；记录需回滚或清理的高风险操作。';
COMMENT ON COLUMN batch.compensation_command.compensation_type IS '补偿操作类型。';
COMMENT ON COLUMN batch.compensation_command.strategy IS '补偿执行策略。';
COMMENT ON COLUMN batch.compensation_command.command_status IS '补偿命令状态机。';
COMMENT ON COLUMN batch.compensation_command.trace_id IS '补偿链路标识。';
COMMENT ON COLUMN batch.compensation_command.result_summary IS '补偿结果摘要 JSON。';
COMMENT ON COLUMN batch.compensation_command.error_key IS '同 pipeline_step_run.error_key';
COMMENT ON COLUMN batch.compensation_command.error_args IS '同 pipeline_step_run.error_args';
COMMENT ON COLUMN batch.compensation_command.source_workflow_run_id IS '精确重放失败 JOB 节点时的来源 WorkflowRun；归档后仍保留其历史身份。';
COMMENT ON COLUMN batch.compensation_command.request_fingerprint IS '经批准的补偿执行载荷的 SHA-256 摘要；不包含链路标识和认证操作人信息。';

CREATE SEQUENCE batch.data_quality_check_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.data_quality_check (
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
    CONSTRAINT data_quality_check_pkey PRIMARY KEY (id),
    CONSTRAINT ck_dq_check_status CHECK ((status IN ('PASS', 'WARN', 'FAIL', 'SKIPPED', 'ERROR'))),
    CONSTRAINT fk_dq_check_rule_id FOREIGN KEY (rule_id) REFERENCES batch.data_quality_rule(id) ON DELETE SET NULL
);
ALTER SEQUENCE batch.data_quality_check_id_seq OWNED BY batch.data_quality_check.id;
CREATE INDEX idx_dq_check_instance ON batch.data_quality_check USING btree (tenant_id, job_instance_id);
CREATE INDEX idx_dq_check_rule_status ON batch.data_quality_check USING btree (tenant_id, rule_id, status, checked_at DESC);
COMMENT ON TABLE batch.data_quality_check IS 'ADR-021 单次 job_instance 的对账检查结果；多条 rule 并行写多行';
COMMENT ON COLUMN batch.data_quality_check.rule_type IS '执行的数据质量规则类型。';
COMMENT ON COLUMN batch.data_quality_check.status IS '质量检查状态。';
COMMENT ON COLUMN batch.data_quality_check.metrics_json IS '质量检查计算指标 JSON。';

CREATE SEQUENCE batch.dead_letter_task_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.dead_letter_task (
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
    CONSTRAINT dead_letter_task_pkey PRIMARY KEY (id),
    CONSTRAINT ck_dead_letter_error_class CHECK ((error_class IN ('BUSINESS', 'SYSTEM'))),
    CONSTRAINT ck_dead_letter_replay_count CHECK ((replay_count >= 0)),
    CONSTRAINT ck_dead_letter_replay_status CHECK ((replay_status IN ('NEW', 'REPLAYING', 'SUCCESS', 'FAILED', 'GIVE_UP'))),
    CONSTRAINT ck_dead_letter_source_type CHECK ((source_type IN ('JOB_INSTANCE', 'JOB_PARTITION', 'JOB_TASK', 'PIPELINE_INSTANCE', 'FILE_DISPATCH', 'MQ_MESSAGE')))
);
ALTER SEQUENCE batch.dead_letter_task_id_seq OWNED BY batch.dead_letter_task.id;
CREATE INDEX idx_dead_letter_auto_retry ON batch.dead_letter_task USING btree (replay_status, error_class, next_replay_at, replay_count) WHERE ((replay_status IN ('NEW', 'FAILED')) AND ((error_class)::text = 'SYSTEM'::text));
CREATE INDEX idx_dead_letter_replay_status ON batch.dead_letter_task USING btree (replay_status, created_at);
CREATE INDEX idx_dead_letter_trace_id ON batch.dead_letter_task USING btree (trace_id);
COMMENT ON TABLE batch.dead_letter_task IS '无法正常处理的任务死信记录；支持受控重放。';
COMMENT ON COLUMN batch.dead_letter_task.source_type IS '死信来源对象类型。';
COMMENT ON COLUMN batch.dead_letter_task.payload_ref IS '原始载荷受控引用。';
COMMENT ON COLUMN batch.dead_letter_task.replay_status IS '死信重放状态。';
COMMENT ON COLUMN batch.dead_letter_task.last_replay_result IS '最近一次自动/手动重放结果摘要或错误信息（截断写入，最长 512）';
COMMENT ON COLUMN batch.dead_letter_task.trace_id IS '死信来源链路标识。';
COMMENT ON COLUMN batch.dead_letter_task.next_replay_at IS 'V90: 下一次自动重放时间, NULL 表示不安排自动重放';
COMMENT ON COLUMN batch.dead_letter_task.max_replay_count IS 'V90: 自动重放上限, 超过后转 GIVE_UP';
COMMENT ON COLUMN batch.dead_letter_task.error_class IS 'V90: BUSINESS|SYSTEM 错误分类, BUSINESS 不参与自动重放';

CREATE SEQUENCE batch.idempotency_record_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.idempotency_record (
    id bigint DEFAULT nextval('batch.idempotency_record_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    idempotency_key character varying(512) NOT NULL,
    result_payload text,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT idempotency_record_pkey PRIMARY KEY (id),
    CONSTRAINT uq_idempotency_key UNIQUE (tenant_id, idempotency_key)
);
ALTER SEQUENCE batch.idempotency_record_id_seq OWNED BY batch.idempotency_record.id;
CREATE INDEX idx_idempotency_record_created_at ON batch.idempotency_record USING btree (created_at);
COMMENT ON TABLE batch.idempotency_record IS '全局幂等保护记录；每行代表一次已执行操作，按租户和业务键确定身份。';
COMMENT ON COLUMN batch.idempotency_record.idempotency_key IS '调用方定义的唯一幂等键，例如 trigger_request:tenantId:requestId 或 node_dispatch:workflowRunId:nodeCode。';
COMMENT ON COLUMN batch.idempotency_record.result_payload IS '可选的 JSON 结果；供调用方查询此前执行的结果。';

CREATE TABLE batch.job_instance_dedup_key (
    tenant_id character varying(64) NOT NULL,
    dedup_key character varying(256) NOT NULL,
    run_attempt integer NOT NULL,
    first_instance_id bigint,
    first_biz_date date,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT job_instance_dedup_key_pkey PRIMARY KEY (tenant_id, dedup_key, run_attempt)
);
CREATE INDEX idx_job_instance_dedup_key_created_at ON batch.job_instance_dedup_key USING btree (created_at);
COMMENT ON TABLE batch.job_instance_dedup_key IS '跨分区作业实例幂等账本；确保同 tenant、dedup_key 和 run_attempt 唯一。';
COMMENT ON COLUMN batch.job_instance_dedup_key.dedup_key IS '实例创建幂等键。';

CREATE SEQUENCE batch.outbox_event_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;

CREATE TABLE batch.outbox_event (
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
    priority integer DEFAULT 5 NOT NULL,
    CONSTRAINT outbox_event_p_pkey PRIMARY KEY (id, created_at),
    CONSTRAINT uk_outbox_event_key UNIQUE (tenant_id, event_key, created_at),
    CONSTRAINT uk_outbox_event_tenant_id_created_at UNIQUE (tenant_id, id, created_at),
    CONSTRAINT ck_outbox_p_priority CHECK (((priority >= 0) AND (priority <= 10))),
    CONSTRAINT ck_outbox_p_publish_attempt CHECK ((publish_attempt >= 0)),
    CONSTRAINT ck_outbox_p_publish_status CHECK ((publish_status IN ('NEW', 'PUBLISHING', 'PUBLISHED', 'FAILED', 'GIVE_UP')))
) PARTITION BY RANGE (created_at);
ALTER SEQUENCE batch.outbox_event_id_seq OWNED BY batch.outbox_event.id;

DO $$
DECLARE
    m INT;
    start_month DATE;
    end_month DATE;
    pname TEXT;
BEGIN
    FOR m IN -23..12 LOOP
        start_month := date_trunc('month', CURRENT_DATE) + (m || ' months')::interval;
        end_month := start_month + interval '1 month';
        pname := 'outbox_event_p_' || to_char(start_month, 'YYYY_MM');
        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS batch.%I PARTITION OF batch.outbox_event '
            'FOR VALUES FROM (%L) TO (%L)',
            pname, start_month, end_month);
    END LOOP;
    EXECUTE 'CREATE TABLE IF NOT EXISTS batch.outbox_event_p_default '
            'PARTITION OF batch.outbox_event DEFAULT';
END $$;

CREATE INDEX idx_outbox_p_aggregate ON batch.outbox_event USING btree (aggregate_type, aggregate_id);
CREATE INDEX idx_outbox_p_priority_pending ON batch.outbox_event USING btree (publish_status, next_publish_at NULLS FIRST, priority DESC, id) WHERE (publish_status IN ('NEW', 'FAILED'));
CREATE INDEX idx_outbox_p_publish_status ON batch.outbox_event USING btree (publish_status, next_publish_at);
CREATE INDEX idx_outbox_p_tenant_status_scheduled ON batch.outbox_event USING btree (tenant_id, publish_status, next_publish_at);
COMMENT ON TABLE batch.outbox_event IS '平台事务 Outbox；与业务状态同事务写入，由发布器异步投递 Kafka。';
COMMENT ON COLUMN batch.outbox_event.aggregate_type IS '产生事件的聚合类型。';
COMMENT ON COLUMN batch.outbox_event.aggregate_id IS '产生事件的聚合主键。';
COMMENT ON COLUMN batch.outbox_event.event_type IS '领域事件类型；决定 Topic 和消费者处理器。';
COMMENT ON COLUMN batch.outbox_event.event_key IS '事件全局幂等键；同租户只允许发布一次。';
COMMENT ON COLUMN batch.outbox_event.payload_json IS '事件载荷 JSON；消费者契约的版本化输入。';
COMMENT ON COLUMN batch.outbox_event.publish_status IS '发布状态机；PENDING、PUBLISHED、FAILED 等由发布器推进。';
COMMENT ON COLUMN batch.outbox_event.trace_id IS '产生事件的端到端链路标识。';
COMMENT ON COLUMN batch.outbox_event.priority IS '发布优先级；数值越大越早投递。';

CREATE TABLE batch.outbox_event_dedup_key (
    tenant_id character varying(64) NOT NULL,
    event_key character varying(256) NOT NULL,
    first_event_id bigint,
    first_created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT outbox_event_dedup_key_pkey PRIMARY KEY (tenant_id, event_key)
);
CREATE INDEX idx_outbox_event_dedup_key_created_at ON batch.outbox_event_dedup_key USING btree (created_at);
COMMENT ON TABLE batch.outbox_event_dedup_key IS '跨分区 Outbox 事件键幂等账本；确保同 tenant 和 event_key 只发布一次。';

CREATE SEQUENCE batch.readiness_wait_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.readiness_wait (
    id bigint DEFAULT nextval('batch.readiness_wait_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    workflow_code character varying(128) NOT NULL,
    calendar_code character varying(128),
    schedule_version integer NOT NULL,
    depends_on_job_codes text NOT NULL,
    biz_date date NOT NULL,
    scheduled_fire_time timestamp with time zone NOT NULL,
    deferred_since timestamp with time zone NOT NULL,
    deadline timestamp with time zone NOT NULL,
    wait_status character varying(24) DEFAULT 'PENDING'::character varying NOT NULL,
    request_id character varying(128),
    trace_id character varying(128),
    last_error_code character varying(128),
    released_at timestamp with time zone,
    timed_out_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT readiness_wait_pkey PRIMARY KEY (id),
    CONSTRAINT uk_readiness_wait_identity UNIQUE (tenant_id, workflow_definition_id, scheduled_fire_time),
    CONSTRAINT ck_readiness_wait_status CHECK ((wait_status IN ('PENDING', 'RELEASED', 'TIMED_OUT', 'CANCELLED'))),
    CONSTRAINT fk_readiness_wait_workflow_definition FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id)
);
ALTER SEQUENCE batch.readiness_wait_id_seq OWNED BY batch.readiness_wait.id;
CREATE INDEX idx_readiness_wait_due ON batch.readiness_wait USING btree (wait_status, deadline);
CREATE INDEX idx_readiness_wait_probe_rotation ON batch.readiness_wait USING btree (updated_at, deadline, id) WHERE ((wait_status)::text = 'PENDING'::text);
CREATE INDEX idx_readiness_wait_settlement ON batch.readiness_wait USING btree (tenant_id, calendar_code, biz_date, wait_status);
CREATE INDEX idx_readiness_wait_tenant_id ON batch.readiness_wait USING btree (tenant_id, id);
COMMENT ON TABLE batch.readiness_wait IS 'Orchestrator 接管的 readiness 持久等待；超窗终结后不再阻塞批日结算。';
COMMENT ON COLUMN batch.readiness_wait.tenant_id IS '租户；等待与恢复均在该租户上下文内推进。';
COMMENT ON COLUMN batch.readiness_wait.workflow_definition_id IS '被延迟的 workflow 定义 ID（原 fire 身份之一，与 scheduled_fire_time 共同唯一）。';
COMMENT ON COLUMN batch.readiness_wait.workflow_code IS '被延迟的 workflow code，用于审计与恢复调用。';
COMMENT ON COLUMN batch.readiness_wait.calendar_code IS '业务日历 code，用于与批日实例/结算口径对齐。';
COMMENT ON COLUMN batch.readiness_wait.schedule_version IS '发起等待时的调度版本；恢复时用于识别定义是否已变更。';
COMMENT ON COLUMN batch.readiness_wait.depends_on_job_codes IS '等待的上游 job code 集合（原依赖，逗号分隔）；全部依赖同批次日 EFFECTIVE 才释放。';
COMMENT ON COLUMN batch.readiness_wait.biz_date IS '对齐后的业务日；就绪判定与结算均按该业务日。';
COMMENT ON COLUMN batch.readiness_wait.scheduled_fire_time IS '原始计划 fire 时间；恢复启动必须保持该身份，不重新计算。';
COMMENT ON COLUMN batch.readiness_wait.deferred_since IS '等待起算时间（首次 defer 的实际回调时间）；与 deadline 共同表达等待窗口。';
COMMENT ON COLUMN batch.readiness_wait.deadline IS '等待截止时间；扫尾器在无 Quartz 回调时据此终结等待。';
COMMENT ON COLUMN batch.readiness_wait.wait_status IS 'PENDING=等待中 / RELEASED=已就绪并驱动恢复 / TIMED_OUT=超窗终结 / CANCELLED=已被正常 fire 取消。';
COMMENT ON COLUMN batch.readiness_wait.request_id IS '释放后由 Trigger 重建的 launch requestId；PENDING 时为空。';
COMMENT ON COLUMN batch.readiness_wait.trace_id IS '触发链路的 traceId，便于按链路排查移交与恢复过程。';
COMMENT ON COLUMN batch.readiness_wait.last_error_code IS '最近一次推进失败或终结的原因码（如 readiness-window-exceeded / fired-by-trigger）。';
COMMENT ON COLUMN batch.readiness_wait.released_at IS '就绪并成功驱动恢复启动的时间。';
COMMENT ON COLUMN batch.readiness_wait.timed_out_at IS '超窗终结的时间；从此批日结算不再被该等待阻塞。';

CREATE SEQUENCE batch.replay_operation_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.replay_operation (
    id bigint DEFAULT nextval('batch.replay_operation_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    operation_key uuid NOT NULL,
    operation_type character varying(32) NOT NULL,
    status character varying(32) NOT NULL,
    calendar_code character varying(128),
    from_date date,
    through_date date,
    scope character varying(32),
    execution_mode character varying(32),
    candidate_source character varying(32),
    scope_payload jsonb,
    result_policy character varying(64),
    config_version_policy character varying(64),
    config_version integer,
    source_workflow_run_id bigint,
    source_workflow_node_run_id bigint,
    source_job_instance_id bigint,
    target_request_id character varying(128),
    target_workflow_run_id bigint,
    request_hash character varying(64) NOT NULL,
    snapshot_hash character varying(64) NOT NULL,
    snapshot_payload jsonb NOT NULL,
    reason character varying(1024) NOT NULL,
    requested_by character varying(128) NOT NULL,
    approved_by character varying(128),
    total_count integer DEFAULT 0 NOT NULL,
    succeeded_count integer DEFAULT 0 NOT NULL,
    failed_count integer DEFAULT 0 NOT NULL,
    in_flight_count integer DEFAULT 0 NOT NULL,
    started_at timestamp with time zone,
    completed_at timestamp with time zone,
    trace_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT replay_operation_pkey PRIMARY KEY (id),
    CONSTRAINT uk_replay_operation_identity UNIQUE (tenant_id, operation_key),
    CONSTRAINT uk_replay_operation_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_replay_operation_day_range CHECK (((((operation_type)::text = 'BATCH_DAY_RANGE'::text) AND (calendar_code IS NOT NULL) AND (from_date IS NOT NULL) AND (through_date IS NOT NULL) AND (through_date >= from_date)) OR (((operation_type)::text <> 'BATCH_DAY_RANGE'::text) AND (from_date IS NULL) AND (through_date IS NULL)))),
    CONSTRAINT ck_replay_operation_nonnegative_counts CHECK (((total_count >= 0) AND (succeeded_count >= 0) AND (failed_count >= 0) AND (in_flight_count >= 0))),
    CONSTRAINT ck_replay_operation_status CHECK ((status IN ('PENDING_APPROVAL', 'REJECTED', 'RUNNING', 'SUCCEEDED', 'PARTIAL_FAILED', 'FAILED', 'CANCELLED'))),
    CONSTRAINT ck_replay_operation_type CHECK ((operation_type IN ('BATCH_DAY_RANGE', 'WORKFLOW_NODE', 'WORKFLOW_RUN'))),
    CONSTRAINT ck_replay_operation_workflow_target CHECK (((((operation_type)::text = 'BATCH_DAY_RANGE'::text) AND (source_workflow_run_id IS NULL) AND (source_workflow_node_run_id IS NULL)) OR (((operation_type)::text = 'WORKFLOW_NODE'::text) AND (source_workflow_run_id IS NOT NULL) AND (source_workflow_node_run_id IS NOT NULL) AND (source_job_instance_id IS NOT NULL)) OR (((operation_type)::text = 'WORKFLOW_RUN'::text) AND (source_workflow_run_id IS NOT NULL) AND (source_workflow_node_run_id IS NULL) AND (source_job_instance_id IS NULL))))
);
ALTER SEQUENCE batch.replay_operation_id_seq OWNED BY batch.replay_operation.id;
CREATE INDEX idx_replay_operation_tenant_source_workflow ON batch.replay_operation USING btree (tenant_id, source_workflow_run_id, created_at DESC) WHERE (source_workflow_run_id IS NOT NULL);
CREATE INDEX idx_replay_operation_tenant_status_created ON batch.replay_operation USING btree (tenant_id, status, created_at DESC);
CREATE UNIQUE INDEX uq_replay_operation_tenant_target_request ON batch.replay_operation USING btree (tenant_id, target_request_id) WHERE (target_request_id IS NOT NULL);
COMMENT ON TABLE batch.replay_operation IS 'ADR-049 重放操作及其审计根记录；日期会话独立执行并保留该操作身份。';
COMMENT ON COLUMN batch.replay_operation.operation_key IS '由预览生成并对客户端可见的稳定操作身份；同租户以相同键重复提交时返回同一操作。';
COMMENT ON COLUMN batch.replay_operation.operation_type IS '重放范围：日期区间、指定 Workflow 节点，或整个来源 WorkflowRun。';
COMMENT ON COLUMN batch.replay_operation.status IS '此重放操作持久化的审批、执行及终态。';
COMMENT ON COLUMN batch.replay_operation.execution_mode IS '重放操作选择的执行模式，包括正式重放或 dry-run。';
COMMENT ON COLUMN batch.replay_operation.scope_payload IS '此重放操作冻结的范围专属请求身份和参数。';
COMMENT ON COLUMN batch.replay_operation.result_policy IS '控制重放新结果如何版本化并生效的策略。';
COMMENT ON COLUMN batch.replay_operation.config_version_policy IS '选择重放所用冻结 Workflow 和 Job 配置版本的策略。';
COMMENT ON COLUMN batch.replay_operation.config_version IS '所选策略要求明确指定版本时记录的目标配置版本。';
COMMENT ON COLUMN batch.replay_operation.request_hash IS '规范化业务请求字段的指纹；用于检测操作键被不同输入重复使用。';
COMMENT ON COLUMN batch.replay_operation.snapshot_hash IS '将已批准操作绑定到经过审核的预览快照的哈希值。';
COMMENT ON COLUMN batch.replay_operation.snapshot_payload IS '审批和恢复所需的冻结来源、配置、结果版本、目标及副作用预览。';
COMMENT ON COLUMN batch.replay_operation.trace_id IS '可观测性关联标识；不参与操作身份或请求去重。';

CREATE SEQUENCE batch.result_version_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.result_version (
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
    CONSTRAINT result_version_pkey PRIMARY KEY (id),
    CONSTRAINT ck_result_version_dq_gate_status CHECK (((dq_gate_status IS NULL) OR (dq_gate_status IN ('PASS', 'WARN', 'BLOCKED')))),
    CONSTRAINT ck_result_version_payload_storage CHECK ((payload_storage IN ('INLINE_JSON', 'EXTERNAL_REF', 'FILE_RECORD'))),
    CONSTRAINT ck_result_version_promotion_policy CHECK ((promotion_policy IN ('AUTO_LATEST', 'MANUAL_APPROVAL'))),
    CONSTRAINT ck_result_version_status CHECK ((status IN ('PENDING', 'EFFECTIVE', 'SUPERSEDED', 'ARCHIVED', 'DRY_RUN')))
);
ALTER SEQUENCE batch.result_version_id_seq OWNED BY batch.result_version.id;
CREATE INDEX idx_result_version_archived_cleanup ON batch.result_version USING btree (updated_at, id) WHERE ((status)::text = 'ARCHIVED'::text);
CREATE INDEX idx_result_version_business_status ON batch.result_version USING btree (tenant_id, business_key, status);
CREATE INDEX idx_result_version_dry_run_retention ON batch.result_version USING btree (generated_at, id) WHERE ((status)::text = 'DRY_RUN'::text);
CREATE INDEX idx_result_version_job_instance ON batch.result_version USING btree (tenant_id, job_instance_id);
CREATE INDEX idx_result_version_status_generated ON batch.result_version USING btree (tenant_id, status, generated_at DESC);
CREATE INDEX idx_result_version_tenant_business_version ON batch.result_version USING btree (tenant_id, business_key, version_no DESC);
CREATE UNIQUE INDEX uk_result_version_business_version ON batch.result_version USING btree (tenant_id, business_key, version_no);
CREATE UNIQUE INDEX uk_result_version_effective ON batch.result_version USING btree (tenant_id, business_key) WHERE ((status)::text = 'EFFECTIVE'::text);
COMMENT ON TABLE batch.result_version IS '结果版本主模型 (ADR-017): 同 business_key 至多 1 EFFECTIVE; 重跑产生新版本';
COMMENT ON COLUMN batch.result_version.business_key IS '业务主键: job:{jobCode}:{bizDate} / workflow:{wfCode}:{bizDate} / job:{jobCode}:{bizDate}:p={partitionKey}';
COMMENT ON COLUMN batch.result_version.version_no IS '结果版本号。';
COMMENT ON COLUMN batch.result_version.status IS 'PENDING / EFFECTIVE / SUPERSEDED / ARCHIVED — 同 business_key 至多 1 EFFECTIVE';
COMMENT ON COLUMN batch.result_version.payload_storage IS 'INLINE_JSON: payload_json 直接存; EXTERNAL_REF: payload_ref 是 oss://...; FILE_RECORD: payload_ref 是 file_record:{id}';
COMMENT ON COLUMN batch.result_version.payload_json IS '结果版本载荷 JSON。';
COMMENT ON COLUMN batch.result_version.payload_ref IS '结果版本载荷的受控引用。';
COMMENT ON COLUMN batch.result_version.promotion_policy IS 'AUTO_LATEST: 立即 EFFECTIVE; MANUAL_APPROVAL: 创建 PENDING 等审批';
COMMENT ON COLUMN batch.result_version.dq_gate_status IS 'ADR-021 DQ gate 结果：PASS / WARN / BLOCKED；BLOCKED → promotion_policy 强制 MANUAL_APPROVAL';

CREATE SEQUENCE batch.retry_schedule_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.retry_schedule (
    id bigint DEFAULT nextval('batch.retry_schedule_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    related_type character varying(32) NOT NULL,
    related_id bigint NOT NULL,
    retry_policy character varying(32) NOT NULL,
    retry_count integer DEFAULT 0 NOT NULL,
    max_retry_count integer DEFAULT 0 NOT NULL,
    next_retry_at timestamp with time zone NOT NULL,
    retry_status character varying(32) NOT NULL,
    dedup_key character varying(256) NOT NULL,
    last_error_code character varying(64),
    last_error_message character varying(1024),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_error_key character varying(128),
    last_error_args jsonb,
    CONSTRAINT retry_schedule_pkey PRIMARY KEY (id),
    CONSTRAINT uk_retry_schedule_tenant_dedup UNIQUE (tenant_id, dedup_key),
    CONSTRAINT ck_retry_schedule_max_retry_count CHECK ((max_retry_count >= 0)),
    CONSTRAINT ck_retry_schedule_policy CHECK ((retry_policy IN ('FIXED', 'EXPONENTIAL'))),
    CONSTRAINT ck_retry_schedule_related_type CHECK ((related_type IN ('JOB_INSTANCE', 'JOB_PARTITION', 'JOB_TASK', 'PIPELINE_INSTANCE', 'FILE_DISPATCH'))),
    CONSTRAINT ck_retry_schedule_retry_count CHECK ((retry_count >= 0)),
    CONSTRAINT ck_retry_schedule_status CHECK ((retry_status IN ('WAITING', 'RUNNING', 'SUCCESS', 'FAILED', 'EXHAUSTED', 'CANCELLED')))
);
ALTER SEQUENCE batch.retry_schedule_id_seq OWNED BY batch.retry_schedule.id;
CREATE INDEX idx_retry_schedule_next_retry ON batch.retry_schedule USING btree (retry_status, next_retry_at);
COMMENT ON TABLE batch.retry_schedule IS '通用重试调度记录；关联业务对象并保存下一次执行时点。';
COMMENT ON COLUMN batch.retry_schedule.related_type IS '被重试的业务对象类型。';
COMMENT ON COLUMN batch.retry_schedule.retry_policy IS '重试退避策略。';
COMMENT ON COLUMN batch.retry_schedule.retry_count IS '当前已执行重试次数。';
COMMENT ON COLUMN batch.retry_schedule.max_retry_count IS '允许的最大重试次数。';
COMMENT ON COLUMN batch.retry_schedule.next_retry_at IS '下一次允许执行重试的时点。';
COMMENT ON COLUMN batch.retry_schedule.retry_status IS '重试计划状态。';
COMMENT ON COLUMN batch.retry_schedule.dedup_key IS '重试操作幂等键。';
COMMENT ON COLUMN batch.retry_schedule.last_error_key IS '同 pipeline_step_run.error_key (重试调度的最近一次)';
COMMENT ON COLUMN batch.retry_schedule.last_error_args IS '同 pipeline_step_run.error_args';

CREATE TABLE batch.scheduled_occurrence_coverage (
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    schedule_version integer NOT NULL,
    calendar_code character varying(128),
    coverage_from_at timestamp with time zone NOT NULL,
    coverage_through_at timestamp with time zone NOT NULL,
    last_success_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    configuration_revision bigint DEFAULT 0 NOT NULL,
    CONSTRAINT pk_scheduled_occurrence_coverage PRIMARY KEY (tenant_id, workflow_definition_id),
    CONSTRAINT fk_scheduled_occurrence_coverage_workflow FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id)
);
CREATE INDEX idx_scheduled_occurrence_coverage_calendar ON batch.scheduled_occurrence_coverage USING btree (tenant_id, calendar_code, coverage_through_at);
COMMENT ON TABLE batch.scheduled_occurrence_coverage IS '最近一次成功投影 Quartz 触发记录的覆盖水位；缺失或调度版本过期时禁止结算空日。';
COMMENT ON COLUMN batch.scheduled_occurrence_coverage.schedule_version IS '记录的覆盖区间内已完整投影的 Workflow 调度版本。';
COMMENT ON COLUMN batch.scheduled_occurrence_coverage.configuration_revision IS '此 occurrence 投影水位完整覆盖的租户配置修订号。';

CREATE SEQUENCE batch.scheduled_occurrence_fire_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.scheduled_occurrence_fire (
    id bigint DEFAULT nextval('batch.scheduled_occurrence_fire_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    scheduled_fire_time timestamp with time zone NOT NULL,
    fire_instance_id character varying(95) NOT NULL,
    refire_count integer NOT NULL,
    actual_fire_time timestamp with time zone NOT NULL,
    fire_kind character varying(32) NOT NULL,
    CONSTRAINT scheduled_occurrence_fire_pkey PRIMARY KEY (id),
    CONSTRAINT uk_scheduled_occurrence_fire_event UNIQUE (tenant_id, workflow_definition_id, scheduled_fire_time, fire_instance_id, refire_count),
    CONSTRAINT ck_scheduled_occurrence_fire_kind CHECK ((fire_kind IN ('SCHEDULED', 'CATCH_UP', 'MISFIRE_APPROVAL', 'READINESS_RETRY'))),
    CONSTRAINT fk_scheduled_occurrence_fire_workflow FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id) ON DELETE CASCADE
);
ALTER SEQUENCE batch.scheduled_occurrence_fire_id_seq OWNED BY batch.scheduled_occurrence_fire.id;
CREATE INDEX idx_scheduled_occurrence_fire_lookup ON batch.scheduled_occurrence_fire USING btree (tenant_id, workflow_definition_id, scheduled_fire_time, actual_fire_time, id);
COMMENT ON TABLE batch.scheduled_occurrence_fire IS 'Quartz 回调的实际触发观察记录；可有多次重试，历史缺失和观察写入失败不会回填。';

CREATE SEQUENCE batch.scheduled_occurrence_supersession_history_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.scheduled_occurrence_supersession_history (
    id bigint DEFAULT nextval('batch.scheduled_occurrence_supersession_history_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    scheduled_fire_time timestamp with time zone NOT NULL,
    from_status character varying(32) NOT NULL,
    to_status character varying(32) NOT NULL,
    schedule_version integer NOT NULL,
    calendar_code character varying(128),
    biz_date date,
    request_id character varying(128),
    changed_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    CONSTRAINT scheduled_occurrence_supersession_history_pkey PRIMARY KEY (id),
    CONSTRAINT ck_scheduled_occurrence_history_transition CHECK ((((from_status)::text = 'SUPERSEDED'::text) OR ((to_status)::text = 'SUPERSEDED'::text)))
);
ALTER SEQUENCE batch.scheduled_occurrence_supersession_history_id_seq OWNED BY batch.scheduled_occurrence_supersession_history.id;
CREATE INDEX idx_scheduled_occurrence_supersession_history_identity ON batch.scheduled_occurrence_supersession_history USING btree (tenant_id, workflow_definition_id, scheduled_fire_time, changed_at);
COMMENT ON TABLE batch.scheduled_occurrence_supersession_history IS '记录计划变更后定时 occurrence 被替代或重新激活的不可变审计信息。';
COMMENT ON COLUMN batch.scheduled_occurrence_supersession_history.from_status IS '替代或重新激活状态转换前的 occurrence 状态。';
COMMENT ON COLUMN batch.scheduled_occurrence_supersession_history.to_status IS '替代或重新激活状态转换后的 occurrence 状态。';
COMMENT ON COLUMN batch.scheduled_occurrence_supersession_history.schedule_version IS '与该状态转换关联的 Workflow 调度版本。';

CREATE SEQUENCE batch.trigger_launch_recovery_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.trigger_launch_recovery (
    id bigint DEFAULT nextval('batch.trigger_launch_recovery_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    request_id character varying(128) NOT NULL,
    envelope_ciphertext text NOT NULL,
    trace_id character varying(128),
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    recovery_status character varying(16) DEFAULT 'PENDING'::character varying NOT NULL,
    last_error_code character varying(128),
    last_error_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    recovery_generation bigint DEFAULT 0 NOT NULL,
    CONSTRAINT trigger_launch_recovery_pkey PRIMARY KEY (id),
    CONSTRAINT uk_trigger_launch_recovery_request UNIQUE (tenant_id, request_id),
    CONSTRAINT ck_trigger_launch_recovery_status CHECK ((recovery_status IN ('PENDING', 'DONE', 'REJECTED', 'DEAD')))
);
ALTER SEQUENCE batch.trigger_launch_recovery_id_seq OWNED BY batch.trigger_launch_recovery.id;
CREATE INDEX idx_trigger_launch_recovery_due ON batch.trigger_launch_recovery USING btree (recovery_status, next_attempt_at);
COMMENT ON TABLE batch.trigger_launch_recovery IS 'Kafka 消费有限重试耗尽后的启动意图；由周期扫描幂等重投，重试有上限并保留最后错误码。';
COMMENT ON COLUMN batch.trigger_launch_recovery.envelope_ciphertext IS '原始 launch envelope 的密文（SecretPayloadProtector），避免敏感参数明文落库。';
COMMENT ON COLUMN batch.trigger_launch_recovery.trace_id IS '触发链路的 traceId，便于按链路排查恢复过程。';
COMMENT ON COLUMN batch.trigger_launch_recovery.attempts IS '已重投次数；达到上限后置为 DEAD 并停止重投。';
COMMENT ON COLUMN batch.trigger_launch_recovery.next_attempt_at IS '下一次重投的可用时间（退避后）；扫描只处理已到期的 PENDING 记录。';
COMMENT ON COLUMN batch.trigger_launch_recovery.recovery_status IS 'PENDING=待重投 / DONE=已重投成功 / REJECTED=业务级永久拒绝 / DEAD=超过重试上限。';
COMMENT ON COLUMN batch.trigger_launch_recovery.last_error_code IS '最近一次重投失败的错误码（HTTP 状态或异常类名），用于运维定位。';
COMMENT ON COLUMN batch.trigger_launch_recovery.recovery_generation IS '死信重新入队时递增，隔离旧恢复调用的迟到失败回执。';

CREATE SEQUENCE batch.trigger_request_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.trigger_request (
    id bigint DEFAULT nextval('batch.trigger_request_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    request_id character varying(128) NOT NULL,
    trigger_type character varying(32) NOT NULL,
    job_code character varying(128),
    biz_date date,
    dedup_key character varying(256) NOT NULL,
    request_payload_hash character varying(128),
    request_status character varying(32) NOT NULL,
    related_job_instance_id bigint,
    trace_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    forward_retry_count integer DEFAULT 0 NOT NULL,
    dry_run boolean DEFAULT false NOT NULL,
    parent_workflow_run_id bigint,
    parent_node_code character varying(128),
    workflow_definition_id bigint,
    external_event_code character varying(128),
    external_event_source character varying(128),
    external_event_id character varying(256),
    launch_payload jsonb,
    CONSTRAINT trigger_request_pkey PRIMARY KEY (id),
    CONSTRAINT uk_trigger_request_tenant_request UNIQUE (tenant_id, request_id),
    CONSTRAINT ck_trigger_request_external_event_identity CHECK (((external_event_code IS NULL) OR (((trigger_type)::text = 'EVENT'::text) AND (length(btrim((external_event_code)::text)) > 0)))),
    CONSTRAINT ck_trigger_request_external_source_identity CHECK ((((external_event_source IS NULL) AND (external_event_id IS NULL)) OR (((trigger_type)::text = 'EVENT'::text) AND (external_event_code IS NOT NULL) AND (external_event_source IS NOT NULL) AND (external_event_id IS NOT NULL) AND (length(btrim((external_event_source)::text)) > 0) AND (length(btrim((external_event_id)::text)) > 0)))),
    CONSTRAINT ck_trigger_request_status CHECK ((request_status IN ('PENDING', 'PROCESSING', 'ACCEPTED', 'WAITING', 'DUPLICATE', 'REJECTED', 'LAUNCHED', 'FORWARD_FAILED', 'GIVE_UP'))),
    CONSTRAINT ck_trigger_request_target CHECK (((job_code IS NOT NULL) <> (workflow_definition_id IS NOT NULL))),
    CONSTRAINT ck_trigger_request_type CHECK ((trigger_type IN ('API', 'MANUAL', 'EVENT', 'CATCH_UP', 'SCHEDULED', 'RERUN'))),
    CONSTRAINT fk_trigger_request_workflow_definition FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id)
);
ALTER SEQUENCE batch.trigger_request_id_seq OWNED BY batch.trigger_request.id;
CREATE INDEX idx_trigger_request_created_at ON batch.trigger_request USING btree (created_at);
CREATE INDEX idx_trigger_request_job_biz_date ON batch.trigger_request USING btree (tenant_id, job_code, biz_date);
CREATE INDEX idx_trigger_request_parent_workflow ON batch.trigger_request USING btree (tenant_id, parent_workflow_run_id) WHERE (parent_workflow_run_id IS NOT NULL);
CREATE INDEX idx_trigger_request_stale_accepted ON batch.trigger_request USING btree (created_at, id) INCLUDE (tenant_id, request_id) WHERE (((request_status)::text = 'ACCEPTED'::text) AND (related_job_instance_id IS NULL));
CREATE INDEX idx_trigger_request_tenant_dedup ON batch.trigger_request USING btree (tenant_id, dedup_key);
CREATE UNIQUE INDEX uk_trigger_request_batch_day_catchup_root ON batch.trigger_request USING btree (tenant_id, dedup_key) WHERE (((trigger_type)::text = 'CATCH_UP'::text) AND (parent_workflow_run_id IS NULL) AND ("left"((dedup_key)::text, (length((tenant_id)::text) + length(':batch-day-catchup:'::text))) = ((tenant_id)::text || ':batch-day-catchup:'::text)));
CREATE UNIQUE INDEX uk_trigger_request_external_event_delivery ON batch.trigger_request USING btree (tenant_id, workflow_definition_id, external_event_source, external_event_id) WHERE (external_event_source IS NOT NULL);
CREATE UNIQUE INDEX uk_trigger_request_tenant_id ON batch.trigger_request USING btree (tenant_id, id);
COMMENT ON TABLE batch.trigger_request IS '触发请求幂等记录；Trigger 写入后由 Orchestrator 转换为作业启动。';
COMMENT ON COLUMN batch.trigger_request.request_id IS '外部或 Console 提供的请求标识。';
COMMENT ON COLUMN batch.trigger_request.trigger_type IS '触发来源类型。';
COMMENT ON COLUMN batch.trigger_request.dedup_key IS '触发幂等键；重复请求不得重复启动实例。';
COMMENT ON COLUMN batch.trigger_request.request_payload_hash IS '请求载荷哈希；用于幂等冲突诊断，不保存原始敏感载荷。';
COMMENT ON COLUMN batch.trigger_request.request_status IS '触发请求处理状态机。';
COMMENT ON COLUMN batch.trigger_request.related_job_instance_id IS '成功启动后关联的 job_instance 标识。';
COMMENT ON COLUMN batch.trigger_request.trace_id IS '触发链路标识。';
COMMENT ON COLUMN batch.trigger_request.forward_retry_count IS '转发到 Orchestrator 的已尝试次数。';
COMMENT ON COLUMN batch.trigger_request.dry_run IS 'ADR-026 dry-run 演练；trigger 入口标记，落到 LaunchRequest.dryRun → 后续 instance/partition/task 链';
COMMENT ON COLUMN batch.trigger_request.parent_workflow_run_id IS '内部 Job 节点启动所属的 WorkflowRun；顶层触发时为空。';
COMMENT ON COLUMN batch.trigger_request.parent_node_code IS '内部 Job 节点启动所属的 Workflow JOB 节点编码。';
COMMENT ON COLUMN batch.trigger_request.workflow_definition_id IS '顶层触发指定的 Workflow 目标；仅由 parent_workflow_run_id 所属的内部 Job 节点请求为空。';
COMMENT ON COLUMN batch.trigger_request.external_event_code IS 'EVENT 请求的外部事件身份；其他启动来源及内部 EVENT 请求为空。';
COMMENT ON COLUMN batch.trigger_request.external_event_source IS '发出事件的外部系统稳定身份。';
COMMENT ON COLUMN batch.trigger_request.external_event_id IS '在 external_event_source 范围内唯一的稳定事件标识。';
COMMENT ON COLUMN batch.trigger_request.launch_payload IS '原始受理的 LaunchRequest；审批和恢复时复用此载荷，不重新计算日期、区间或配置版本。';

CREATE TABLE batch.waiting_partition_scan_cursor (
    singleton_id smallint NOT NULL,
    last_partition_id bigint DEFAULT 0 NOT NULL,
    version bigint DEFAULT 0 NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    cycle_upper_id bigint DEFAULT 0 NOT NULL,
    cycle_dry_run boolean DEFAULT false NOT NULL,
    CONSTRAINT waiting_partition_scan_cursor_pkey PRIMARY KEY (singleton_id),
    CONSTRAINT ck_waiting_scan_cycle_bounds CHECK ((cycle_upper_id >= last_partition_id)),
    CONSTRAINT waiting_partition_scan_cursor_last_partition_id_check CHECK ((last_partition_id >= 0)),
    CONSTRAINT waiting_partition_scan_cursor_singleton_id_check CHECK ((singleton_id = 1)),
    CONSTRAINT waiting_partition_scan_cursor_version_check CHECK ((version >= 0))
);
COMMENT ON TABLE batch.waiting_partition_scan_cursor IS '等待分片全局扫描的共享轮转位置；不存放租户业务数据。';
COMMENT ON COLUMN batch.waiting_partition_scan_cursor.singleton_id IS '固定为 1 的单例键。';
COMMENT ON COLUMN batch.waiting_partition_scan_cursor.last_partition_id IS '上一批扫描末尾分片 ID；0 表示从头扫描。';
COMMENT ON COLUMN batch.waiting_partition_scan_cursor.version IS '扫描位置的乐观并发版本。';
COMMENT ON COLUMN batch.waiting_partition_scan_cursor.updated_at IS '扫描位置最近更新时刻。';
COMMENT ON COLUMN batch.waiting_partition_scan_cursor.cycle_upper_id IS '当前扫描轮次的分片 ID 上界；0 表示开始新轮次。';
COMMENT ON COLUMN batch.waiting_partition_scan_cursor.cycle_dry_run IS '当前轮次是否正在扫描演练分片；正式分片阶段为 false。';

CREATE SEQUENCE batch.worker_report_outbox_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;

CREATE TABLE batch.worker_report_outbox (
    id bigint DEFAULT nextval('batch.worker_report_outbox_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    task_id bigint NOT NULL,
    partition_invocation_id character varying(128) DEFAULT ''::character varying NOT NULL,
    trace_id character varying(128),
    payload_json jsonb NOT NULL,
    publish_status character varying(32) NOT NULL,
    attempt_count integer NOT NULL,
    next_attempt_at bigint NOT NULL,
    created_at bigint NOT NULL,
    updated_at bigint NOT NULL,
    claim_token character varying(64),
    CONSTRAINT worker_report_outbox_pkey PRIMARY KEY (id),
    CONSTRAINT uq_worker_report_outbox_tenant_task_invocation UNIQUE (tenant_id, task_id, partition_invocation_id),
    CONSTRAINT ck_worker_report_outbox_publish_status CHECK ((publish_status IN ('NEW', 'PUBLISHING', 'PUBLISHED', 'FAILED', 'GIVE_UP')))
);
ALTER SEQUENCE batch.worker_report_outbox_id_seq OWNED BY batch.worker_report_outbox.id;
CREATE INDEX idx_worker_report_outbox_poll ON batch.worker_report_outbox USING btree (publish_status, next_attempt_at);
COMMENT ON TABLE batch.worker_report_outbox IS 'Worker 本地结果回报 Outbox 的平台持久化实现。';
COMMENT ON COLUMN batch.worker_report_outbox.partition_invocation_id IS 'Worker 本地执行调用标识。';
COMMENT ON COLUMN batch.worker_report_outbox.trace_id IS 'Worker 回报链路标识。';
COMMENT ON COLUMN batch.worker_report_outbox.payload_json IS '待回报 Orchestrator 的结果载荷 JSON。';
COMMENT ON COLUMN batch.worker_report_outbox.publish_status IS '回报投递状态。';
COMMENT ON COLUMN batch.worker_report_outbox.claim_token IS '当前投递领取凭据；重新入队、陈旧回收或完成本次尝试后失效';

CREATE SEQUENCE batch.batch_day_replay_session_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.batch_day_replay_session (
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
    CONSTRAINT batch_day_replay_session_pkey PRIMARY KEY (id),
    CONSTRAINT uk_batch_day_replay_session_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_replay_session_candidate_source CHECK ((candidate_source IN ('EXISTING_INSTANCES', 'SCHEDULE_PLAN'))),
    CONSTRAINT ck_replay_session_config_version_policy CHECK (((config_version_policy IS NULL) OR (config_version_policy IN ('USE_ORIGINAL_CONFIG', 'USE_LATEST_CONFIG', 'USE_SPECIFIED_VERSION', 'SNAPSHOT_JOB_DEFINITION_VERSION_ON_CREATE')))),
    CONSTRAINT ck_replay_session_dry_run_contract CHECK ((((execution_mode)::text <> 'DRY_RUN'::text) OR (((scope)::text <> 'OUTPUTS_ONLY'::text) AND ((result_policy)::text = 'DRY_RUN_ONLY'::text)))),
    CONSTRAINT ck_replay_session_execution_mode CHECK ((execution_mode IN ('REPLAY', 'DRY_RUN'))),
    CONSTRAINT ck_replay_session_result_policy CHECK ((result_policy IN ('CREATE_NEW_VERSION', 'KEEP_BOTH', 'MANUAL_CONFIRM_EFFECTIVE', 'DRY_RUN_ONLY'))),
    CONSTRAINT ck_replay_session_scope CHECK ((scope IN ('ALL', 'ALL_FAILED', 'SUBSET_JOB_CODES', 'OUTPUTS_ONLY'))),
    CONSTRAINT ck_replay_session_status CHECK ((status IN ('PENDING_APPROVAL', 'RUNNING', 'SUCCEEDED', 'PARTIAL_FAILED', 'CANCELLED'))),
    CONSTRAINT fk_replay_session_operation_tenant FOREIGN KEY (tenant_id, replay_operation_id) REFERENCES batch.replay_operation(tenant_id, id)
);
ALTER SEQUENCE batch.batch_day_replay_session_id_seq OWNED BY batch.batch_day_replay_session.id;
CREATE INDEX idx_replay_session_operation ON batch.batch_day_replay_session USING btree (tenant_id, replay_operation_id, biz_date) WHERE (replay_operation_id IS NOT NULL);
CREATE INDEX idx_replay_session_tenant_bizdate ON batch.batch_day_replay_session USING btree (tenant_id, calendar_code, biz_date, created_at DESC);
CREATE INDEX idx_replay_session_tenant_status ON batch.batch_day_replay_session USING btree (tenant_id, status, created_at DESC);
CREATE UNIQUE INDEX uk_replay_session_active ON batch.batch_day_replay_session USING btree (tenant_id, calendar_code, biz_date) WHERE (status IN ('PENDING_APPROVAL', 'RUNNING'));
COMMENT ON TABLE batch.batch_day_replay_session IS '批量日重放会话聚合；跟踪指定日历日的作业重跑范围和结果。';
COMMENT ON COLUMN batch.batch_day_replay_session.scope IS 'ALL: 当日所有 SUCCESS/FAILED; ALL_FAILED: 当日 FAILED/PARTIAL_FAILED; SUBSET_JOB_CODES: scope_payload 列出 jobCode; OUTPUTS_ONLY: promote 历史版本不重跑';
COMMENT ON COLUMN batch.batch_day_replay_session.scope_payload IS 'SUBSET_JOB_CODES 时存 {"jobCodes": [...]}, OUTPUTS_ONLY 时存 {"versionIds": [...]}';
COMMENT ON COLUMN batch.batch_day_replay_session.result_policy IS '同 RerunRequest.resultPolicy: CREATE_NEW_VERSION / KEEP_BOTH / MANUAL_CONFIRM_EFFECTIVE';
COMMENT ON COLUMN batch.batch_day_replay_session.config_version_policy IS '配置版本选择策略。';
COMMENT ON COLUMN batch.batch_day_replay_session.config_version IS '重放时固定的配置版本。';
COMMENT ON COLUMN batch.batch_day_replay_session.status IS '批量日重放会话状态。';
COMMENT ON COLUMN batch.batch_day_replay_session.trace_id IS '批量日重放链路标识。';
COMMENT ON COLUMN batch.batch_day_replay_session.execution_mode IS 'REPLAY=正式重放；DRY_RUN=无业务副作用整日演练。';
COMMENT ON COLUMN batch.batch_day_replay_session.candidate_source IS 'EXISTING_INSTANCES=历史实例；SCHEDULE_PLAN=按调度计划生成候选。';
COMMENT ON COLUMN batch.batch_day_replay_session.replay_operation_id IS '日期区间重放所属的 ADR-049 父操作；现有单日会话 API 创建的记录为 NULL。';

CREATE TABLE batch.replay_operation_preview_token (
    tenant_id character varying(64) NOT NULL,
    token_hash character varying(64) NOT NULL,
    operation_key uuid NOT NULL,
    request_hash character varying(64) NOT NULL,
    snapshot_hash character varying(64) NOT NULL,
    snapshot_payload jsonb NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    consumed_at timestamp with time zone,
    operation_id bigint,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_replay_operation_preview_token PRIMARY KEY (tenant_id, token_hash),
    CONSTRAINT uk_replay_operation_preview_identity UNIQUE (tenant_id, operation_key),
    CONSTRAINT fk_replay_operation_preview_operation_tenant FOREIGN KEY (tenant_id, operation_id) REFERENCES batch.replay_operation(tenant_id, id)
);
CREATE INDEX idx_replay_operation_preview_expiry ON batch.replay_operation_preview_token USING btree (expires_at);
COMMENT ON TABLE batch.replay_operation_preview_token IS '短时有效、租户隔离的一次性预览凭证；仅保存令牌摘要和冻结的预览快照。';
COMMENT ON COLUMN batch.replay_operation_preview_token.token_hash IS '一次性预览密钥的 SHA-256 摘要；原始令牌仅返回给调用方。';
COMMENT ON COLUMN batch.replay_operation_preview_token.request_hash IS '与此预览凭证绑定的规范化请求字段指纹。';
COMMENT ON COLUMN batch.replay_operation_preview_token.snapshot_hash IS '用于在凭证消费前验证已审核预览快照未发生变化的哈希值。';
COMMENT ON COLUMN batch.replay_operation_preview_token.snapshot_payload IS '与此凭证绑定、并在一次性提交前校验的预览快照。';

CREATE SEQUENCE batch.asset_partition_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.asset_partition (
    id bigint DEFAULT nextval('batch.asset_partition_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    asset_id bigint NOT NULL,
    asset_code character varying(128) NOT NULL,
    partition_key character varying(256) NOT NULL,
    biz_date date NOT NULL,
    freshness_status character varying(32) NOT NULL,
    result_version_id bigint,
    business_key character varying(256) NOT NULL,
    job_instance_id bigint,
    effective_at timestamp with time zone,
    payload_storage character varying(32),
    payload_ref character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT asset_partition_pkey PRIMARY KEY (id),
    CONSTRAINT uk_asset_partition_tenant_asset_partition UNIQUE (tenant_id, asset_code, partition_key),
    CONSTRAINT ck_asset_partition_freshness_status CHECK (((freshness_status)::text = 'EFFECTIVE'::text)),
    CONSTRAINT asset_partition_asset_id_fkey FOREIGN KEY (asset_id) REFERENCES batch.data_asset(id),
    CONSTRAINT asset_partition_result_version_id_fkey FOREIGN KEY (result_version_id) REFERENCES batch.result_version(id)
);
ALTER SEQUENCE batch.asset_partition_id_seq OWNED BY batch.asset_partition.id;
CREATE INDEX idx_asset_partition_asset_id ON batch.asset_partition USING btree (tenant_id, asset_id);
CREATE INDEX idx_asset_partition_tenant_asset_biz_date ON batch.asset_partition USING btree (tenant_id, asset_code, biz_date);
CREATE INDEX idx_asset_partition_tenant_business_key ON batch.asset_partition USING btree (tenant_id, business_key);
CREATE INDEX idx_asset_partition_tenant_freshness_updated ON batch.asset_partition USING btree (tenant_id, freshness_status, updated_at DESC);
CREATE INDEX idx_asset_partition_tenant_result_version ON batch.asset_partition USING btree (tenant_id, result_version_id) WHERE (result_version_id IS NOT NULL);
COMMENT ON TABLE batch.asset_partition IS 'BFS 最小资产分区新鲜度读模型;由 EFFECTIVE result_version 物化刷新';
COMMENT ON COLUMN batch.asset_partition.partition_key IS '分区键;JOB 类型第一阶段固定为 biz_date ISO 字符串';
COMMENT ON COLUMN batch.asset_partition.freshness_status IS '新鲜度状态;当前只物化 EFFECTIVE,非生效版本不写入本表';
COMMENT ON COLUMN batch.asset_partition.result_version_id IS '当前分区对应的 EFFECTIVE result_version.id';
COMMENT ON COLUMN batch.asset_partition.payload_storage IS '资产分区载荷存储介质标识。';
COMMENT ON COLUMN batch.asset_partition.payload_ref IS '资产分区载荷的受控引用。';

CREATE SEQUENCE batch.batch_day_waiting_launch_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.batch_day_waiting_launch (
    id bigint DEFAULT nextval('batch.batch_day_waiting_launch_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    job_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    request_id character varying(128) NOT NULL,
    trace_id character varying(128),
    trigger_type character varying(32) NOT NULL,
    wait_reason character varying(128) NOT NULL,
    launch_payload jsonb NOT NULL,
    wait_status character varying(32) DEFAULT 'WAITING'::character varying NOT NULL,
    released_at timestamp with time zone,
    released_by character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT batch_day_waiting_launch_pkey PRIMARY KEY (id),
    CONSTRAINT uk_batch_day_waiting_launch_request UNIQUE (tenant_id, request_id),
    CONSTRAINT ck_batch_day_waiting_launch_status CHECK ((wait_status IN ('WAITING', 'RELEASED', 'REJECTED', 'CANCELLED'))),
    CONSTRAINT fk_batch_day_wait_launch_trigger_request FOREIGN KEY (tenant_id, request_id) REFERENCES batch.trigger_request(tenant_id, request_id)
);
ALTER SEQUENCE batch.batch_day_waiting_launch_id_seq OWNED BY batch.batch_day_waiting_launch.id;
CREATE INDEX idx_batch_day_waiting_launch_status ON batch.batch_day_waiting_launch USING btree (wait_status, tenant_id, calendar_code, biz_date);
COMMENT ON TABLE batch.batch_day_waiting_launch IS '受前序批量日闸门阻塞的启动意图；释放前不创建 job_instance。';
COMMENT ON COLUMN batch.batch_day_waiting_launch.trace_id IS '待启动请求的链路标识。';
COMMENT ON COLUMN batch.batch_day_waiting_launch.trigger_type IS '生成待启动请求的触发类型。';
COMMENT ON COLUMN batch.batch_day_waiting_launch.launch_payload IS '待启动实例的参数快照 JSON。';
COMMENT ON COLUMN batch.batch_day_waiting_launch.wait_status IS '等待批量日条件的状态。';

CREATE SEQUENCE batch.expected_work_occurrence_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.expected_work_occurrence (
    id bigint DEFAULT nextval('batch.expected_work_occurrence_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    calendar_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    workflow_definition_id bigint NOT NULL,
    source_type character varying(24) NOT NULL,
    source_key character varying(256) NOT NULL,
    generation integer DEFAULT 1 NOT NULL,
    expected_at timestamp with time zone,
    due_at timestamp with time zone,
    occurrence_status character varying(24) DEFAULT 'EXPECTED'::character varying NOT NULL,
    trigger_request_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    missing_input_alerted_at timestamp with time zone,
    CONSTRAINT expected_work_occurrence_pkey PRIMARY KEY (id),
    CONSTRAINT uk_expected_work_identity UNIQUE (tenant_id, calendar_code, workflow_definition_id, source_type, source_key, biz_date, generation),
    CONSTRAINT ck_expected_work_generation_positive CHECK ((generation > 0)),
    CONSTRAINT ck_expected_work_source_type CHECK ((source_type IN ('FILE_GROUP', 'EXTERNAL_EVENT', 'WORKFLOW'))),
    CONSTRAINT ck_expected_work_status CHECK ((occurrence_status IN ('EXPECTED', 'ARRIVED', 'SATISFIED', 'EXPIRED', 'CANCELLED'))),
    CONSTRAINT fk_expected_work_trigger_request FOREIGN KEY (tenant_id, trigger_request_id) REFERENCES batch.trigger_request(tenant_id, request_id),
    CONSTRAINT fk_expected_work_workflow FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id)
);
ALTER SEQUENCE batch.expected_work_occurrence_id_seq OWNED BY batch.expected_work_occurrence.id;
CREATE INDEX idx_expected_work_day_status ON batch.expected_work_occurrence USING btree (tenant_id, calendar_code, biz_date, occurrence_status);
CREATE INDEX idx_expected_work_due_unalerted ON batch.expected_work_occurrence USING btree (tenant_id, calendar_code, biz_date, due_at, id) WHERE (((occurrence_status)::text = 'EXPECTED'::text) AND (due_at IS NOT NULL) AND (missing_input_alerted_at IS NULL));
COMMENT ON TABLE batch.expected_work_occurrence IS '某租户日历业务日预期到达的事件或文件工作；未终结的记录会阻止自动结算空日。';
COMMENT ON COLUMN batch.expected_work_occurrence.workflow_definition_id IS '此预期项所代表业务日义务所属的 Workflow。';
COMMENT ON COLUMN batch.expected_work_occurrence.source_type IS '负责此预期工作义务的生产者类别。';
COMMENT ON COLUMN batch.expected_work_occurrence.source_key IS '预期项生产者提供的稳定身份，例如文件组配置及其对应的发生序号。';
COMMENT ON COLUMN batch.expected_work_occurrence.generation IS '单调递增的义务代次；重新打开时创建新的 EXPECTED 记录，并保留此前的终态记录。';
COMMENT ON COLUMN batch.expected_work_occurrence.occurrence_status IS '预期工作的生命周期，涵盖到达、满足、过期或取消。';
COMMENT ON COLUMN batch.expected_work_occurrence.missing_input_alerted_at IS '逾期 EXPECTED occurrence 首次发出缺少输入告警的时刻；此字段不会解除或使该义务过期。';

CREATE SEQUENCE batch.job_dependency_waiting_launch_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.job_dependency_waiting_launch (
    id bigint DEFAULT nextval('batch.job_dependency_waiting_launch_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    request_id character varying(128) NOT NULL,
    job_code character varying(128) NOT NULL,
    biz_date date NOT NULL,
    dependency_snapshot jsonb NOT NULL,
    launch_payload jsonb NOT NULL,
    wait_status character varying(24) DEFAULT 'WAITING'::character varying NOT NULL,
    attempt_count integer DEFAULT 0 NOT NULL,
    last_not_ready_reason character varying(512),
    last_checked_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    released_at timestamp with time zone,
    timeout_alerted_at timestamp with time zone,
    CONSTRAINT job_dependency_waiting_launch_pkey PRIMARY KEY (id),
    CONSTRAINT uk_job_dependency_wait_request UNIQUE (tenant_id, request_id),
    CONSTRAINT ck_job_dependency_wait_attempt CHECK ((attempt_count >= 0)),
    CONSTRAINT ck_job_dependency_wait_status CHECK ((wait_status IN ('WAITING', 'RELEASED', 'CANCELLED'))),
    CONSTRAINT fk_job_dependency_wait_request FOREIGN KEY (tenant_id, request_id) REFERENCES batch.trigger_request(tenant_id, request_id)
);
ALTER SEQUENCE batch.job_dependency_waiting_launch_id_seq OWNED BY batch.job_dependency_waiting_launch.id;
CREATE INDEX idx_job_dependency_wait_due ON batch.job_dependency_waiting_launch USING btree (tenant_id, wait_status, updated_at, id);
CREATE INDEX idx_job_dependency_wait_tenant_id ON batch.job_dependency_waiting_launch USING btree (tenant_id, id);
COMMENT ON TABLE batch.job_dependency_waiting_launch IS '持久化尚未满足作业上游就绪条件的 Launch 请求；保留原业务日、依赖规则快照和完整请求参数供恢复器重放';
COMMENT ON COLUMN batch.job_dependency_waiting_launch.dependency_snapshot IS '首次进入等待时的上游作业编码快照，恢复时不因配置变更漂移';
COMMENT ON COLUMN batch.job_dependency_waiting_launch.launch_payload IS '完整 LaunchRequest JSON 快照，重启及事件重投后用于幂等恢复';
COMMENT ON COLUMN batch.job_dependency_waiting_launch.wait_status IS '依赖请求生命周期：WAITING 等待上游，RELEASED 已释放，CANCELLED 已取消';
COMMENT ON COLUMN batch.job_dependency_waiting_launch.timeout_alerted_at IS '一次性超时告警的 CAS 认领时刻；不改变 WAITING 状态。';

CREATE SEQUENCE batch.job_instance_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;

CREATE TABLE batch.job_instance (
    id bigint DEFAULT nextval('batch.job_instance_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_definition_id bigint NOT NULL,
    trigger_request_id bigint,
    job_code character varying(128) NOT NULL,
    instance_no character varying(128) NOT NULL,
    biz_date date NOT NULL,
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
    CONSTRAINT job_instance_p_pkey PRIMARY KEY (id, biz_date),
    CONSTRAINT uk_job_instance_tenant_dedup_attempt UNIQUE (tenant_id, dedup_key, run_attempt, biz_date),
    CONSTRAINT uk_job_instance_tenant_instance_no UNIQUE (tenant_id, instance_no, biz_date),
    CONSTRAINT ck_job_instance_cancelled_partition_count CHECK ((cancelled_partition_count >= 0)),
    CONSTRAINT ck_job_instance_data_interval_pair CHECK ((((data_interval_start IS NULL) AND (data_interval_end IS NULL)) OR ((data_interval_start IS NOT NULL) AND (data_interval_end IS NOT NULL) AND (data_interval_start < data_interval_end)))),
    CONSTRAINT ck_job_instance_expected_duration_seconds CHECK ((expected_duration_seconds >= 0)),
    CONSTRAINT ck_job_instance_expected_partition_count CHECK ((expected_partition_count >= 0)),
    CONSTRAINT ck_job_instance_failed_partition_count CHECK ((failed_partition_count >= 0)),
    CONSTRAINT ck_job_instance_failure_class CHECK (((failure_class IS NULL) OR (failure_class IN ('INFRASTRUCTURE', 'DATA_QUALITY', 'BUSINESS_RULE', 'CONFIG', 'UPSTREAM_DELAY', 'TIMEOUT', 'UNKNOWN')))),
    CONSTRAINT ck_job_instance_priority CHECK (((priority >= 1) AND (priority <= 9))),
    CONSTRAINT ck_job_instance_run_attempt CHECK ((run_attempt >= 1)),
    CONSTRAINT ck_job_instance_status CHECK ((instance_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING', 'PAUSED', 'PARTIAL_FAILED', 'SUCCESS', 'FAILED', 'CANCELLED', 'TERMINATED', 'SUCCESS_DRY_RUN', 'FAILED_DRY_RUN'))),
    CONSTRAINT ck_job_instance_success_partition_count CHECK ((success_partition_count >= 0)),
    CONSTRAINT ck_job_instance_terminated_partition_count CHECK ((terminated_partition_count >= 0)),
    CONSTRAINT ck_job_instance_trigger_source CHECK (((trigger_request_id IS NOT NULL) OR ((trigger_type)::text = 'MANUAL'::text))),
    CONSTRAINT ck_job_instance_trigger_type CHECK ((trigger_type IN ('SCHEDULED', 'API', 'MANUAL', 'EVENT', 'CATCH_UP', 'RERUN'))),
    CONSTRAINT fk_job_instance_job_definition_tenant FOREIGN KEY (tenant_id, job_definition_id) REFERENCES batch.job_definition(tenant_id, id),
    CONSTRAINT fk_job_instance_trigger_request_tenant FOREIGN KEY (tenant_id, trigger_request_id) REFERENCES batch.trigger_request(tenant_id, id)
) PARTITION BY RANGE (biz_date);
ALTER SEQUENCE batch.job_instance_id_seq OWNED BY batch.job_instance.id;

DO $$
DECLARE
    m INT;
    start_month DATE;
    end_month DATE;
    pname TEXT;
BEGIN
    FOR m IN -23..12 LOOP
        start_month := date_trunc('month', CURRENT_DATE) + (m || ' months')::interval;
        end_month := start_month + interval '1 month';
        pname := 'job_instance_p_' || to_char(start_month, 'YYYY_MM');
        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS batch.%I PARTITION OF batch.job_instance '
            'FOR VALUES FROM (%L) TO (%L)',
            pname, start_month, end_month);
    END LOOP;
    EXECUTE 'CREATE TABLE IF NOT EXISTS batch.job_instance_p_default '
            'PARTITION OF batch.job_instance DEFAULT';
END $$;

CREATE INDEX idx_job_instance_effective_watermark ON batch.job_instance USING btree (tenant_id, job_definition_id, finished_at DESC NULLS LAST, id DESC) WHERE (((instance_status)::text = 'SUCCESS'::text) AND (replay_session_id IS NULL) AND (rerun_flag = false) AND (high_water_mark_out IS NOT NULL) AND ((high_water_mark_out)::text <> ''::text));
CREATE INDEX idx_job_instance_failed_partition_monitoring ON batch.job_instance USING btree (finished_at, tenant_id, id) WHERE ((failed_partition_count > 0) AND (instance_status IN ('FAILED', 'PARTIAL_FAILED')) AND (dry_run = false));
CREATE INDEX idx_job_instance_p_active_tenant_created ON batch.job_instance USING btree (tenant_id, created_at) WHERE (instance_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING'));
CREATE INDEX idx_job_instance_p_batch_lookup ON batch.job_instance USING btree (tenant_id, job_code, biz_date, batch_no);
CREATE INDEX idx_job_instance_p_calendar_bizdate ON batch.job_instance USING btree (tenant_id, calendar_code, biz_date) WHERE (calendar_code IS NOT NULL);
CREATE INDEX idx_job_instance_p_created_at ON batch.job_instance USING btree (created_at);
CREATE INDEX idx_job_instance_p_failure_class ON batch.job_instance USING btree (tenant_id, failure_class, finished_at DESC) WHERE (failure_class IS NOT NULL);
CREATE INDEX idx_job_instance_p_finished_at ON batch.job_instance USING btree (finished_at) WHERE (finished_at IS NOT NULL);
CREATE INDEX idx_job_instance_p_job_code ON batch.job_instance USING btree (tenant_id, job_code, biz_date);
CREATE INDEX idx_job_instance_p_job_status ON batch.job_instance USING btree (tenant_id, job_code, instance_status);
CREATE INDEX idx_job_instance_p_parent_instance_tenant ON batch.job_instance USING btree (parent_instance_id, tenant_id) WHERE (parent_instance_id IS NOT NULL);
CREATE INDEX idx_job_instance_p_related_file ON batch.job_instance USING btree (tenant_id, related_file_id);
CREATE INDEX idx_job_instance_p_sla_tracking ON batch.job_instance USING btree (instance_status, deadline_at, sla_alerted_at);
CREATE INDEX idx_job_instance_p_status ON batch.job_instance USING btree (tenant_id, instance_status, biz_date);
CREATE INDEX idx_job_instance_p_tenant_bizdate_status ON batch.job_instance USING btree (tenant_id, biz_date DESC, instance_status);
CREATE INDEX idx_job_instance_p_tenant_status_started ON batch.job_instance USING btree (tenant_id, instance_status, started_at DESC);
CREATE INDEX idx_job_instance_p_trace_id ON batch.job_instance USING btree (trace_id);
CREATE INDEX idx_job_instance_start_grace_pending ON batch.job_instance USING btree (tenant_id, job_definition_id, biz_date, id) WHERE ((dry_run = false) AND (execution_started_at IS NULL) AND (finished_at IS NULL) AND (instance_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING')));
CREATE INDEX idx_job_instance_trigger_request_id ON batch.job_instance USING btree (trigger_request_id, tenant_id) WHERE (trigger_request_id IS NOT NULL);
CREATE UNIQUE INDEX uk_job_instance_tenant_id_biz_date ON batch.job_instance USING btree (tenant_id, id, biz_date);
COMMENT ON TABLE batch.job_instance IS '一次作业运行实例；状态机和批量日执行的权威运行态。';
COMMENT ON COLUMN batch.job_instance.trigger_type IS '本实例的实际触发来源。';
COMMENT ON COLUMN batch.job_instance.instance_status IS '实例状态机；终态不得被后续写入复活。';
COMMENT ON COLUMN batch.job_instance.worker_group IS '本实例调度目标 worker 组快照。';
COMMENT ON COLUMN batch.job_instance.priority IS '本实例调度优先级快照。';
COMMENT ON COLUMN batch.job_instance.dedup_key IS '调用方或调度器提供的业务幂等键；与 run_attempt 组成实例幂等语义。';
COMMENT ON COLUMN batch.job_instance.version IS 'CAS 乐观锁版本。';
COMMENT ON COLUMN batch.job_instance.trace_id IS '端到端可观测链路标识。';
COMMENT ON COLUMN batch.job_instance.params_snapshot IS '创建时冻结的定义参数 JSON；运行期间不追随定义变更。';
COMMENT ON COLUMN batch.job_instance.retry_flag IS '是否由失败重试或重放创建的实例。';
COMMENT ON COLUMN batch.job_instance.result_summary IS '实例汇总结果 JSON；由任务完成后聚合写入。';
COMMENT ON COLUMN batch.job_instance.run_attempt IS '同一 dedup_key 的运行尝试号；重跑递增且参与唯一约束。';
COMMENT ON COLUMN batch.job_instance.job_definition_version IS '启动实例时固定的任务定义版本。';
COMMENT ON COLUMN batch.job_instance.rerun_policy_snapshot IS '启动实例时固定的重跑策略快照 JSON。';
COMMENT ON COLUMN batch.job_instance.failure_class IS '失败分类；驱动按失败类别的重试策略。';
COMMENT ON COLUMN batch.job_instance.cancelled_partition_count IS '以 CANCELLED 状态完成的分区数量。';
COMMENT ON COLUMN batch.job_instance.terminated_partition_count IS '以 TERMINATED 状态完成的分区数量。';
COMMENT ON COLUMN batch.job_instance.execution_started_at IS '当前租约所有者在执行线程进入适配器前确认的首次执行入口时间；与 started_at 派发时间独立。';

CREATE SEQUENCE batch.scheduled_occurrence_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.scheduled_occurrence (
    id bigint DEFAULT nextval('batch.scheduled_occurrence_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    workflow_code character varying(128) NOT NULL,
    schedule_version integer NOT NULL,
    calendar_code character varying(128),
    scheduled_fire_time timestamp with time zone NOT NULL,
    biz_date date,
    occurrence_status character varying(32) DEFAULT 'PLANNED'::character varying NOT NULL,
    request_id character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_rejection_reason character varying(512),
    misfire_detected_at timestamp with time zone,
    readiness_deferred_since timestamp with time zone,
    readiness_deadline timestamp with time zone,
    CONSTRAINT scheduled_occurrence_pkey PRIMARY KEY (id),
    CONSTRAINT uk_scheduled_occurrence_fire UNIQUE (tenant_id, workflow_definition_id, scheduled_fire_time),
    CONSTRAINT uk_scheduled_occurrence_request_identity UNIQUE (tenant_id, workflow_definition_id, scheduled_fire_time, biz_date, request_id),
    CONSTRAINT ck_scheduled_occurrence_closed_rejection CHECK ((((occurrence_status)::text <> 'CLOSED_DAY_REJECTED'::text) OR ((last_rejection_reason IS NOT NULL) AND (request_id IS NULL)))),
    CONSTRAINT ck_scheduled_occurrence_status CHECK ((occurrence_status IN ('PLANNED', 'REQUESTED', 'WAITING_READINESS', 'MISFIRE_PENDING', 'SKIPPED_CALENDAR', 'MISFIRE_SKIPPED', 'READINESS_TIMEOUT', 'CLOSED_DAY_REJECTED', 'SUPERSEDED'))),
    CONSTRAINT fk_scheduled_occurrence_trigger_request FOREIGN KEY (tenant_id, request_id) REFERENCES batch.trigger_request(tenant_id, request_id),
    CONSTRAINT fk_scheduled_occurrence_workflow FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id)
);
ALTER SEQUENCE batch.scheduled_occurrence_id_seq OWNED BY batch.scheduled_occurrence.id;
CREATE INDEX idx_scheduled_occurrence_day_status ON batch.scheduled_occurrence USING btree (tenant_id, calendar_code, biz_date, occurrence_status);
CREATE INDEX idx_scheduled_occurrence_readiness_deadline ON batch.scheduled_occurrence USING btree (readiness_deadline) WHERE ((occurrence_status)::text = 'WAITING_READINESS'::text);
CREATE INDEX idx_scheduled_occurrence_workflow_version ON batch.scheduled_occurrence USING btree (tenant_id, workflow_definition_id, schedule_version, scheduled_fire_time);
COMMENT ON TABLE batch.scheduled_occurrence IS 'Quartz 计划触发的投影记录，用于核对预期工作；属于 Trigger 控制面状态，不是请求或执行记录。';
COMMENT ON COLUMN batch.scheduled_occurrence.schedule_version IS '生成此 Quartz 触发投影时使用的 Workflow 调度版本。';
COMMENT ON COLUMN batch.scheduled_occurrence.scheduled_fire_time IS '原始 Quartz 计划触发身份，精确到 epoch 毫秒；与定时请求去重键一致。';
COMMENT ON COLUMN batch.scheduled_occurrence.biz_date IS '由共享 Trigger 日历解析器计算；NULL 表示日历解析结果为 SKIP。';
COMMENT ON COLUMN batch.scheduled_occurrence.occurrence_status IS '预期触发的生命周期状态，与 TriggerRequest 和 WorkflowRun 状态相互独立。';
COMMENT ON COLUMN batch.scheduled_occurrence.last_rejection_reason IS '观测到的定时触发被拒绝的原因；后续显式补跑接受同一触发身份时仍保留此原因。';
COMMENT ON COLUMN batch.scheduled_occurrence.misfire_detected_at IS '首次持久化记录 Quartz misfire 被发现的时刻；与恢复请求绑定后仍保留，API 启动调用方不得提供此值。';
COMMENT ON COLUMN batch.scheduled_occurrence.readiness_deferred_since IS 'readiness 首次等待的开始时间（原 fire 身份保持不变，仅用于计算等待窗口）。';
COMMENT ON COLUMN batch.scheduled_occurrence.readiness_deadline IS 'readiness 等待截止时间（deferred_since + readiness-window-seconds）；超窗后由扫尾器终结为 READINESS_TIMEOUT。';

CREATE SEQUENCE batch.trigger_misfire_pending_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.trigger_misfire_pending (
    id bigint DEFAULT nextval('batch.trigger_misfire_pending_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_code character varying(128),
    scheduled_fire_time timestamp with time zone NOT NULL,
    detected_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    status character varying(32) DEFAULT 'PENDING'::character varying NOT NULL,
    approved_by character varying(64),
    approved_at timestamp with time zone,
    rejection_reason character varying(512),
    catch_up_request_id bigint,
    expires_at timestamp with time zone DEFAULT (CURRENT_TIMESTAMP + '7 days'::interval) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    workflow_definition_id bigint,
    CONSTRAINT trigger_misfire_pending_pkey PRIMARY KEY (id),
    CONSTRAINT ck_trigger_misfire_pending_status CHECK ((status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED'))),
    CONSTRAINT ck_trigger_misfire_pending_workflow_present CHECK ((workflow_definition_id IS NOT NULL)),
    CONSTRAINT fk_trigger_misfire_pending_catch_up_request FOREIGN KEY (tenant_id, catch_up_request_id) REFERENCES batch.trigger_request(tenant_id, id),
    CONSTRAINT fk_trigger_misfire_pending_workflow FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id)
);
ALTER SEQUENCE batch.trigger_misfire_pending_id_seq OWNED BY batch.trigger_misfire_pending.id;
CREATE INDEX idx_trigger_misfire_pending_catch_up_request ON batch.trigger_misfire_pending USING btree (tenant_id, catch_up_request_id) WHERE (catch_up_request_id IS NOT NULL);
CREATE INDEX idx_trigger_misfire_pending_status ON batch.trigger_misfire_pending USING btree (status, expires_at) WHERE ((status)::text = 'PENDING'::text);
CREATE INDEX idx_trigger_misfire_pending_tenant_workflow ON batch.trigger_misfire_pending USING btree (tenant_id, workflow_definition_id, detected_at DESC);
CREATE UNIQUE INDEX uk_trigger_misfire_pending_workflow_fire ON batch.trigger_misfire_pending USING btree (tenant_id, workflow_definition_id, scheduled_fire_time);
COMMENT ON TABLE batch.trigger_misfire_pending IS '需人工审批的 misfire 待处理记录；审批后生成补跑 fire。';
COMMENT ON COLUMN batch.trigger_misfire_pending.status IS 'PENDING=待审 / APPROVED=已批准并补 fire / REJECTED=运维拒绝 / EXPIRED=超 7d 自动归档';
COMMENT ON COLUMN batch.trigger_misfire_pending.expires_at IS '默认 7 天过期;过期后周期任务把 PENDING 改 EXPIRED';

CREATE SEQUENCE batch.trigger_outbox_event_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;

CREATE TABLE batch.trigger_outbox_event (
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
    CONSTRAINT trigger_outbox_event_pkey PRIMARY KEY (id),
    CONSTRAINT uk_trigger_outbox_event_tenant_request UNIQUE (tenant_id, request_id),
    CONSTRAINT ck_trigger_outbox_claim_token CHECK ((((publish_status)::text = 'PUBLISHING'::text) = (publish_claim_token IS NOT NULL))),
    CONSTRAINT ck_trigger_outbox_status CHECK ((publish_status IN ('NEW', 'PUBLISHING', 'PUBLISHED', 'FAILED', 'GIVE_UP'))),
    CONSTRAINT fk_trigger_outbox_event_request FOREIGN KEY (tenant_id, request_id) REFERENCES batch.trigger_request(tenant_id, request_id)
);
ALTER SEQUENCE batch.trigger_outbox_event_id_seq OWNED BY batch.trigger_outbox_event.id;
CREATE INDEX idx_trigger_outbox_event_pending ON batch.trigger_outbox_event USING btree (publish_status, next_publish_at) WHERE (publish_status IN ('NEW', 'FAILED'));
CREATE INDEX idx_trigger_outbox_event_pending_order ON batch.trigger_outbox_event USING btree (next_publish_at, created_at, id) WHERE (publish_status IN ('NEW', 'FAILED'));
CREATE INDEX idx_trigger_outbox_event_publishing_stale ON batch.trigger_outbox_event USING btree (updated_at) WHERE ((publish_status)::text = 'PUBLISHING'::text);
COMMENT ON TABLE batch.trigger_outbox_event IS 'Trigger 事务 Outbox；与 trigger_request 同事务写入，异步通知 Orchestrator。';
COMMENT ON COLUMN batch.trigger_outbox_event.payload IS 'LaunchEnvelope JSON，字段包括 launchRequest、dedupKey、traceId 和 sourceFireTime。';
COMMENT ON COLUMN batch.trigger_outbox_event.publish_status IS 'NEW/PUBLISHING/PUBLISHED/FAILED/GIVE_UP, 对齐 OutboxPublishStatus enum';
COMMENT ON COLUMN batch.trigger_outbox_event.trace_id IS '触发事件链路标识。';
COMMENT ON COLUMN batch.trigger_outbox_event.next_publish_at IS '退避用,最早可被 relay 扫到的时刻';
COMMENT ON COLUMN batch.trigger_outbox_event.publish_claim_token IS '当前 PUBLISHING 领取轮次的 UUID；成功、失败回写须匹配，离开 PUBLISHING 时清空。';

CREATE TABLE batch.trigger_request_idempotency_alias (
    tenant_id character varying(64) NOT NULL,
    idempotency_key character varying(256) NOT NULL,
    request_id character varying(128) NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_trigger_request_idempotency_alias PRIMARY KEY (tenant_id, idempotency_key),
    CONSTRAINT fk_trigger_request_idempotency_alias_request FOREIGN KEY (tenant_id, request_id) REFERENCES batch.trigger_request(tenant_id, request_id) ON DELETE CASCADE
);
COMMENT ON TABLE batch.trigger_request_idempotency_alias IS '额外的调用方幂等键，解析到按外部事件身份去重的请求。';
COMMENT ON COLUMN batch.trigger_request_idempotency_alias.idempotency_key IS '租户范围内的调用方重试键；将已受理的外部事件投递解析到原业务请求 ID。';

CREATE SEQUENCE batch.workflow_launch_wait_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.workflow_launch_wait (
    id bigint DEFAULT nextval('batch.workflow_launch_wait_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    request_id character varying(128) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    biz_date date NOT NULL,
    dry_run boolean DEFAULT false NOT NULL,
    launch_payload jsonb NOT NULL,
    wait_status character varying(24) DEFAULT 'WAITING'::character varying NOT NULL,
    attempt_count integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT workflow_launch_wait_pkey PRIMARY KEY (id),
    CONSTRAINT uk_workflow_launch_wait_request UNIQUE (tenant_id, request_id),
    CONSTRAINT ck_workflow_launch_wait_attempt CHECK ((attempt_count >= 0)),
    CONSTRAINT ck_workflow_launch_wait_status CHECK ((wait_status IN ('WAITING', 'RESUMED', 'REJECTED'))),
    CONSTRAINT fk_workflow_launch_wait_definition_tenant FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id),
    CONSTRAINT fk_workflow_launch_wait_request_retention FOREIGN KEY (tenant_id, request_id) REFERENCES batch.trigger_request(tenant_id, request_id)
);
ALTER SEQUENCE batch.workflow_launch_wait_id_seq OWNED BY batch.workflow_launch_wait.id;
CREATE INDEX idx_workflow_launch_wait_due ON batch.workflow_launch_wait USING btree (tenant_id, next_attempt_at, created_at, id) WHERE ((wait_status)::text = 'WAITING'::text);
CREATE INDEX idx_workflow_launch_wait_tenant_definition ON batch.workflow_launch_wait USING btree (tenant_id, workflow_definition_id);
CREATE INDEX idx_workflow_launch_wait_tenant_id ON batch.workflow_launch_wait USING btree (tenant_id, id);
COMMENT ON TABLE batch.workflow_launch_wait IS '由 Orchestrator 持久化管理的 Workflow 业务日执行名额等待；保留原请求且不阻塞 Kafka 消费。';
COMMENT ON COLUMN batch.workflow_launch_wait.launch_payload IS '原始受理的 LaunchRequest 快照；恢复同一租户/请求时直接复用，不重新构造参数或日期。';
COMMENT ON COLUMN batch.workflow_launch_wait.wait_status IS 'WAITING 表示等待执行容量；RESUMED 表示已受理或已去重；REJECTED 表示受理失败且不得恢复。';

CREATE SEQUENCE batch.workflow_run_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.workflow_run (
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
    CONSTRAINT workflow_run_pkey PRIMARY KEY (id),
    CONSTRAINT uk_workflow_run_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_workflow_run_active_slot CHECK (((active_slot >= 1) AND (active_slot <= 64))),
    CONSTRAINT ck_workflow_run_data_interval CHECK (((data_interval_start IS NULL) OR (data_interval_end IS NULL) OR (data_interval_start < data_interval_end))),
    CONSTRAINT ck_workflow_run_status CHECK ((run_status IN ('CREATED', 'RUNNING', 'PAUSED', 'SUCCESS', 'FAILED', 'TERMINATED', 'SUCCESS_DRY_RUN', 'FAILED_DRY_RUN'))),
    CONSTRAINT fk_workflow_run_single_job_definition FOREIGN KEY (tenant_id, single_job_definition_id) REFERENCES batch.job_definition(tenant_id, id),
    CONSTRAINT fk_workflow_run_trigger_request FOREIGN KEY (tenant_id, trigger_request_id) REFERENCES batch.trigger_request(tenant_id, id),
    CONSTRAINT fk_workflow_run_workflow_definition_tenant FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES batch.workflow_definition(tenant_id, id)
);
ALTER SEQUENCE batch.workflow_run_id_seq OWNED BY batch.workflow_run.id;
CREATE INDEX idx_workflow_run_active_lookup ON batch.workflow_run USING btree (tenant_id, workflow_definition_id, biz_date, dry_run) WHERE (run_status IN ('CREATED', 'RUNNING'));
CREATE INDEX idx_workflow_run_def_bizdate ON batch.workflow_run USING btree (tenant_id, workflow_definition_id, biz_date);
CREATE INDEX idx_workflow_run_job_instance ON batch.workflow_run USING btree (related_job_instance_id);
CREATE INDEX idx_workflow_run_job_version_lookup ON batch.workflow_run USING btree (tenant_id, created_at DESC, id DESC) WHERE (execution_snapshot IS NOT NULL);
CREATE INDEX idx_workflow_run_status ON batch.workflow_run USING btree (tenant_id, run_status, started_at);
CREATE INDEX idx_workflow_run_tenant_status_bizdate ON batch.workflow_run USING btree (tenant_id, run_status, biz_date DESC);
CREATE INDEX idx_workflow_run_trace_id ON batch.workflow_run USING btree (trace_id);
CREATE UNIQUE INDEX uk_workflow_run_active_slot ON batch.workflow_run USING btree (tenant_id, workflow_definition_id, biz_date, dry_run, active_slot) WHERE (run_status IN ('CREATED', 'RUNNING'));
CREATE UNIQUE INDEX uk_workflow_run_trigger_request ON batch.workflow_run USING btree (tenant_id, trigger_request_id) WHERE (trigger_request_id IS NOT NULL);
COMMENT ON TABLE batch.workflow_run IS '工作流一次运行的聚合状态；关联触发的 job_instance 并推进节点。';
COMMENT ON COLUMN batch.workflow_run.related_job_instance_id IS '触发该工作流的作业实例标识。';
COMMENT ON COLUMN batch.workflow_run.run_status IS '工作流运行状态机。';
COMMENT ON COLUMN batch.workflow_run.current_node_code IS '当前推进或等待的节点编码；首派发时为全部首节点编码的逗号拼接，长度不受单个节点编码宽度限制。';
COMMENT ON COLUMN batch.workflow_run.trace_id IS '工作流链路标识。';
COMMENT ON COLUMN batch.workflow_run.dry_run IS 'ADR-026 dry-run 演练标记；与 batch_day_instance.dry_run / job_instance.dry_run 必须一致';
COMMENT ON COLUMN batch.workflow_run.single_job_definition_id IS '启动时冻结的单作业 Workflow 关联；组合 Workflow 和历史运行时为空。';
COMMENT ON COLUMN batch.workflow_run.trigger_request_id IS '创建此 WorkflowRun 的 TriggerRequest；在租户内唯一，用于保证 Kafka 重投幂等。';
COMMENT ON COLUMN batch.workflow_run.workflow_version_snapshot IS '本次运行受理时冻结的 Workflow 定义版本。';
COMMENT ON COLUMN batch.workflow_run.data_interval_start IS '此 WorkflowRun 冻结的触发数据区间起点，包含该时刻。';
COMMENT ON COLUMN batch.workflow_run.data_interval_end IS '此 WorkflowRun 冻结的触发数据区间终点，不包含该时刻。';
COMMENT ON COLUMN batch.workflow_run.execution_snapshot IS 'WorkflowRun 受理时冻结的不可变 DAG 和节点有效执行配置。';
COMMENT ON COLUMN batch.workflow_run.active_slot IS '同租户/Workflow/业务日/模式下的活跃槽位（1..max_active_runs_per_biz_date）；终态后不再占用唯一约束。';

CREATE SEQUENCE batch.batch_day_replay_entry_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.batch_day_replay_entry (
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
    CONSTRAINT batch_day_replay_entry_pkey PRIMARY KEY (id),
    CONSTRAINT ck_replay_entry_candidate_shape CHECK (((source_instance_id IS NOT NULL) OR (result_version_id IS NOT NULL) OR (plan_snapshot IS NOT NULL))),
    CONSTRAINT ck_replay_entry_status CHECK ((status IN ('PENDING', 'RUNNING', 'SUCCEEDED', 'FAILED', 'SKIPPED'))),
    CONSTRAINT fk_batch_day_replay_entry_session_tenant FOREIGN KEY (tenant_id, session_id) REFERENCES batch.batch_day_replay_session(tenant_id, id)
);
ALTER SEQUENCE batch.batch_day_replay_entry_id_seq OWNED BY batch.batch_day_replay_entry.id;
CREATE INDEX idx_replay_entry_rerun_instance ON batch.batch_day_replay_entry USING btree (rerun_instance_id) WHERE (rerun_instance_id IS NOT NULL);
CREATE INDEX idx_replay_entry_session_status ON batch.batch_day_replay_entry USING btree (session_id, status);
CREATE UNIQUE INDEX uk_replay_entry_session_result_version ON batch.batch_day_replay_entry USING btree (session_id, tenant_id, result_version_id) WHERE (result_version_id IS NOT NULL);
CREATE UNIQUE INDEX uk_replay_entry_session_source_instance ON batch.batch_day_replay_entry USING btree (session_id, tenant_id, source_instance_id) WHERE ((source_instance_id IS NOT NULL) AND (result_version_id IS NULL));
COMMENT ON TABLE batch.batch_day_replay_entry IS '批量日重放会话子项；记录单个 job 的源实例、重跑实例和结果版本。';
COMMENT ON COLUMN batch.batch_day_replay_entry.status IS '批量日重放条目状态。';
COMMENT ON COLUMN batch.batch_day_replay_entry.result_version_id IS '重放命中的结果版本标识。';
COMMENT ON COLUMN batch.batch_day_replay_entry.plan_snapshot IS 'SCHEDULE_PLAN 候选的不可变计划快照；历史实例候选为空。';

CREATE TABLE batch.batch_day_replay_preview_token (
    tenant_id character varying(64) NOT NULL,
    token_hash character varying(64) NOT NULL,
    request_hash character varying(64) NOT NULL,
    snapshot_hash character varying(64) NOT NULL,
    expires_at timestamp with time zone NOT NULL,
    consumed_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    session_id bigint,
    CONSTRAINT batch_day_replay_preview_token_pkey PRIMARY KEY (tenant_id, token_hash),
    CONSTRAINT ck_replay_preview_token_hashes CHECK ((((token_hash)::text ~ '^[0-9a-f]{64}$'::text) AND ((request_hash)::text ~ '^[0-9a-f]{64}$'::text) AND ((snapshot_hash)::text ~ '^[0-9a-f]{64}$'::text))),
    CONSTRAINT fk_replay_preview_token_session_tenant FOREIGN KEY (tenant_id, session_id) REFERENCES batch.batch_day_replay_session(tenant_id, id)
);
CREATE INDEX idx_replay_preview_token_consumed_at ON batch.batch_day_replay_preview_token USING btree (consumed_at) WHERE (consumed_at IS NOT NULL);
CREATE INDEX idx_replay_preview_token_expires_at ON batch.batch_day_replay_preview_token USING btree (expires_at);
COMMENT ON TABLE batch.batch_day_replay_preview_token IS '批次日重放短时预览凭证；保存租户绑定的请求与候选影响快照哈希，提交时原子单次消费。';
COMMENT ON COLUMN batch.batch_day_replay_preview_token.token_hash IS '一次性预览凭证的 SHA-256，不保存客户端持有的原始凭证。';
COMMENT ON COLUMN batch.batch_day_replay_preview_token.request_hash IS '规范化提交参数的 SHA-256；参数变化后必须重新预览。';
COMMENT ON COLUMN batch.batch_day_replay_preview_token.snapshot_hash IS '预览候选及影响明细的 SHA-256；候选或影响变化后必须重新预览。';
COMMENT ON COLUMN batch.batch_day_replay_preview_token.expires_at IS '预览凭证失效时间；过期凭证不能提交。';
COMMENT ON COLUMN batch.batch_day_replay_preview_token.consumed_at IS '成功创建重放会话时的消费时间；非空凭证不可再次提交。';
COMMENT ON COLUMN batch.batch_day_replay_preview_token.session_id IS '成功消费该预览凭证创建的重放会话；同一请求重试时返回该会话。';

CREATE SEQUENCE batch.job_partition_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;

CREATE TABLE batch.job_partition (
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
    CONSTRAINT job_partition_pkey PRIMARY KEY (id),
    CONSTRAINT uk_job_partition_instance_no UNIQUE (job_instance_id, partition_no),
    CONSTRAINT ck_job_partition_instance_biz_date_not_null CHECK ((job_instance_biz_date IS NOT NULL)),
    CONSTRAINT ck_job_partition_no CHECK ((partition_no >= 0)),
    CONSTRAINT ck_job_partition_retry_count CHECK ((retry_count >= 0)),
    CONSTRAINT ck_job_partition_status CHECK ((partition_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING', 'SUCCESS', 'FAILED', 'RETRYING', 'CANCELLED', 'TERMINATED'))),
    CONSTRAINT fk_job_partition_instance_tenant_date FOREIGN KEY (tenant_id, job_instance_id, job_instance_biz_date) REFERENCES batch.job_instance(tenant_id, id, biz_date),
    CONSTRAINT fk_job_partition_source_file_tenant FOREIGN KEY (tenant_id, source_file_id) REFERENCES batch.file_record(tenant_id, id)
)
WITH (fillfactor = 80);
ALTER SEQUENCE batch.job_partition_id_seq OWNED BY batch.job_partition.id;
CREATE INDEX idx_job_partition_business_key ON batch.job_partition USING btree (business_key);
CREATE INDEX idx_job_partition_instance_status ON batch.job_partition USING btree (tenant_id, job_instance_id, partition_status);
CREATE INDEX idx_job_partition_lease_expire_at ON batch.job_partition USING btree (lease_expire_at, id) WHERE (lease_expire_at IS NOT NULL);
CREATE INDEX idx_job_partition_source_file_tenant ON batch.job_partition USING btree (tenant_id, source_file_id);
CREATE INDEX idx_job_partition_status_worker_group ON batch.job_partition USING btree (partition_status, worker_group);
CREATE INDEX idx_job_partition_tenant_instance_date ON batch.job_partition USING btree (tenant_id, job_instance_id, job_instance_biz_date);
CREATE INDEX idx_job_partition_waiting_scan_mode ON batch.job_partition USING btree (partition_status, dry_run, id);
CREATE UNIQUE INDEX uk_job_partition_idempotency_key ON batch.job_partition USING btree (tenant_id, idempotency_key) WHERE (idempotency_key IS NOT NULL);
CREATE UNIQUE INDEX uk_job_partition_tenant_id_instance ON batch.job_partition USING btree (tenant_id, id, job_instance_id);
COMMENT ON TABLE batch.job_partition IS 'job_instance 的可并行分片；资源调度和 worker 领取的最小工作单元。';
COMMENT ON COLUMN batch.job_partition.partition_key IS '业务分片键；同一实例内标识分片边界。';
COMMENT ON COLUMN batch.job_partition.partition_status IS '分片状态机；WAITING、READY、RUNNING 和终态由生命周期服务推进。';
COMMENT ON COLUMN batch.job_partition.worker_group IS '分片目标 worker 组快照。';
COMMENT ON COLUMN batch.job_partition.worker_code IS '实际领取该分片的 worker 标识。';
COMMENT ON COLUMN batch.job_partition.retry_count IS '已发生的分片重试次数。';
COMMENT ON COLUMN batch.job_partition.business_key IS '分片对应的业务数据范围标识。';
COMMENT ON COLUMN batch.job_partition.idempotency_key IS '分片执行幂等键；下游写入或重放必须使用。';
COMMENT ON COLUMN batch.job_partition.version IS 'CAS 乐观锁版本。';
COMMENT ON COLUMN batch.job_partition.dry_run IS 'ADR-026 dry-run 演练；从父 instance.dry_run 透传，与父值一致';
COMMENT ON COLUMN batch.job_partition.source_file_id IS '文件型分片的输入 file_record 标识。';
COMMENT ON COLUMN batch.job_partition.template_code IS '文件型分片使用的文件模板编码快照。';
COMMENT ON COLUMN batch.job_partition.target_ref IS '分片目标位置引用；不得包含明文凭据。';
COMMENT ON COLUMN batch.job_partition.job_instance_biz_date IS '从所属 JobInstance 复制的业务日分区键，用于由数据库原生外键保障租户隔离。';

CREATE SEQUENCE batch.scheduled_occurrence_catch_up_audit_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.scheduled_occurrence_catch_up_audit (
    id bigint DEFAULT nextval('batch.scheduled_occurrence_catch_up_audit_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    scheduled_fire_time timestamp with time zone NOT NULL,
    biz_date date NOT NULL,
    request_id character varying(128) NOT NULL,
    requested_by character varying(128) NOT NULL,
    reason character varying(1024) NOT NULL,
    created_at timestamp with time zone DEFAULT clock_timestamp() NOT NULL,
    CONSTRAINT scheduled_occurrence_catch_up_audit_pkey PRIMARY KEY (id),
    CONSTRAINT uk_scheduled_occurrence_catch_up UNIQUE (tenant_id, workflow_definition_id, scheduled_fire_time),
    CONSTRAINT fk_scheduled_occurrence_catch_up_identity FOREIGN KEY (tenant_id, workflow_definition_id, scheduled_fire_time, biz_date, request_id) REFERENCES batch.scheduled_occurrence(tenant_id, workflow_definition_id, scheduled_fire_time, biz_date, request_id),
    CONSTRAINT fk_scheduled_occurrence_catch_up_occurrence FOREIGN KEY (tenant_id, workflow_definition_id, scheduled_fire_time) REFERENCES batch.scheduled_occurrence(tenant_id, workflow_definition_id, scheduled_fire_time),
    CONSTRAINT fk_scheduled_occurrence_catch_up_request FOREIGN KEY (tenant_id, request_id) REFERENCES batch.trigger_request(tenant_id, request_id)
);
ALTER SEQUENCE batch.scheduled_occurrence_catch_up_audit_id_seq OWNED BY batch.scheduled_occurrence_catch_up_audit.id;
COMMENT ON TABLE batch.scheduled_occurrence_catch_up_audit IS '将被拒绝的定时触发与显式 CATCH_UP 请求关联起来的不可变操作审计。';

CREATE SEQUENCE batch.workflow_node_run_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.workflow_node_run (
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
    CONSTRAINT workflow_node_run_pkey PRIMARY KEY (id),
    CONSTRAINT uk_workflow_node_run UNIQUE (workflow_run_id, node_code, run_seq),
    CONSTRAINT ck_workflow_node_run_duration CHECK ((duration_ms >= 0)),
    CONSTRAINT ck_workflow_node_run_retry CHECK ((retry_count >= 0)),
    CONSTRAINT ck_workflow_node_run_status CHECK ((node_status IN ('READY', 'WAITING_DEPENDENCY', 'RUNNING', 'SUCCESS', 'FAILED', 'SKIPPED'))),
    CONSTRAINT ck_workflow_node_run_type CHECK ((node_type IN ('TASK', 'GATEWAY', 'START', 'END', 'WAIT', 'JOB'))),
    CONSTRAINT workflow_node_run_workflow_run_id_fkey FOREIGN KEY (workflow_run_id) REFERENCES batch.workflow_run(id)
);
ALTER SEQUENCE batch.workflow_node_run_id_seq OWNED BY batch.workflow_node_run.id;
CREATE INDEX idx_workflow_node_run_run_id_node_code ON batch.workflow_node_run USING btree (workflow_run_id, node_code, run_seq DESC);
CREATE INDEX idx_workflow_node_run_sensor_next_probe ON batch.workflow_node_run USING btree (sensor_next_probe_at) WHERE (((node_type)::text = 'WAIT'::text) AND ((node_status)::text = 'RUNNING'::text));
CREATE INDEX idx_workflow_node_run_status_started ON batch.workflow_node_run USING btree (node_status, started_at);
CREATE UNIQUE INDEX uk_workflow_node_run_job_instance ON batch.workflow_node_run USING btree (job_instance_id) WHERE (job_instance_id IS NOT NULL);
COMMENT ON TABLE batch.workflow_node_run IS '工作流节点一次运行明细；承载节点状态、重试、超时和输出。';
COMMENT ON COLUMN batch.workflow_node_run.node_type IS '节点执行类型。';
COMMENT ON COLUMN batch.workflow_node_run.node_status IS '节点运行状态机。';
COMMENT ON COLUMN batch.workflow_node_run.retry_count IS '节点已重试次数。';
COMMENT ON COLUMN batch.workflow_node_run.error_code IS '节点标准化错误码。';
COMMENT ON COLUMN batch.workflow_node_run.error_message IS '节点错误摘要。';
COMMENT ON COLUMN batch.workflow_node_run.output IS '节点结构化输出 JSON；供后续节点引用。';
COMMENT ON COLUMN batch.workflow_node_run.error_key IS '同 job_task.error_key';
COMMENT ON COLUMN batch.workflow_node_run.error_args IS '同 job_task.error_args';
COMMENT ON COLUMN batch.workflow_node_run.sensor_next_probe_at IS 'ADR-028 WAIT 节点下次轮询时间；NULL 表示 RUNNING 后首次探测立刻执行';
COMMENT ON COLUMN batch.workflow_node_run.sensor_last_probe_at IS 'ADR-028 上次探测时间（成功/失败均更新）';
COMMENT ON COLUMN batch.workflow_node_run.sensor_probe_count IS 'ADR-028 累计探测次数';
COMMENT ON COLUMN batch.workflow_node_run.sensor_error_count IS 'ADR-028 连续 ERROR 次数；达 3 次推进 FAILED';
COMMENT ON COLUMN batch.workflow_node_run.job_instance_id IS '执行此 Workflow JOB 节点的 JobInstance；历史未关联节点及非 JOB 节点为空。';
COMMENT ON COLUMN batch.workflow_node_run.skip_reason_code IS 'Workflow 节点被 SKIPPED 的稳定原因类别，例如 CONDITION_NOT_MATCHED 或 OPERATOR_SKIPPED。';
COMMENT ON COLUMN batch.workflow_node_run.skip_reason IS '操作员填写的可读原因，或 Workflow 节点被跳过的简要说明。';
COMMENT ON COLUMN batch.workflow_node_run.source_payload_protected IS '经 KMS 保护的源载荷快照，用于恢复跨业务日依赖等待。';

CREATE SEQUENCE batch.job_execution_log_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;

CREATE TABLE batch.job_execution_log (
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
    CONSTRAINT job_execution_log_pkey PRIMARY KEY (id),
    CONSTRAINT ck_job_execution_log_level CHECK ((log_level IN ('DEBUG', 'INFO', 'WARN', 'ERROR'))),
    CONSTRAINT ck_job_execution_log_partition_requires_instance CHECK (((job_partition_id IS NULL) OR (job_instance_id IS NOT NULL))),
    CONSTRAINT ck_job_execution_log_type CHECK ((log_type IN ('SYSTEM', 'BUSINESS', 'RETRY', 'ALARM', 'AUDIT', 'COMPENSATION', 'COMPENSATION_REJECTED', 'COMPENSATION_SUBMIT', 'COMPENSATION_FAILED'))),
    CONSTRAINT fk_job_execution_log_partition_tenant_instance FOREIGN KEY (tenant_id, job_partition_id, job_instance_id) REFERENCES batch.job_partition(tenant_id, id, job_instance_id) ON DELETE SET NULL (job_partition_id)
);
ALTER SEQUENCE batch.job_execution_log_id_seq OWNED BY batch.job_execution_log.id;
CREATE INDEX idx_job_execution_log_instance_created ON batch.job_execution_log USING btree (job_instance_id, created_at);
CREATE INDEX idx_job_execution_log_partition_created ON batch.job_execution_log USING btree (job_partition_id, created_at);
CREATE INDEX idx_job_execution_log_trace_id ON batch.job_execution_log USING btree (trace_id);
COMMENT ON TABLE batch.job_execution_log IS '作业执行过程日志索引；正文存储由日志系统负责。';
COMMENT ON COLUMN batch.job_execution_log.log_type IS '执行日志分类。';
COMMENT ON COLUMN batch.job_execution_log.trace_id IS '执行日志链路标识。';
COMMENT ON COLUMN batch.job_execution_log.extra_json IS '执行日志扩展信息 JSON。';

CREATE SEQUENCE batch.job_task_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;

CREATE TABLE batch.job_task (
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
    priority integer DEFAULT 5 NOT NULL,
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
    CONSTRAINT job_task_pkey PRIMARY KEY (id),
    CONSTRAINT ck_job_task_external_outcome_resolution_consumed CHECK (((external_outcome_resolution_consumed_at IS NULL) OR (external_outcome_resolution_version IS NOT NULL))),
    CONSTRAINT ck_job_task_failure_class CHECK (((failure_class IS NULL) OR (failure_class IN ('INFRASTRUCTURE', 'DATA_QUALITY', 'BUSINESS_RULE', 'CONFIG', 'UPSTREAM_DELAY', 'TIMEOUT', 'UNKNOWN')))),
    CONSTRAINT ck_job_task_partition_reference_nonzero CHECK ((job_partition_id IS DISTINCT FROM 0)),
    CONSTRAINT ck_job_task_priority CHECK (((priority >= 0) AND (priority <= 10))),
    CONSTRAINT ck_job_task_process_staging_generation_pair CHECK (((process_staging_generation_id IS NULL) = (process_staging_batch_key IS NULL))),
    CONSTRAINT ck_job_task_seq CHECK ((task_seq > 0)),
    CONSTRAINT ck_job_task_status CHECK ((task_status IN ('CREATED', 'READY', 'RUNNING', 'SUCCESS', 'FAILED', 'CANCELLED', 'TERMINATED'))),
    CONSTRAINT ck_job_task_type CHECK ((task_type IN ('EXECUTION', 'COMPENSATION', 'REPLAY', 'IMPORT', 'EXPORT', 'PROCESS', 'DISPATCH', 'GENERAL', 'WORKFLOW', 'ATOMIC'))),
    CONSTRAINT fk_job_task_external_outcome_resolution_request FOREIGN KEY (external_outcome_resolution_trigger_request_id) REFERENCES batch.trigger_request(id) ON DELETE SET NULL,
    CONSTRAINT fk_job_task_instance_tenant_date FOREIGN KEY (tenant_id, job_instance_id, job_instance_biz_date) REFERENCES batch.job_instance(tenant_id, id, biz_date),
    CONSTRAINT fk_job_task_partition_tenant_instance FOREIGN KEY (tenant_id, job_partition_id, job_instance_id) REFERENCES batch.job_partition(tenant_id, id, job_instance_id) ON DELETE CASCADE
)
WITH (fillfactor = 80);
ALTER SEQUENCE batch.job_task_id_seq OWNED BY batch.job_task.id;
CREATE INDEX idx_job_task_instance ON batch.job_task USING btree (job_instance_id, created_at);
CREATE INDEX idx_job_task_partition_tenant_instance ON batch.job_task USING btree (tenant_id, job_partition_id, job_instance_id) WHERE (job_partition_id IS NOT NULL);
CREATE INDEX idx_job_task_priority ON batch.job_task USING btree (tenant_id, task_status, priority DESC, id);
CREATE INDEX idx_job_task_status_worker ON batch.job_task USING btree (task_status, assigned_worker_code);
CREATE INDEX idx_job_task_tenant_instance_date ON batch.job_task USING btree (tenant_id, job_instance_id, job_instance_biz_date);
CREATE UNIQUE INDEX uk_job_task_no_partition_seq ON batch.job_task USING btree (job_instance_id, task_seq) WHERE (job_partition_id IS NULL);
CREATE UNIQUE INDEX uk_job_task_partition_seq ON batch.job_task USING btree (job_partition_id, task_seq) WHERE (job_partition_id IS NOT NULL);
CREATE UNIQUE INDEX uk_job_task_step_ownership ON batch.job_task USING btree (tenant_id, id, job_instance_id, job_partition_ref_key);
COMMENT ON TABLE batch.job_task IS '发送给 worker 的任务记录；CLAIM、执行、续租和结果回报的权威状态机。';
COMMENT ON COLUMN batch.job_task.task_type IS '任务类型；决定目标 worker 和执行适配器。';
COMMENT ON COLUMN batch.job_task.task_status IS '任务状态机；CLAIM、租约、执行回报均以此为准。';
COMMENT ON COLUMN batch.job_task.assigned_worker_code IS '当前持有任务租约的 worker 编码。';
COMMENT ON COLUMN batch.job_task.task_payload IS '投递给 worker 的任务载荷 JSON；敏感信息必须使用引用而非明文。';
COMMENT ON COLUMN batch.job_task.result_summary IS 'worker 回报的结果摘要 JSON。';
COMMENT ON COLUMN batch.job_task.error_code IS '标准化错误码。';
COMMENT ON COLUMN batch.job_task.error_message IS '可展示的错误摘要；敏感内容必须脱敏。';
COMMENT ON COLUMN batch.job_task.version IS 'CAS 乐观锁版本。';
COMMENT ON COLUMN batch.job_task.error_key IS 'i18n message key;读路径按当前 Locale 重渲染替代 error_message';
COMMENT ON COLUMN batch.job_task.error_args IS 'i18n key 的占位符参数 JSON 数组,与 messages.properties {0}/{1}/... 对应';
COMMENT ON COLUMN batch.job_task.priority IS 'V88 (2026-05-03): 拷自 job_definition.priority, 数值越大越优先 (默认 5, 范围 0-10)';
COMMENT ON COLUMN batch.job_task.failure_class IS '失败分类；用于类别化重试和告警。';
COMMENT ON COLUMN batch.job_task.dry_run IS 'ADR-026 dry-run 演练；从父 partition.dry_run 透传，与父值一致';
COMMENT ON COLUMN batch.job_task.effective_parameters IS '执行前解析后的有效参数 JSON；覆盖定义默认值但不保存明文密钥。';
COMMENT ON COLUMN batch.job_task.heartbeat_details IS 'worker 心跳诊断 JSON；用于租约和故障排查。';
COMMENT ON COLUMN batch.job_task.heartbeat_at IS 'ORCH-P4-1 最近一次带 details 的心跳时间（UTC）';
COMMENT ON COLUMN batch.job_task.cancel_requested IS '控制面请求取消的标记；worker 心跳或执行边界应消费。';
COMMENT ON COLUMN batch.job_task.task_timeout_seconds IS 'ORCH-P4-2 派单期拷自 workflow_node.task_timeout_seconds 的运行态快照；TaskTimeoutEnforcer 据此软取消';
COMMENT ON COLUMN batch.job_task.process_staging_generation_id IS '当前 PROCESS 暂存代次；仅在执行 COMPUTE 时轮换，检查点恢复时保持不变。';
COMMENT ON COLUMN batch.job_task.process_staging_batch_key IS '与 process_staging_generation_id 配对的精确 PROCESS batch_key，用于清理和审计。';
COMMENT ON COLUMN batch.job_task.job_partition_ref_key IS '内部空值安全的分区引用键；0 表示 NULL，不是有效的任务分区 ID。';
COMMENT ON COLUMN batch.job_task.job_instance_biz_date IS '从所属 JobInstance 复制的业务日分区键，用于由数据库原生外键保障租户隔离。';
COMMENT ON COLUMN batch.job_task.non_idempotent_started_at IS '首次持久记录此任务已启动非幂等执行器；租约过期后状态转为 EXTERNAL_OUTCOME_UNKNOWN，避免自动重放。';
COMMENT ON COLUMN batch.job_task.external_outcome_resolution_version IS '经人工核实未执行的 EXTERNAL_OUTCOME_UNKNOWN 任务版本；每次失败尝试仅授权一次。';
COMMENT ON COLUMN batch.job_task.external_outcome_resolution_trigger_request_id IS '获批后唯一可消费该未执行核实授权的根 Workflow 启动请求。';
COMMENT ON COLUMN batch.job_task.external_outcome_resolution_consumed_at IS 'Worker 开始唯一获批外部重试的消费时间；即使 Worker 随后崩溃也不恢复授权。';
COMMENT ON COLUMN batch.job_task.execution_attempt_id IS '当前任务认领内已确认的执行尝试标识；重新认领时清空';

CREATE SEQUENCE batch.job_step_instance_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 50;

CREATE TABLE batch.job_step_instance (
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
    CONSTRAINT job_step_instance_pkey PRIMARY KEY (id),
    CONSTRAINT uk_job_step_instance_task UNIQUE (tenant_id, job_task_id),
    CONSTRAINT ck_job_step_instance_retry CHECK ((retry_count >= 0)),
    CONSTRAINT ck_job_step_instance_status CHECK ((step_status IN ('CREATED', 'WAITING', 'READY', 'RUNNING', 'SUCCESS', 'FAILED', 'RETRYING', 'CANCELLED', 'TERMINATED'))),
    CONSTRAINT ck_job_step_partition_reference_nonzero CHECK ((job_partition_id IS DISTINCT FROM 0)),
    CONSTRAINT fk_job_step_task_ownership FOREIGN KEY (tenant_id, job_task_id, job_instance_id, job_partition_ref_key) REFERENCES batch.job_task(tenant_id, id, job_instance_id, job_partition_ref_key) ON DELETE CASCADE
);
ALTER SEQUENCE batch.job_step_instance_id_seq OWNED BY batch.job_step_instance.id;
CREATE INDEX idx_job_step_instance_lookup ON batch.job_step_instance USING btree (tenant_id, job_instance_id, step_code, step_status);
CREATE INDEX idx_job_step_instance_partition_id ON batch.job_step_instance USING btree (job_partition_id) WHERE (job_partition_id IS NOT NULL);
CREATE INDEX idx_job_step_instance_task_id ON batch.job_step_instance USING btree (job_task_id);
COMMENT ON TABLE batch.job_step_instance IS '作业实例内 pipeline 步骤的运行明细；用于进度、重试与诊断。';
COMMENT ON COLUMN batch.job_step_instance.step_type IS '步骤执行类型。';
COMMENT ON COLUMN batch.job_step_instance.step_status IS '步骤实例状态。';
COMMENT ON COLUMN batch.job_step_instance.retry_count IS '步骤实例当前重试次数。';
COMMENT ON COLUMN batch.job_step_instance.version IS '步骤实例乐观锁版本。';
COMMENT ON COLUMN batch.job_step_instance.error_key IS '同 pipeline_step_run.error_key';
COMMENT ON COLUMN batch.job_step_instance.error_args IS '同 pipeline_step_run.error_args';
COMMENT ON COLUMN batch.job_step_instance.job_partition_ref_key IS '由数据库生成的分区身份，用于原生 Step-to-Task 所有权外键。';
