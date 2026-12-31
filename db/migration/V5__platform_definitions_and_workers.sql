-- =========================================================
-- V5 - 作业与工作流定义、版本快照、步骤/原子任务注册、Worker 与数据资产定义
-- 说明：依赖 V3–V4；覆盖作业/工作流定义与不可变版本、DAG 节点边、原子/自定义任务目录、Worker 与数据质量规则。
-- 范围：共 17 张基表（由 V1–V406 全量结构基线等价收口，后续变更请递增 V13+）
-- =========================================================

CREATE SEQUENCE batch.atomic_task_config_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.atomic_task_config (
    id bigint DEFAULT nextval('batch.atomic_task_config_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    task_type character varying(64) NOT NULL,
    name character varying(128) NOT NULL,
    parameters jsonb NOT NULL,
    created_by character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT atomic_task_config_pkey PRIMARY KEY (id),
    CONSTRAINT uk_atomic_task_config_tenant_type_name UNIQUE (tenant_id, task_type, name)
);
ALTER SEQUENCE batch.atomic_task_config_id_seq OWNED BY batch.atomic_task_config.id;
CREATE INDEX idx_atomic_task_config_tenant_type ON batch.atomic_task_config USING btree (tenant_id, task_type);
COMMENT ON TABLE batch.atomic_task_config IS 'R3-5 / Round-1 TOP-8 — 租户保存的 atomic 节点(sql/shell/stored_proc/http)配置;FE 2-B 编辑器拉取后挂 workflow_node';
COMMENT ON COLUMN batch.atomic_task_config.task_type IS '内置原子 taskType:sql / stored_proc / shell / http(与 ConsoleAtomicTaskTypeSchemaService.CATALOG 对齐)';
COMMENT ON COLUMN batch.atomic_task_config.name IS '租户视角的配置名(同租户同 task_type 内唯一)';
COMMENT ON COLUMN batch.atomic_task_config.parameters IS 'parameters JSONB,key 必须落 schema.parameters[].name 集合,凭据字段被 SensitiveDataValidator 拒入';
COMMENT ON COLUMN batch.atomic_task_config.created_by IS '创建人 console 账号(UPDATE 不改,仅 INSERT 期间写入)';

CREATE SEQUENCE batch.biz_table_schema_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.biz_table_schema (
    id bigint DEFAULT nextval('batch.biz_table_schema_id_seq'::regclass) NOT NULL,
    schema_name character varying(64) NOT NULL,
    table_name character varying(128) NOT NULL,
    columns jsonb NOT NULL,
    registered_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_seen_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT biz_table_schema_pkey PRIMARY KEY (id),
    CONSTRAINT uk_biz_table_schema UNIQUE (schema_name, table_name)
);
ALTER SEQUENCE batch.biz_table_schema_id_seq OWNED BY batch.biz_table_schema.id;
CREATE INDEX idx_biz_table_schema ON batch.biz_table_schema USING btree (schema_name);
COMMENT ON TABLE batch.biz_table_schema IS 'worker 启动时上报业务库 schema；Excel 上传按此校验 targetColumn/columnMappings';
COMMENT ON COLUMN batch.biz_table_schema.columns IS 'jsonb 数组：[{"name":"customer_no","type":"varchar","nullable":false}, ...]';

CREATE SEQUENCE batch.custom_task_type_registry_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.custom_task_type_registry (
    id bigint DEFAULT nextval('batch.custom_task_type_registry_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    task_type_code character varying(128) NOT NULL,
    display_name character varying(256),
    descriptor jsonb NOT NULL,
    descriptor_version character varying(32),
    source character varying(32) DEFAULT 'SDK_DECLARED'::character varying NOT NULL,
    declared_by_worker_code character varying(128),
    status character varying(32) DEFAULT 'ACTIVE'::character varying NOT NULL,
    first_declared_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_declared_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT custom_task_type_registry_pkey PRIMARY KEY (id),
    CONSTRAINT uk_custom_task_type_registry_tenant_code UNIQUE (tenant_id, task_type_code),
    CONSTRAINT ck_custom_task_type_registry_source CHECK ((source IN ('SDK_DECLARED', 'MANUAL'))),
    CONSTRAINT ck_custom_task_type_registry_status CHECK ((status IN ('ACTIVE', 'DEPRECATED')))
);
ALTER SEQUENCE batch.custom_task_type_registry_id_seq OWNED BY batch.custom_task_type_registry.id;
CREATE INDEX idx_custom_task_type_registry_tenant_status ON batch.custom_task_type_registry USING btree (tenant_id, status);
COMMENT ON TABLE batch.custom_task_type_registry IS 'SDK Phase 3 — 租户自定义 taskType 注册表(descriptor 全文 JSONB + 顶层查询列)';
COMMENT ON COLUMN batch.custom_task_type_registry.task_type_code IS 'taskType code,命名 tenant_<tenantId>_<verb>(roadmap §3.1)';
COMMENT ON COLUMN batch.custom_task_type_registry.descriptor IS 'SdkTaskTypeDescriptor 全文:label / defaults / inputSchema / templateVars / version';
COMMENT ON COLUMN batch.custom_task_type_registry.descriptor_version IS 'descriptor 语义版本(变更检测,只在版本变化时刷新存档)';
COMMENT ON COLUMN batch.custom_task_type_registry.source IS 'SDK_DECLARED(worker 上报)/ MANUAL(运营后台手填)';
COMMENT ON COLUMN batch.custom_task_type_registry.declared_by_worker_code IS '最近一次上报该 descriptor 的 worker code';
COMMENT ON COLUMN batch.custom_task_type_registry.status IS 'ACTIVE / DEPRECATED(不兼容升级灰度,旧 code 保留 30 天)';

CREATE SEQUENCE batch.data_asset_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.data_asset (
    id bigint DEFAULT nextval('batch.data_asset_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    asset_code character varying(128) NOT NULL,
    asset_type character varying(32) DEFAULT 'JOB'::character varying NOT NULL,
    display_name character varying(256),
    owner_job_code character varying(128),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT data_asset_pkey PRIMARY KEY (id),
    CONSTRAINT uk_data_asset_tenant_code_type UNIQUE (tenant_id, asset_code, asset_type),
    CONSTRAINT ck_data_asset_type CHECK (((asset_type)::text = 'JOB'::text))
);
ALTER SEQUENCE batch.data_asset_id_seq OWNED BY batch.data_asset.id;
CREATE INDEX idx_data_asset_tenant_type_code ON batch.data_asset USING btree (tenant_id, asset_type, asset_code);
COMMENT ON TABLE batch.data_asset IS 'BFS 最小资产目录:当前只登记 JOB 产物,用于 asset partition readiness,不是企业数据目录';
COMMENT ON COLUMN batch.data_asset.asset_code IS '资产编码;JOB 类型下等于 job_code';
COMMENT ON COLUMN batch.data_asset.asset_type IS '资产类型;当前只允许 JOB';
COMMENT ON COLUMN batch.data_asset.owner_job_code IS '产出该资产的 BFS job_code';

CREATE SEQUENCE batch.data_quality_rule_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.data_quality_rule (
    id bigint DEFAULT nextval('batch.data_quality_rule_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    rule_code character varying(128) NOT NULL,
    rule_name character varying(256) NOT NULL,
    rule_type character varying(32) NOT NULL,
    scope_business_key character varying(256) NOT NULL,
    expression text NOT NULL,
    threshold_json jsonb,
    severity character varying(16) DEFAULT 'WARN'::character varying NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(512),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT data_quality_rule_pkey PRIMARY KEY (id),
    CONSTRAINT uk_dq_rule_tenant_code UNIQUE (tenant_id, rule_code),
    CONSTRAINT ck_dq_rule_severity CHECK ((severity IN ('BLOCKER', 'WARN', 'INFO'))),
    CONSTRAINT ck_dq_rule_type CHECK ((rule_type IN ('ROW_LEVEL', 'TABLE_LEVEL', 'CROSS_TABLE', 'CROSS_DAY')))
);
ALTER SEQUENCE batch.data_quality_rule_id_seq OWNED BY batch.data_quality_rule.id;
CREATE INDEX idx_dq_rule_scope ON batch.data_quality_rule USING btree (tenant_id, scope_business_key, enabled);
COMMENT ON TABLE batch.data_quality_rule IS 'ADR-021 数据对账规则定义；scope_business_key 前缀匹配 result_version.business_key';
COMMENT ON COLUMN batch.data_quality_rule.rule_type IS '数据质量规则类型。';
COMMENT ON COLUMN batch.data_quality_rule.threshold_json IS '质量阈值配置 JSON。';
COMMENT ON COLUMN batch.data_quality_rule.severity IS 'BLOCKER 失败阻塞 EFFECTIVE 链路（强制 MANUAL_APPROVAL）；WARN 仅记录；INFO 仅观测';

CREATE SEQUENCE batch.job_definition_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.job_definition (
    id bigint DEFAULT nextval('batch.job_definition_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    job_code character varying(128) NOT NULL,
    job_name character varying(256) NOT NULL,
    job_type character varying(32) NOT NULL,
    biz_type character varying(64),
    schedule_type character varying(32) NOT NULL,
    schedule_expr character varying(256),
    timezone character varying(64) NOT NULL,
    priority integer DEFAULT 5 NOT NULL,
    queue_code character varying(128),
    worker_group character varying(128),
    calendar_code character varying(128),
    window_code character varying(128),
    trigger_mode character varying(32) DEFAULT 'SCHEDULED'::character varying NOT NULL,
    dag_enabled boolean DEFAULT false NOT NULL,
    shard_strategy character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    retry_policy character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    retry_max_count integer DEFAULT 0 NOT NULL,
    timeout_seconds integer DEFAULT 0 NOT NULL,
    execution_handler character varying(256),
    param_schema jsonb,
    default_params jsonb,
    version integer DEFAULT 1 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(1024),
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    execution_mode character varying(16) DEFAULT 'FULL'::character varying NOT NULL,
    watermark_field character varying(64),
    previous_day_dependency_scope character varying(32) DEFAULT 'INHERIT'::character varying NOT NULL,
    job_group_code character varying(64),
    retry_policy_by_class jsonb,
    depends_on_job_code character varying(64),
    CONSTRAINT job_definition_pkey PRIMARY KEY (id),
    CONSTRAINT uk_job_definition_tenant_code UNIQUE (tenant_id, job_code),
    CONSTRAINT chk_job_definition_execution_mode CHECK ((execution_mode IN ('FULL', 'INCREMENTAL', 'CDC'))),
    CONSTRAINT ck_job_definition_job_type CHECK ((job_type IN ('GENERAL', 'IMPORT', 'EXPORT', 'PROCESS', 'DISPATCH', 'ATOMIC', 'BUNDLE_IMPORT', 'BUNDLE_EXPORT', 'BUNDLE_DISPATCH'))),
    CONSTRAINT ck_job_definition_previous_day_dependency_scope CHECK ((previous_day_dependency_scope IN ('INHERIT', 'NONE', 'SAME_JOB', 'SAME_JOB_GROUP', 'SAME_CALENDAR', 'CUSTOM_CHAIN'))),
    CONSTRAINT ck_job_definition_priority CHECK (((priority >= 1) AND (priority <= 9))),
    CONSTRAINT ck_job_definition_retry_max_count CHECK ((retry_max_count >= 0)),
    CONSTRAINT ck_job_definition_retry_policy CHECK ((retry_policy IN ('NONE', 'FIXED', 'EXPONENTIAL'))),
    CONSTRAINT ck_job_definition_schedule_expr_required CHECK (((schedule_type NOT IN ('CRON', 'FIXED_RATE')) OR ((schedule_expr IS NOT NULL) AND ((schedule_expr)::text <> ''::text)))),
    CONSTRAINT ck_job_definition_schedule_type CHECK ((schedule_type IN ('CRON', 'FIXED_RATE', 'MANUAL', 'EVENT', 'ONE_TIME'))),
    CONSTRAINT ck_job_definition_shard_strategy CHECK ((shard_strategy IN ('NONE', 'STATIC', 'DYNAMIC', 'AUTO'))),
    CONSTRAINT ck_job_definition_timeout_seconds CHECK ((timeout_seconds >= 0)),
    CONSTRAINT ck_job_definition_trigger_mode CHECK ((trigger_mode IN ('SCHEDULED', 'API', 'MANUAL', 'EVENT', 'MIXED')))
);
ALTER SEQUENCE batch.job_definition_id_seq OWNED BY batch.job_definition.id;
CREATE INDEX idx_job_definition_enabled ON batch.job_definition USING btree (tenant_id, enabled);
CREATE INDEX idx_job_definition_queue ON batch.job_definition USING btree (tenant_id, queue_code, enabled);
CREATE INDEX idx_job_definition_tenant_group ON batch.job_definition USING btree (tenant_id, job_group_code) WHERE (job_group_code IS NOT NULL);
CREATE INDEX idx_job_definition_tenant_id_desc ON batch.job_definition USING btree (tenant_id, id DESC);
CREATE INDEX idx_job_definition_worker_group ON batch.job_definition USING btree (worker_group, enabled);
CREATE UNIQUE INDEX uk_job_definition_tenant_id ON batch.job_definition USING btree (tenant_id, id);
COMMENT ON TABLE batch.job_definition IS '作业定义权威配置；Console 写入，Orchestrator 在 launch 时读取并生成 job_instance。';
COMMENT ON COLUMN batch.job_definition.job_type IS '任务执行类型。';
COMMENT ON COLUMN batch.job_definition.biz_type IS '任务定义所属业务类型。';
COMMENT ON COLUMN batch.job_definition.schedule_type IS '调度类型；决定 schedule_expr 的解释方式和触发器实现。';
COMMENT ON COLUMN batch.job_definition.schedule_expr IS '调度表达式；按 schedule_type 解析，cron 使用显式时区。';
COMMENT ON COLUMN batch.job_definition.timezone IS '作业调度时区；禁止使用 JVM 默认时区。';
COMMENT ON COLUMN batch.job_definition.priority IS '调度优先级；数值越大越优先。';
COMMENT ON COLUMN batch.job_definition.worker_group IS '默认目标 worker 组；调度时用于能力和容量匹配。';
COMMENT ON COLUMN batch.job_definition.calendar_code IS '关联业务日历编码；决定 biz_date 和批量日闸门。';
COMMENT ON COLUMN batch.job_definition.window_code IS '关联运行窗口编码；窗口外由 out_of_window_action 决定行为。';
COMMENT ON COLUMN batch.job_definition.trigger_mode IS '触发模式；区分自动调度、手工触发和外部触发入口。';
COMMENT ON COLUMN batch.job_definition.shard_strategy IS '分片策略；决定 job_instance 如何拆分为 job_partition。';
COMMENT ON COLUMN batch.job_definition.retry_policy IS '实例级失败重试策略。';
COMMENT ON COLUMN batch.job_definition.retry_max_count IS '实例级最大重试次数。';
COMMENT ON COLUMN batch.job_definition.timeout_seconds IS '实例级执行超时秒数。';
COMMENT ON COLUMN batch.job_definition.default_params IS '作业默认参数 JSON；在创建实例时快照到 params_snapshot。';
COMMENT ON COLUMN batch.job_definition.version IS '乐观锁版本；配置变更时递增。';
COMMENT ON COLUMN batch.job_definition.execution_mode IS '执行模式：FULL、INCREMENTAL 或 CDC。';
COMMENT ON COLUMN batch.job_definition.watermark_field IS 'INCREMENTAL 模式使用的水位列名，例如 update_time 或 id。';
COMMENT ON COLUMN batch.job_definition.previous_day_dependency_scope IS 'Job 级前一批量日依赖范围；INHERIT 表示采用 business_calendar.day_rollover_policy。';
COMMENT ON COLUMN batch.job_definition.job_group_code IS '业务分组码 — SAME_JOB_GROUP 前日门闩用; NULL 时该 scope 退化为 SAME_JOB 语义';
COMMENT ON COLUMN batch.job_definition.retry_policy_by_class IS 'ADR-012 按 class 重试策略 JSONB; 例: {"INFRASTRUCTURE":{"strategy":"EXPONENTIAL","maxAttempts":5}}; NULL = 用全局 retry_policy';
COMMENT ON COLUMN batch.job_definition.depends_on_job_code IS 'ADR-043: 上游 job code;非空时本触发器 fire 前要求该 job 同 bizDate 已 SUCCESS,否则跳过本次';

CREATE SEQUENCE batch.step_registry_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.step_registry (
    id bigint DEFAULT nextval('batch.step_registry_id_seq'::regclass) NOT NULL,
    module character varying(32) NOT NULL,
    impl_code character varying(128) NOT NULL,
    impl_class character varying(256) NOT NULL,
    registered_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    last_seen_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT step_registry_pkey PRIMARY KEY (id),
    CONSTRAINT uk_step_registry_module_impl UNIQUE (module, impl_code),
    CONSTRAINT ck_step_registry_module CHECK ((module IN ('IMPORT', 'EXPORT', 'DISPATCH', 'PROCESS', 'ORCHESTRATOR')))
);
ALTER SEQUENCE batch.step_registry_id_seq OWNED BY batch.step_registry.id;
CREATE INDEX idx_step_registry_module ON batch.step_registry USING btree (module);
COMMENT ON TABLE batch.step_registry IS '应用启动期上报 Step bean 清单；Excel 配置上传按此白名单校验 impl_code';
COMMENT ON COLUMN batch.step_registry.module IS '所属模块：IMPORT / EXPORT / DISPATCH / PROCESS / ORCHESTRATOR';
COMMENT ON COLUMN batch.step_registry.impl_code IS 'Spring bean name，对应 pipeline_step_definition.impl_code';
COMMENT ON COLUMN batch.step_registry.impl_class IS 'Step 实现类全限定名';
COMMENT ON COLUMN batch.step_registry.last_seen_at IS '最近一次应用启动登记的时间（快照策略下每次启动都会更新）';

CREATE SEQUENCE batch.tenant_scheduler_snapshot_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.tenant_scheduler_snapshot (
    id bigint DEFAULT nextval('batch.tenant_scheduler_snapshot_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    snapshot_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    fair_share_group character varying(128),
    policy_code character varying(128),
    active_jobs integer DEFAULT 0 NOT NULL,
    active_partitions integer DEFAULT 0 NOT NULL,
    max_jobs_base integer,
    burst_limit integer,
    effective_job_cap integer,
    group_active_jobs integer,
    group_max_jobs integer,
    quota_reset_policy character varying(32),
    online_workers integer,
    detail_json jsonb,
    CONSTRAINT tenant_scheduler_snapshot_pkey PRIMARY KEY (id)
);
ALTER SEQUENCE batch.tenant_scheduler_snapshot_id_seq OWNED BY batch.tenant_scheduler_snapshot.id;
CREATE INDEX idx_tenant_scheduler_snapshot_tenant_time ON batch.tenant_scheduler_snapshot USING btree (tenant_id, snapshot_at DESC);
COMMENT ON TABLE batch.tenant_scheduler_snapshot IS '公平调度计算快照；用于解释调度决策和容量诊断。';
COMMENT ON COLUMN batch.tenant_scheduler_snapshot.policy_code IS '快照中的配额策略编码。';
COMMENT ON COLUMN batch.tenant_scheduler_snapshot.quota_reset_policy IS '快照中的配额重置策略。';
COMMENT ON COLUMN batch.tenant_scheduler_snapshot.detail_json IS '租户调度策略快照详情 JSON。';

CREATE SEQUENCE batch.worker_registry_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.worker_registry (
    id bigint DEFAULT nextval('batch.worker_registry_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    worker_code character varying(128) NOT NULL,
    worker_group character varying(128) NOT NULL,
    host_name character varying(256),
    host_ip character varying(64),
    process_id character varying(64),
    capability_tags jsonb,
    resource_tag character varying(64),
    status character varying(32) DEFAULT 'ONLINE'::character varying NOT NULL,
    heartbeat_at timestamp with time zone NOT NULL,
    last_start_at timestamp with time zone,
    version character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    current_load integer DEFAULT 0 NOT NULL,
    drain_started_at timestamp with time zone,
    drain_deadline_at timestamp with time zone,
    max_concurrent integer DEFAULT 10 NOT NULL,
    is_self_hosted boolean DEFAULT false NOT NULL,
    build_id character varying(128),
    sdk_version character varying(64),
    worker_pool_code character varying(128),
    port integer,
    task_capabilities jsonb,
    replay_capabilities jsonb,
    CONSTRAINT worker_registry_pkey PRIMARY KEY (id),
    CONSTRAINT uk_worker_registry_tenant_worker UNIQUE (tenant_id, worker_code),
    CONSTRAINT ck_worker_registry_max_concurrent CHECK ((max_concurrent > 0)),
    CONSTRAINT ck_worker_registry_status CHECK ((status IN ('ONLINE', 'OFFLINE', 'DRAINING', 'DECOMMISSIONED')))
);
ALTER SEQUENCE batch.worker_registry_id_seq OWNED BY batch.worker_registry.id;
CREATE INDEX idx_worker_registry_group_status ON batch.worker_registry USING btree (worker_group, status);
CREATE INDEX idx_worker_registry_heartbeat_at ON batch.worker_registry USING btree (heartbeat_at);
CREATE INDEX idx_worker_registry_load ON batch.worker_registry USING btree (tenant_id, worker_group, status, current_load);
CREATE INDEX idx_worker_registry_pool_status_load ON batch.worker_registry USING btree (tenant_id, worker_pool_code, status, current_load, heartbeat_at DESC);
COMMENT ON TABLE batch.worker_registry IS '在线 worker 注册与心跳快照；调度容量判断的输入。';
COMMENT ON COLUMN batch.worker_registry.worker_group IS 'Worker 所属调度组。';
COMMENT ON COLUMN batch.worker_registry.capability_tags IS 'Worker 能力标签 JSON。';
COMMENT ON COLUMN batch.worker_registry.status IS 'Worker 在线、draining 或离线状态。';
COMMENT ON COLUMN batch.worker_registry.version IS 'Worker 注册信息乐观锁版本。';
COMMENT ON COLUMN batch.worker_registry.drain_started_at IS '收到 DRAINING 请求的时刻。';
COMMENT ON COLUMN batch.worker_registry.drain_deadline_at IS '超过此时刻后，Orchestrator 可以接管仍在执行中的任务。';
COMMENT ON COLUMN batch.worker_registry.max_concurrent IS 'V87 (2026-05-03): worker 并发上限, current_load >= max_concurrent 时 selector skip 实现反压';
COMMENT ON COLUMN batch.worker_registry.is_self_hosted IS 'ADR-035 自托管标识:true=SDK 注册的租户自托管 worker(batch-worker-sdk);false=平台代部署内建 worker(默认)';
COMMENT ON COLUMN batch.worker_registry.sdk_version IS 'Worker SDK 协议版本。';
COMMENT ON COLUMN batch.worker_registry.worker_pool_code IS '稳定的 Kafka 路由池代码；worker_code 标识一个具体运行实例';
COMMENT ON COLUMN batch.worker_registry.port IS 'Worker 实际监听 HTTP 端口；NULL=未上报（老 worker / 老 SDK / 非 web 上下文或端口未绑定）';
COMMENT ON COLUMN batch.worker_registry.task_capabilities IS 'Worker 注册时上报的执行器能力摘要，仅用于运维展示，不作为任务路由依据';
COMMENT ON COLUMN batch.worker_registry.replay_capabilities IS 'Worker 注册时上报的重放能力声明目录；未声明时按失败关闭处理。';

CREATE SEQUENCE batch.workflow_definition_version_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.workflow_definition_version (
    id bigint DEFAULT nextval('batch.workflow_definition_version_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    workflow_code character varying(128) NOT NULL,
    version integer NOT NULL,
    workflow_name character varying(256),
    workflow_type character varying(32),
    enabled boolean,
    nodes_json jsonb NOT NULL,
    edges_json jsonb NOT NULL,
    saved_by character varying(64),
    saved_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    summary character varying(512),
    schedule_type character varying(32),
    schedule_expr character varying(256),
    timezone character varying(64),
    trigger_mode character varying(32),
    calendar_code character varying(128),
    depends_on_job_code character varying(128),
    schedule_enabled boolean,
    CONSTRAINT workflow_definition_version_pkey PRIMARY KEY (id),
    CONSTRAINT uk_workflow_definition_version_tenant_def_ver UNIQUE (tenant_id, workflow_definition_id, version)
);
ALTER SEQUENCE batch.workflow_definition_version_id_seq OWNED BY batch.workflow_definition_version.id;
CREATE INDEX idx_workflow_definition_version_def_ver_desc ON batch.workflow_definition_version USING btree (workflow_definition_id, version DESC);
COMMENT ON TABLE batch.workflow_definition_version IS 'workflow-dag-designer Polish — fullUpdate 每次写入主表 version+1 后,同事务追加一行快照;FE diff 页拉历史版本';
COMMENT ON COLUMN batch.workflow_definition_version.workflow_definition_id IS '反向引用 batch.workflow_definition.id(主表)';
COMMENT ON COLUMN batch.workflow_definition_version.version IS '与主表 version 同步;每次 fullUpdate 后 += 1';
COMMENT ON COLUMN batch.workflow_definition_version.workflow_type IS '工作流定义类型。';
COMMENT ON COLUMN batch.workflow_definition_version.nodes_json IS '整 nodes 列表序列化(ObjectMapper.writeValueAsString),反序列化由 console-api 负责';
COMMENT ON COLUMN batch.workflow_definition_version.edges_json IS '整 edges 列表序列化(ObjectMapper.writeValueAsString),反序列化由 console-api 负责';
COMMENT ON COLUMN batch.workflow_definition_version.saved_by IS '触发 fullUpdate 的 console 账号(SecurityContext.username)';
COMMENT ON COLUMN batch.workflow_definition_version.summary IS '可空,描述本次改动;Spike 阶段 FE 未提交字段,留空预留';
COMMENT ON COLUMN batch.workflow_definition_version.schedule_type IS '完整 Workflow 定义版本中冻结的调度类型；V241 之前写入的快照为空。';
COMMENT ON COLUMN batch.workflow_definition_version.schedule_expr IS '完整 Workflow 定义版本中冻结的调度表达式；V241 之前写入的快照为空。';
COMMENT ON COLUMN batch.workflow_definition_version.timezone IS '完整 Workflow 定义版本中冻结的调度时区；V241 之前写入的快照为空。';
COMMENT ON COLUMN batch.workflow_definition_version.trigger_mode IS '完整 Workflow 定义版本中冻结的触发模式；V241 之前写入的快照为空。';
COMMENT ON COLUMN batch.workflow_definition_version.calendar_code IS '完整 Workflow 定义版本中冻结的业务日历；V241 之前写入的快照为空。';
COMMENT ON COLUMN batch.workflow_definition_version.depends_on_job_code IS '完整 Workflow 定义版本中冻结的旧版 Job 依赖；V241 之前写入的快照为空。';
COMMENT ON COLUMN batch.workflow_definition_version.schedule_enabled IS '此版本冻结的 Workflow 触发调度开关；V249 之前写入的快照为空。';

CREATE SEQUENCE batch.asset_freshness_policy_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.asset_freshness_policy (
    id bigint DEFAULT nextval('batch.asset_freshness_policy_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    asset_code character varying(128) NOT NULL,
    asset_type character varying(32) DEFAULT 'JOB'::character varying NOT NULL,
    expected_by_local_time time without time zone NOT NULL,
    timezone character varying(64) DEFAULT 'UTC'::character varying NOT NULL,
    stale_after_seconds integer DEFAULT 0 NOT NULL,
    lookback_days integer DEFAULT 1 NOT NULL,
    severity character varying(16) DEFAULT 'WARN'::character varying NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT asset_freshness_policy_pkey PRIMARY KEY (id),
    CONSTRAINT uk_asset_freshness_policy_tenant_asset UNIQUE (tenant_id, asset_code, asset_type),
    CONSTRAINT ck_asset_freshness_policy_lookback CHECK (((lookback_days >= 1) AND (lookback_days <= 31))),
    CONSTRAINT ck_asset_freshness_policy_severity CHECK ((severity IN ('INFO', 'WARN', 'ERROR', 'CRITICAL'))),
    CONSTRAINT ck_asset_freshness_policy_stale_after CHECK ((stale_after_seconds >= 0)),
    CONSTRAINT ck_asset_freshness_policy_type CHECK (((asset_type)::text = 'JOB'::text)),
    CONSTRAINT fk_asset_freshness_policy_job_definition_tenant FOREIGN KEY (tenant_id, asset_code) REFERENCES job_definition(tenant_id, job_code) ON DELETE CASCADE
);
ALTER SEQUENCE batch.asset_freshness_policy_id_seq OWNED BY batch.asset_freshness_policy.id;
CREATE INDEX idx_asset_freshness_policy_enabled ON batch.asset_freshness_policy USING btree (enabled, tenant_id, asset_code) WHERE (enabled = true);
COMMENT ON TABLE batch.asset_freshness_policy IS 'BFS JOB asset freshness SLA 策略;用于生成 missing/stale alert_event,不参与 readiness 放行裁决';
COMMENT ON COLUMN batch.asset_freshness_policy.asset_code IS 'JOB 类型下等于 job_code';
COMMENT ON COLUMN batch.asset_freshness_policy.asset_type IS '资产对象类型。';
COMMENT ON COLUMN batch.asset_freshness_policy.expected_by_local_time IS '每天该业务日结果应生效的本地时间';
COMMENT ON COLUMN batch.asset_freshness_policy.timezone IS '新鲜度判断所用 IANA 时区。';
COMMENT ON COLUMN batch.asset_freshness_policy.stale_after_seconds IS 'expected_by_local_time 之后的宽限秒数;超出后告警从 MISSING 升为 STALE';
COMMENT ON COLUMN batch.asset_freshness_policy.lookback_days IS '每轮向前扫描的业务日天数,包含当前本地日期';

CREATE TABLE batch.job_definition_version (
    id bigint GENERATED BY DEFAULT AS IDENTITY,
    tenant_id character varying(64) NOT NULL,
    job_definition_id bigint NOT NULL,
    job_code character varying(128) NOT NULL,
    version integer NOT NULL,
    config_hash character varying(64) NOT NULL,
    config_snapshot jsonb NOT NULL,
    change_type character varying(32) DEFAULT 'UPDATE'::character varying NOT NULL,
    source_version integer,
    change_reason character varying(512),
    saved_by character varying(64),
    saved_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT job_definition_version_pkey PRIMARY KEY (id),
    CONSTRAINT uk_job_definition_version_tenant_def_ver UNIQUE (tenant_id, job_definition_id, version),
    CONSTRAINT ck_job_definition_version_change_type CHECK ((change_type IN ('CREATE', 'UPDATE', 'ROLLBACK', 'IMPORT', 'BACKFILL'))),
    CONSTRAINT ck_job_definition_version_positive CHECK ((version >= 1)),
    CONSTRAINT fk_job_definition_version_job_def FOREIGN KEY (tenant_id, job_definition_id) REFERENCES job_definition(tenant_id, id) ON DELETE CASCADE
);
CREATE INDEX idx_job_definition_version_def_ver_desc ON batch.job_definition_version USING btree (tenant_id, job_definition_id, version DESC);
COMMENT ON TABLE batch.job_definition_version IS '作业定义不可变执行配置版本快照表，支持版本历史查询、字段级对比与追加式回滚。';
COMMENT ON COLUMN batch.job_definition_version.job_definition_id IS '关联 batch.job_definition.id（同租户复合外键）。';
COMMENT ON COLUMN batch.job_definition_version.version IS '作业定义执行配置版本号，仅执行核心字段发生有效变更或回滚时单调递增。';
COMMENT ON COLUMN batch.job_definition_version.config_hash IS '规范化执行配置快照（去空白、JSON 键排序）的 SHA-256 摘要，用于幂等去重比较。';
COMMENT ON COLUMN batch.job_definition_version.config_snapshot IS '不可变执行核心配置 JSONB 快照（含执行器、参数、分片、重试、超时、路由与依赖规则，不含启停与监控阈值）。';
COMMENT ON COLUMN batch.job_definition_version.change_type IS '版本来源类型：CREATE（新建/复制）、UPDATE（执行配置更新）、ROLLBACK（追加式回滚）、IMPORT（配置包导入）、BACKFILL（存量基线回填）。';
COMMENT ON COLUMN batch.job_definition_version.source_version IS '回滚产生新版本时记录的来源版本号；非回滚版本为空。';
COMMENT ON COLUMN batch.job_definition_version.change_reason IS '变更或回滚操作说明。';
COMMENT ON COLUMN batch.job_definition_version.saved_by IS '保存该版本快照的操作人标识。';

CREATE TABLE batch.job_dependency (
    tenant_id character varying(64) NOT NULL,
    downstream_job_code character varying(128) NOT NULL,
    upstream_job_code character varying(128) NOT NULL,
    dependency_order smallint NOT NULL,
    readiness_mode character varying(32) DEFAULT 'EFFECTIVE_RESULT'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    biz_date_alignment character varying(32) DEFAULT 'SAME_DAY'::character varying NOT NULL,
    CONSTRAINT pk_job_dependency PRIMARY KEY (tenant_id, downstream_job_code, upstream_job_code),
    CONSTRAINT uk_job_dependency_order UNIQUE (tenant_id, downstream_job_code, dependency_order),
    CONSTRAINT ck_job_dependency_biz_date_alignment CHECK ((biz_date_alignment IN ('SAME_DAY', 'PREVIOUS_BIZ_DAY'))),
    CONSTRAINT ck_job_dependency_not_self CHECK (((downstream_job_code)::text <> (upstream_job_code)::text)),
    CONSTRAINT ck_job_dependency_order CHECK ((dependency_order >= 0)),
    CONSTRAINT ck_job_dependency_readiness_mode CHECK (((readiness_mode)::text = 'EFFECTIVE_RESULT'::text)),
    CONSTRAINT fk_job_dependency_downstream FOREIGN KEY (tenant_id, downstream_job_code) REFERENCES job_definition(tenant_id, job_code) ON DELETE CASCADE,
    CONSTRAINT fk_job_dependency_upstream FOREIGN KEY (tenant_id, upstream_job_code) REFERENCES job_definition(tenant_id, job_code)
);
CREATE INDEX idx_job_dependency_upstream ON batch.job_dependency USING btree (tenant_id, upstream_job_code, downstream_job_code);
COMMENT ON TABLE batch.job_dependency IS '作业间调度依赖；一个下游可声明多个上游，调度 fire 需全部满足 readiness_mode';
COMMENT ON COLUMN batch.job_dependency.dependency_order IS 'Console 展示和验证时的稳定顺序；依赖判断采用 AND 语义';
COMMENT ON COLUMN batch.job_dependency.readiness_mode IS '本版本固定 EFFECTIVE_RESULT，与旧 depends_on_job_code 的 readiness 语义一致';
COMMENT ON COLUMN batch.job_dependency.biz_date_alignment IS '上游结果业务日对齐策略；PREVIOUS_BIZ_DAY 使用现有周一至周五算术，不感知节假日';

CREATE SEQUENCE batch.workflow_definition_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.workflow_definition (
    id bigint DEFAULT nextval('batch.workflow_definition_id_seq'::regclass) NOT NULL,
    tenant_id character varying(64) NOT NULL,
    workflow_code character varying(128) NOT NULL,
    workflow_name character varying(256) NOT NULL,
    workflow_type character varying(32) DEFAULT 'DAG'::character varying NOT NULL,
    version integer DEFAULT 1 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    description character varying(1024),
    created_by character varying(64),
    updated_by character varying(64),
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    single_job_definition_id bigint,
    schedule_type character varying(32) DEFAULT 'MANUAL'::character varying NOT NULL,
    schedule_expr character varying(256),
    timezone character varying(64),
    trigger_mode character varying(32) DEFAULT 'MANUAL'::character varying NOT NULL,
    calendar_code character varying(128),
    depends_on_job_code character varying(128),
    schedule_enabled boolean DEFAULT true NOT NULL,
    max_active_runs_per_biz_date integer DEFAULT 1 NOT NULL,
    CONSTRAINT workflow_definition_pkey PRIMARY KEY (id),
    CONSTRAINT uk_workflow_definition_tenant_code_version UNIQUE (tenant_id, workflow_code, version),
    CONSTRAINT ck_workflow_definition_cron_expr_required CHECK (((schedule_type NOT IN ('CRON', 'FIXED_RATE')) OR (NULLIF(btrim((schedule_expr)::text), ''::text) IS NOT NULL))),
    CONSTRAINT ck_workflow_definition_max_active_runs CHECK (((max_active_runs_per_biz_date >= 1) AND (max_active_runs_per_biz_date <= 64))),
    CONSTRAINT ck_workflow_definition_schedule_type CHECK ((schedule_type IN ('CRON', 'FIXED_RATE', 'MANUAL', 'EVENT', 'ONE_TIME'))),
    CONSTRAINT ck_workflow_definition_trigger_mode CHECK ((trigger_mode IN ('SCHEDULED', 'API', 'MANUAL', 'EVENT', 'MIXED'))),
    CONSTRAINT ck_workflow_definition_type CHECK ((workflow_type IN ('DAG', 'PIPELINE', 'MIXED'))),
    CONSTRAINT fk_workflow_single_job_definition FOREIGN KEY (tenant_id, single_job_definition_id) REFERENCES job_definition(tenant_id, id)
);
ALTER SEQUENCE batch.workflow_definition_id_seq OWNED BY batch.workflow_definition.id;
CREATE INDEX idx_workflow_definition_enabled ON batch.workflow_definition USING btree (tenant_id, enabled);
CREATE INDEX idx_workflow_definition_scheduled ON batch.workflow_definition USING btree (tenant_id, schedule_type, trigger_mode, workflow_code) WHERE ((enabled = true) AND (schedule_type IN ('CRON', 'FIXED_RATE')));
CREATE INDEX idx_workflow_definition_tenant_code_version ON batch.workflow_definition USING btree (tenant_id, workflow_code, version DESC, id DESC);
CREATE UNIQUE INDEX uk_workflow_definition_tenant_id ON batch.workflow_definition USING btree (tenant_id, id);
CREATE UNIQUE INDEX uk_workflow_definition_tenant_id_calendar ON batch.workflow_definition USING btree (tenant_id, id, calendar_code);
CREATE UNIQUE INDEX uk_workflow_single_job_definition ON batch.workflow_definition USING btree (tenant_id, single_job_definition_id) WHERE (single_job_definition_id IS NOT NULL);
COMMENT ON TABLE batch.workflow_definition IS '租户工作流 DAG 定义；Console 配置的节点和边的聚合根。';
COMMENT ON COLUMN batch.workflow_definition.workflow_type IS '工作流类型；约束可用节点和编排语义。';
COMMENT ON COLUMN batch.workflow_definition.version IS '定义乐观锁版本。';
COMMENT ON COLUMN batch.workflow_definition.single_job_definition_id IS '由平台维护的关联，指向此默认单作业 Workflow 所代表的 Job 定义；组合 Workflow 时为空。';
COMMENT ON COLUMN batch.workflow_definition.schedule_type IS 'Workflow 级调度类型；顶层触发调度由 Workflow 负责。';
COMMENT ON COLUMN batch.workflow_definition.schedule_expr IS 'Workflow 触发调度器使用的 Workflow 级调度表达式。';
COMMENT ON COLUMN batch.workflow_definition.timezone IS '用于解析 Workflow 触发时刻和业务日期的 IANA 时区。';
COMMENT ON COLUMN batch.workflow_definition.trigger_mode IS 'Workflow 触发入口模式（SCHEDULED/API/MANUAL/EVENT/MIXED）。';
COMMENT ON COLUMN batch.workflow_definition.calendar_code IS '用于解析 Workflow 触发业务日期的租户业务日历。';
COMMENT ON COLUMN batch.workflow_definition.depends_on_job_code IS 'Workflow 调度的上游 Job 就绪依赖；引用同一业务日内的上游作业。';
COMMENT ON COLUMN batch.workflow_definition.schedule_enabled IS 'Workflow 触发调度开关；独立于 workflow_definition.enabled 和 job_definition.enabled。';
COMMENT ON COLUMN batch.workflow_definition.max_active_runs_per_biz_date IS '同一租户、Workflow、业务日与执行模式允许同时存在的 CREATED/RUNNING 根运行上限；默认 1。';

CREATE SEQUENCE batch.workflow_edge_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.workflow_edge (
    id bigint DEFAULT nextval('batch.workflow_edge_id_seq'::regclass) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    from_node_code character varying(128) NOT NULL,
    to_node_code character varying(128) NOT NULL,
    edge_type character varying(32) DEFAULT 'SUCCESS'::character varying NOT NULL,
    condition_expr character varying(1024),
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    tenant_id character varying(64) NOT NULL,
    CONSTRAINT workflow_edge_pkey PRIMARY KEY (id),
    CONSTRAINT uk_workflow_edge UNIQUE (tenant_id, workflow_definition_id, from_node_code, to_node_code, edge_type),
    CONSTRAINT ck_workflow_edge_type CHECK ((edge_type IN ('SUCCESS', 'FAILURE', 'CONDITION', 'ALWAYS'))),
    CONSTRAINT fk_workflow_edge_definition_tenant FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES workflow_definition(tenant_id, id)
);
ALTER SEQUENCE batch.workflow_edge_id_seq OWNED BY batch.workflow_edge.id;
CREATE INDEX idx_workflow_edge_from ON batch.workflow_edge USING btree (workflow_definition_id, from_node_code);
CREATE INDEX idx_workflow_edge_tenant_def ON batch.workflow_edge USING btree (tenant_id, workflow_definition_id);
CREATE INDEX idx_workflow_edge_to ON batch.workflow_edge USING btree (workflow_definition_id, to_node_code);
COMMENT ON TABLE batch.workflow_edge IS '工作流 DAG 边定义；描述节点间的控制流和条件表达式。';
COMMENT ON COLUMN batch.workflow_edge.edge_type IS '边类型；决定条件与默认推进规则。';
COMMENT ON COLUMN batch.workflow_edge.condition_expr IS '条件边表达式；由工作流解释器按受限语法计算。';
COMMENT ON COLUMN batch.workflow_edge.tenant_id IS 'V85(2026-05-03) 补充,取自 workflow_definition.tenant_id;落地 unique(tenant_id, ...) 多租隔离原则';

CREATE SEQUENCE batch.workflow_node_id_seq
    AS bigint
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE batch.workflow_node (
    id bigint DEFAULT nextval('batch.workflow_node_id_seq'::regclass) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    node_code character varying(128) NOT NULL,
    node_name character varying(256) NOT NULL,
    node_type character varying(32) NOT NULL,
    related_job_code character varying(128),
    worker_group character varying(128),
    window_code character varying(128),
    node_order integer DEFAULT 0 NOT NULL,
    retry_policy character varying(32) DEFAULT 'NONE'::character varying NOT NULL,
    retry_max_count integer DEFAULT 0 NOT NULL,
    timeout_seconds integer DEFAULT 0 NOT NULL,
    node_params jsonb,
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    tenant_id character varying(64) NOT NULL,
    cross_day_dependencies jsonb,
    cross_day_dependency_timeout_seconds integer DEFAULT 86400 NOT NULL,
    task_timeout_seconds integer,
    CONSTRAINT workflow_node_pkey PRIMARY KEY (id),
    CONSTRAINT uk_workflow_node_def_code UNIQUE (tenant_id, workflow_definition_id, node_code),
    CONSTRAINT ck_workflow_node_cross_day_timeout CHECK ((cross_day_dependency_timeout_seconds >= 0)),
    CONSTRAINT ck_workflow_node_order CHECK ((node_order >= 0)),
    CONSTRAINT ck_workflow_node_retry_max_count CHECK ((retry_max_count >= 0)),
    CONSTRAINT ck_workflow_node_retry_policy CHECK ((retry_policy IN ('NONE', 'FIXED', 'EXPONENTIAL'))),
    CONSTRAINT ck_workflow_node_timeout_seconds CHECK ((timeout_seconds >= 0)),
    CONSTRAINT ck_workflow_node_type CHECK ((node_type IN ('TASK', 'GATEWAY', 'START', 'END', 'WAIT', 'JOB'))),
    CONSTRAINT fk_workflow_node_definition_tenant FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES workflow_definition(tenant_id, id)
);
ALTER SEQUENCE batch.workflow_node_id_seq OWNED BY batch.workflow_node.id;
CREATE INDEX idx_workflow_node_tenant_code ON batch.workflow_node USING btree (tenant_id, node_code);
CREATE INDEX idx_workflow_node_type_enabled ON batch.workflow_node USING btree (node_type, enabled);
COMMENT ON TABLE batch.workflow_node IS 'Workflow 节点定义；ADR-018 起新增 cross_day_dependencies / cross_day_dependency_timeout_seconds 支持跨批量日依赖';
COMMENT ON COLUMN batch.workflow_node.node_type IS '节点类型；决定任务、传感器或控制逻辑。';
COMMENT ON COLUMN batch.workflow_node.related_job_code IS 'JOB 节点关联的作业编码。';
COMMENT ON COLUMN batch.workflow_node.window_code IS '节点允许运行的批量窗口编码。';
COMMENT ON COLUMN batch.workflow_node.retry_policy IS '节点失败重试策略。';
COMMENT ON COLUMN batch.workflow_node.retry_max_count IS '节点最大重试次数。';
COMMENT ON COLUMN batch.workflow_node.timeout_seconds IS '节点执行超时秒数。';
COMMENT ON COLUMN batch.workflow_node.node_params IS '节点参数 JSON；执行时解析为受控输入。';
COMMENT ON COLUMN batch.workflow_node.tenant_id IS 'V84(2026-05-03) 补充,取自 workflow_definition.tenant_id;落地 unique(tenant_id, ...) 多租隔离原则';
COMMENT ON COLUMN batch.workflow_node.cross_day_dependencies IS 'ADR-018 跨批量日上游依赖声明；JSONB 数组元素包含 alias、jobCode、bizDateOffset 或 bizDateRange、scope、consumeVersionStrategy 和可选 specificVersionNo；NULL 表示无跨日依赖。';
COMMENT ON COLUMN batch.workflow_node.cross_day_dependency_timeout_seconds IS 'ADR-018 依赖未齐的等待上限秒数; 0 表示永不超时; 超时后按 scope: REQUIRED→FAIL, OPTIONAL→continue';
COMMENT ON COLUMN batch.workflow_node.task_timeout_seconds IS 'ORCH-P4-2 task 级 startToClose timeout（秒）；NULL/0 = 无 timeout，超时平台主动 cancel';

CREATE TABLE batch.workflow_single_job_promotion_log (
    tenant_id character varying(64) NOT NULL,
    workflow_definition_id bigint NOT NULL,
    original_single_job_definition_id bigint NOT NULL,
    original_workflow_code character varying(128) NOT NULL,
    replacement_shell_workflow_id bigint,
    promoted_at timestamp with time zone DEFAULT CURRENT_TIMESTAMP NOT NULL,
    CONSTRAINT pk_workflow_single_job_promotion_log PRIMARY KEY (tenant_id, workflow_definition_id),
    CONSTRAINT uk_workflow_single_job_promotion_log_job UNIQUE (tenant_id, original_single_job_definition_id),
    CONSTRAINT fk_wf_promo_log_job_def FOREIGN KEY (tenant_id, original_single_job_definition_id) REFERENCES job_definition(tenant_id, id),
    CONSTRAINT fk_wf_promo_log_replacement_shell FOREIGN KEY (tenant_id, replacement_shell_workflow_id) REFERENCES workflow_definition(tenant_id, id),
    CONSTRAINT fk_wf_promo_log_workflow_def FOREIGN KEY (tenant_id, workflow_definition_id) REFERENCES workflow_definition(tenant_id, id)
);
COMMENT ON TABLE batch.workflow_single_job_promotion_log IS '方案 B 存量定时受管单作业工作流原地升格迁移审计表，支持幂等重跑与安全回滚。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.workflow_definition_id IS '原地升格为标准工作流的原 workflow_definition.id（保持 id 与 workflow_code 不变）。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.original_single_job_definition_id IS '升格前该工作流绑定的 job_definition.id，用于回滚恢复 single_job_definition_id。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.original_workflow_code IS '升格前原工作流的 workflow_code 快照，用于核对 Quartz JobKey 连续性。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.replacement_shell_workflow_id IS '升格后为原作业补建的纯手动内部托管壳 workflow_definition.id。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.promoted_at IS '执行原地升格迁移的时间戳。';
