-- =========================================================
-- V12 - 平台数据库函数、触发器、行级安全（RLS）策略与 PUBLIC 权限收口
-- 说明：依赖 V1–V11；集中定义全部非扩展函数、完整性/围栏触发器、多租户 RLS 策略与最小权限收口。
-- =========================================================

-- ── 1. 函数与触发器函数 ─────────────────────────────────────────

CREATE OR REPLACE FUNCTION batch.acquire_batch_day_settlement_fence(p_tenant_id character varying, p_calendar_code character varying, p_biz_date date)
 RETURNS bigint
 LANGUAGE plpgsql
AS $function$
DECLARE
    lock_key BIGINT;
BEGIN
    IF p_tenant_id IS NULL OR p_calendar_code IS NULL OR p_biz_date IS NULL THEN
        RAISE EXCEPTION 'batch-day settlement fence requires tenant, calendar and business date';
    END IF;

    lock_key := hashtextextended(
        jsonb_build_array(
            p_tenant_id,
            p_calendar_code,
            to_char(p_biz_date, 'YYYY-MM-DD')
        )::text,
        26820261014
    );
    PERFORM pg_advisory_xact_lock(lock_key);
    RETURN lock_key;
END;
$function$;
COMMENT ON FUNCTION batch.acquire_batch_day_settlement_fence(p_tenant_id character varying, p_calendar_code character varying, p_biz_date date) IS '由批次日结算以及相同租户、日历和业务日期的所有工作项/预期项写入方共享的事务级围栏。';

CREATE OR REPLACE FUNCTION batch.acquire_batch_day_settlement_fence_shared(p_tenant_id character varying, p_calendar_code character varying, p_biz_date date)
 RETURNS bigint
 LANGUAGE plpgsql
AS $function$
DECLARE
    lock_key BIGINT;
BEGIN
    IF p_tenant_id IS NULL OR p_calendar_code IS NULL OR p_biz_date IS NULL THEN
        RAISE EXCEPTION 'batch-day settlement fence requires tenant, calendar and business date';
    END IF;

    lock_key := hashtextextended(
        jsonb_build_array(
            p_tenant_id,
            p_calendar_code,
            to_char(p_biz_date, 'YYYY-MM-DD')
        )::text,
        26820261014
    );
    PERFORM pg_advisory_xact_lock_shared(lock_key);
    RETURN lock_key;
END;
$function$;
COMMENT ON FUNCTION batch.acquire_batch_day_settlement_fence_shared(p_tenant_id character varying, p_calendar_code character varying, p_biz_date date) IS '批次日结算栅栏的共享读者版本：与独占版共用 key，读者之间不互斥，结算的独占请求会等待读者提交。';

CREATE OR REPLACE FUNCTION batch.bump_tenant_configuration_revision()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'batch', 'pg_temp'
AS $function$
DECLARE
    old_tenant_id TEXT;
    new_tenant_id TEXT;
    old_row JSONB;
    new_row JSONB;
BEGIN
    IF TG_OP <> 'INSERT' THEN
        old_row := to_jsonb(OLD);
        old_tenant_id := old_row ->> 'tenant_id';
    END IF;
    IF TG_OP <> 'DELETE' THEN
        new_row := to_jsonb(NEW);
        new_tenant_id := new_row ->> 'tenant_id';
    END IF;

    IF old_tenant_id IS NOT NULL THEN
        INSERT INTO batch.tenant_configuration_revision (tenant_id, revision, updated_at)
        VALUES (old_tenant_id, 1, clock_timestamp())
        ON CONFLICT (tenant_id) DO UPDATE
        SET revision = batch.tenant_configuration_revision.revision + 1,
            updated_at = clock_timestamp();
    END IF;

    IF new_tenant_id IS NOT NULL AND new_tenant_id IS DISTINCT FROM old_tenant_id THEN
        INSERT INTO batch.tenant_configuration_revision (tenant_id, revision, updated_at)
        VALUES (new_tenant_id, 1, clock_timestamp())
        ON CONFLICT (tenant_id) DO UPDATE
        SET revision = batch.tenant_configuration_revision.revision + 1,
            updated_at = clock_timestamp();
    END IF;

    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.check_data_quality_check_job_instance_reference()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
DECLARE
    matching_instance_count BIGINT;
BEGIN
    SELECT count(*)
      INTO matching_instance_count
      FROM (
          SELECT job_instance.id
            FROM batch.job_instance job_instance
           WHERE job_instance.tenant_id = NEW.tenant_id
             AND job_instance.id = NEW.job_instance_id
           FOR KEY SHARE
      ) matching_instances;

    IF matching_instance_count <> 1 THEN
        RAISE EXCEPTION USING
            ERRCODE = '23503',
            CONSTRAINT = 'fk_dq_check_job_instance_reference',
            MESSAGE = 'data_quality_check must reference exactly one same-tenant JobInstance';
    END IF;

    RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.check_data_quality_check_job_instance_reference() IS '将 DQ 历史 JobInstance 关联与父记录删除串行化，并要求存在且仅存在一条同租户活跃父记录。';

CREATE OR REPLACE FUNCTION batch.check_trigger_request_job_instance_reference()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
BEGIN
  IF NEW.related_job_instance_id IS NOT NULL THEN
    PERFORM 1
      FROM batch.job_instance
     WHERE id = NEW.related_job_instance_id
       AND tenant_id = NEW.tenant_id
     FOR KEY SHARE;

    IF NOT FOUND THEN
      RAISE EXCEPTION USING
        ERRCODE = '23503',
        CONSTRAINT = 'fk_trigger_request_related_job_instance_reference',
        MESSAGE = 'trigger_request related_job_instance_id must reference an existing JobInstance in the same tenant';
    END IF;
  END IF;
  RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.check_trigger_request_job_instance_reference() IS '将 TriggerRequest 历史 JobInstance 关联与父记录删除串行化，并在没有热外键的情况下确保同租户父记录存在。';

CREATE OR REPLACE FUNCTION batch.check_workflow_node_run_job_instance_tenant()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
DECLARE
    owning_tenant_id VARCHAR(64);
BEGIN
    IF NEW.job_instance_id IS NULL THEN
        RETURN NEW;
    END IF;

    SELECT workflow_run.tenant_id
      INTO owning_tenant_id
      FROM batch.workflow_run workflow_run
     WHERE workflow_run.id = NEW.workflow_run_id;

    IF owning_tenant_id IS NULL THEN
        RAISE EXCEPTION 'workflow_node_run job_instance_id (%) has no owning workflow run (%)',
            NEW.job_instance_id, NEW.workflow_run_id
            USING ERRCODE = '23503',
                  CONSTRAINT = 'fk_workflow_node_run_job_instance_reference';
    END IF;

    -- 通过父表行锁，将关联写入与分区父表的删除和标识变更串行化。
    PERFORM job_instance.id
      FROM batch.job_instance job_instance
     WHERE job_instance.tenant_id = owning_tenant_id
       AND job_instance.id = NEW.job_instance_id
     FOR KEY SHARE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'workflow_node_run job_instance_id (%) must belong to workflow_run tenant (%)',
            NEW.job_instance_id, owning_tenant_id
            USING ERRCODE = '23503',
                  CONSTRAINT = 'fk_workflow_node_run_job_instance_reference';
    END IF;

    RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.check_workflow_run_tenant_consistency()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
BEGIN
  IF NEW.related_job_instance_id IS NOT NULL THEN
    PERFORM 1
      FROM batch.job_instance
     WHERE id = NEW.related_job_instance_id
       AND tenant_id = NEW.tenant_id
     FOR KEY SHARE;

    IF NOT FOUND THEN
      RAISE EXCEPTION USING
        ERRCODE = '23503',
        CONSTRAINT = 'fk_workflow_run_related_job_instance_reference',
        MESSAGE = 'workflow_run related_job_instance_id must reference an existing JobInstance in the same tenant';
    END IF;
  END IF;
  RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.cleanup_missing_resource_tag_parent()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'pg_catalog', 'batch', 'pg_temp'
AS $function$
DECLARE
    old_tenant_id TEXT;
    old_resource_code TEXT;
    target_still_exists BOOLEAN;
BEGIN
    old_tenant_id := to_jsonb(OLD) ->> 'tenant_id';
    old_resource_code := to_jsonb(OLD) ->> TG_ARGV[1];

    EXECUTE pg_catalog.format(
        'SELECT EXISTS (SELECT 1 FROM batch.%I WHERE tenant_id = $1 AND %I = $2)',
        TG_ARGV[2], TG_ARGV[1])
       INTO target_still_exists
       USING old_tenant_id, old_resource_code;

    IF NOT target_still_exists THEN
        DELETE FROM batch.resource_tag
         WHERE tenant_id = old_tenant_id
           AND resource_type = TG_ARGV[0]
           AND resource_code = old_resource_code;
    END IF;
    RETURN NULL;
END;
$function$;
COMMENT ON FUNCTION batch.cleanup_missing_resource_tag_parent() IS '仅在某租户、类型和编码对应的最后一条资源记录被删除或重命名后，才移除对应 resource_tag。';

CREATE OR REPLACE FUNCTION batch.current_tenant_configuration_revision(p_tenant_id text)
 RETURNS bigint
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'batch', 'pg_temp'
AS $function$
DECLARE
    current_revision BIGINT;
BEGIN
    IF p_tenant_id IS NULL OR btrim(p_tenant_id) = '' THEN
        RAISE EXCEPTION 'tenant id is required';
    END IF;

    INSERT INTO batch.tenant_configuration_revision (tenant_id)
    VALUES (p_tenant_id)
    ON CONFLICT (tenant_id) DO NOTHING;

    SELECT revision
    INTO current_revision
    FROM batch.tenant_configuration_revision
    WHERE tenant_id = p_tenant_id;

    RETURN current_revision;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.guard_calendar_dependency_acyclic()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
DECLARE
    excluded_dependency_id BIGINT;
    cycle_detected         BOOLEAN;
BEGIN
    IF NOT NEW.enabled THEN
        RETURN NEW;
    END IF;

    PERFORM pg_advisory_xact_lock(
        hashtextextended('batch.calendar_dependency:' || NEW.tenant_id, 0));

    IF TG_OP = 'UPDATE' THEN
        excluded_dependency_id := OLD.id;
    ELSE
        excluded_dependency_id := NEW.id;
    END IF;

    WITH RECURSIVE reachable(calendar_code, path) AS (
        SELECT NEW.downstream_code,
               ARRAY[NEW.downstream_code]::VARCHAR[]
        UNION ALL
        SELECT dependency.downstream_code,
               reachable.path || dependency.downstream_code
        FROM reachable
        JOIN batch.calendar_dependency dependency
          ON dependency.tenant_id = NEW.tenant_id
         AND dependency.upstream_code = reachable.calendar_code
         AND dependency.enabled
         AND dependency.id <> excluded_dependency_id
        WHERE NOT dependency.downstream_code = ANY(reachable.path)
    )
    SELECT EXISTS (
        SELECT 1
        FROM reachable
        WHERE calendar_code = NEW.upstream_code
    )
    INTO cycle_detected;

    IF cycle_detected THEN
        RAISE EXCEPTION 'enabled calendar dependency graph contains a cycle'
            USING ERRCODE = '23514',
                  CONSTRAINT = 'ck_calendar_dependency_acyclic',
                  SCHEMA = 'batch',
                  TABLE = 'calendar_dependency';
    END IF;

    RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.guard_calendar_dependency_acyclic() IS '按租户串行化启用的日历依赖写入，并拒绝形成依赖环';

CREATE OR REPLACE FUNCTION batch.guard_job_dependency_acyclic()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
DECLARE
    excluded_downstream VARCHAR(128);
    excluded_upstream   VARCHAR(128);
    cycle_detected      BOOLEAN;
BEGIN
    PERFORM pg_advisory_xact_lock(
        hashtextextended('batch.job_dependency:' || NEW.tenant_id, 0));

    IF TG_OP = 'UPDATE' THEN
        excluded_downstream := OLD.downstream_job_code;
        excluded_upstream := OLD.upstream_job_code;
    END IF;

    WITH RECURSIVE reachable(job_code, path) AS (
        SELECT NEW.upstream_job_code,
               ARRAY[NEW.upstream_job_code]::VARCHAR[]
        UNION ALL
        SELECT dependency.upstream_job_code,
               reachable.path || dependency.upstream_job_code
        FROM reachable
        JOIN batch.job_dependency dependency
          ON dependency.tenant_id = NEW.tenant_id
         AND dependency.downstream_job_code = reachable.job_code
        WHERE (excluded_downstream IS NULL
               OR dependency.downstream_job_code <> excluded_downstream
               OR dependency.upstream_job_code <> excluded_upstream)
          AND NOT dependency.upstream_job_code = ANY(reachable.path)
    )
    SELECT EXISTS (
        SELECT 1
        FROM reachable
        WHERE job_code = NEW.downstream_job_code
    )
    INTO cycle_detected;

    IF cycle_detected THEN
        RAISE EXCEPTION 'job dependency graph contains a cycle'
            USING ERRCODE = '23514',
                  CONSTRAINT = 'ck_job_dependency_acyclic',
                  SCHEMA = 'batch',
                  TABLE = 'job_dependency';
    END IF;

    RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.guard_job_dependency_acyclic() IS '按租户串行化依赖图写入，并拒绝会形成环的边，包括直接 SQL 和旧式同步写入。';

CREATE OR REPLACE FUNCTION batch.guard_trigger_request_batch_day_admission()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
DECLARE
    target_calendar_code VARCHAR(128);
    current_day_status VARCHAR(32);
    parent_workflow_biz_date DATE;
    parent_workflow_admitted BOOLEAN := false;
BEGIN
    IF NEW.biz_date IS NULL THEN
        RAISE EXCEPTION 'trigger request requires an explicit business date'
            USING ERRCODE = '23514';
    END IF;

    IF NEW.parent_workflow_run_id IS NOT NULL THEN
        SELECT workflow.calendar_code,
               run.biz_date
          INTO target_calendar_code, parent_workflow_biz_date
          FROM batch.workflow_run run
          JOIN batch.workflow_definition workflow
            ON workflow.tenant_id = run.tenant_id
           AND workflow.id = run.workflow_definition_id
         WHERE run.tenant_id = NEW.tenant_id
           AND run.id = NEW.parent_workflow_run_id;

        IF parent_workflow_biz_date IS DISTINCT FROM NEW.biz_date THEN
            RAISE EXCEPTION 'child trigger request business date % does not match parent WorkflowRun business date %',
                NEW.biz_date, parent_workflow_biz_date
                USING ERRCODE = '23514';
        END IF;
    ELSIF NEW.workflow_definition_id IS NOT NULL THEN
        SELECT workflow.calendar_code
          INTO target_calendar_code
          FROM batch.workflow_definition workflow
         WHERE workflow.tenant_id = NEW.tenant_id
           AND workflow.id = NEW.workflow_definition_id;
    END IF;

    IF target_calendar_code IS NULL
       AND NEW.parent_workflow_run_id IS NULL
       AND NEW.workflow_definition_id IS NULL
       AND NEW.job_code IS NOT NULL
       AND NEW.trigger_type = 'CATCH_UP'
       AND NEW.request_status = 'REJECTED' THEN
        RETURN NEW;
    END IF;

    IF target_calendar_code IS NULL THEN
        RAISE EXCEPTION 'trigger request requires a valid Workflow identity to establish batch-day identity (tenant_id=%, workflow_definition_id=%, parent_workflow_run_id=%)',
            NEW.tenant_id, NEW.workflow_definition_id, NEW.parent_workflow_run_id
            USING ERRCODE = '23514';
    END IF;

    PERFORM batch.acquire_batch_day_settlement_fence_shared(
        NEW.tenant_id, target_calendar_code, NEW.biz_date);

    IF NEW.parent_workflow_run_id IS NOT NULL THEN
        SELECT run.run_status IN ('CREATED', 'RUNNING', 'PAUSED')
          INTO parent_workflow_admitted
          FROM batch.workflow_run run
         WHERE run.tenant_id = NEW.tenant_id
           AND run.id = NEW.parent_workflow_run_id
         FOR UPDATE;

        IF NOT FOUND THEN
            RAISE EXCEPTION 'parent WorkflowRun % no longer exists for tenant %',
                NEW.parent_workflow_run_id, NEW.tenant_id
                USING ERRCODE = '23514';
        END IF;

    END IF;

    SELECT day.day_status
      INTO current_day_status
      FROM batch.batch_day_instance day
     WHERE day.tenant_id = NEW.tenant_id
       AND day.calendar_code = target_calendar_code
       AND day.biz_date = NEW.biz_date;

    IF current_day_status IN ('SETTLED', 'FAILED', 'SKIPPED', 'MANUAL_RELEASED')
       AND ((NEW.parent_workflow_run_id IS NOT NULL AND NOT parent_workflow_admitted)
            OR (NEW.parent_workflow_run_id IS NULL
                AND NEW.trigger_type NOT IN ('CATCH_UP', 'RERUN'))) THEN
        RAISE EXCEPTION 'batch day %/%/% is closed; a top-level CATCH_UP/RERUN or active parent WorkflowRun is required',
            NEW.tenant_id, target_calendar_code, NEW.biz_date
            USING ERRCODE = 'BDA01';
    END IF;

    IF NEW.parent_workflow_run_id IS NOT NULL AND NOT parent_workflow_admitted THEN
        RAISE EXCEPTION 'parent WorkflowRun % is terminal; child Job admission requires an active parent',
            NEW.parent_workflow_run_id
            USING ERRCODE = 'BDA02';
    END IF;

    RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.guard_trigger_request_batch_day_admission() IS '使用批次日结算围栏的共享读者版本保护 Workflow 触发准入；父 WorkflowRun 终结后必须拒绝子 Job 请求，顶层运行在已关闭业务日仅允许通过 CATCH_UP 或 RERUN 准入。';

CREATE OR REPLACE FUNCTION batch.lock_resource_tag_identity(p_tenant_id text, p_resource_type text, p_resource_code text)
 RETURNS bigint
 LANGUAGE plpgsql
 SET search_path TO 'pg_catalog', 'batch', 'pg_temp'
AS $function$
DECLARE
    lock_key BIGINT;
BEGIN
    IF p_tenant_id IS NULL OR p_resource_type IS NULL OR p_resource_code IS NULL THEN
        RAISE EXCEPTION 'resource tag identity must be complete'
            USING ERRCODE = '22023';
    END IF;

    lock_key := batch.resource_tag_identity_lock_key(
        p_tenant_id, p_resource_type, p_resource_code);
    PERFORM pg_catalog.pg_advisory_xact_lock(lock_key);
    RETURN lock_key;
END;
$function$;
COMMENT ON FUNCTION batch.lock_resource_tag_identity(p_tenant_id text, p_resource_type text, p_resource_code text) IS '将多态 resource_tag 写入与父资源身份生命周期变更串行化。';

CREATE OR REPLACE FUNCTION batch.lock_resource_tag_parent_identity()
 RETURNS trigger
 LANGUAGE plpgsql
 SET search_path TO 'pg_catalog', 'batch', 'pg_temp'
AS $function$
DECLARE
    old_tenant_id TEXT;
    new_tenant_id TEXT;
    old_resource_code TEXT;
    new_resource_code TEXT;
    old_lock_key BIGINT;
    new_lock_key BIGINT;
BEGIN
    IF TG_OP <> 'INSERT' THEN
        old_tenant_id := to_jsonb(OLD) ->> 'tenant_id';
        old_resource_code := to_jsonb(OLD) ->> TG_ARGV[1];
    END IF;
    IF TG_OP <> 'DELETE' THEN
        new_tenant_id := to_jsonb(NEW) ->> 'tenant_id';
        new_resource_code := to_jsonb(NEW) ->> TG_ARGV[1];
    END IF;

    IF TG_OP = 'UPDATE' THEN
        IF (old_tenant_id, old_resource_code)
           IS NOT DISTINCT FROM (new_tenant_id, new_resource_code) THEN
            RETURN NEW;
        END IF;
        old_lock_key := batch.resource_tag_identity_lock_key(
            old_tenant_id, TG_ARGV[0], old_resource_code);
        new_lock_key := batch.resource_tag_identity_lock_key(
            new_tenant_id, TG_ARGV[0], new_resource_code);
        PERFORM pg_catalog.pg_advisory_xact_lock(LEAST(old_lock_key, new_lock_key));
        IF old_lock_key <> new_lock_key THEN
            PERFORM pg_catalog.pg_advisory_xact_lock(GREATEST(old_lock_key, new_lock_key));
        END IF;
        RETURN NEW;
    END IF;

    IF TG_OP = 'DELETE' THEN
        PERFORM batch.lock_resource_tag_identity(
            old_tenant_id, TG_ARGV[0], old_resource_code);
        RETURN OLD;
    END IF;

    PERFORM batch.lock_resource_tag_identity(
        new_tenant_id, TG_ARGV[0], new_resource_code);
    RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.lock_tenant_configuration_revision(p_tenant_id text)
 RETURNS bigint
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'batch', 'pg_temp'
AS $function$
DECLARE
    current_revision BIGINT;
BEGIN
    IF p_tenant_id IS NULL OR btrim(p_tenant_id) = '' THEN
        RAISE EXCEPTION 'tenant id is required';
    END IF;

    INSERT INTO batch.tenant_configuration_revision (tenant_id)
    VALUES (p_tenant_id)
    ON CONFLICT (tenant_id) DO NOTHING;

    SELECT revision
    INTO current_revision
    FROM batch.tenant_configuration_revision
    WHERE tenant_id = p_tenant_id
    FOR UPDATE;

    RETURN current_revision;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.lock_workflow_active_run_limit(p_tenant_id character varying, p_definition_id bigint)
 RETURNS integer
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'pg_catalog', 'batch'
AS $function$
DECLARE
    v_limit INTEGER;
BEGIN
    SELECT d.max_active_runs_per_biz_date
      INTO v_limit
      FROM batch.workflow_definition d
     WHERE d.tenant_id = p_tenant_id
       AND d.id = p_definition_id
       FOR SHARE;
    RETURN v_limit;
END;
$function$;
COMMENT ON FUNCTION batch.lock_workflow_active_run_limit(p_tenant_id character varying, p_definition_id bigint) IS '按 (tenant_id, definition_id) 对 workflow_definition 加 FOR SHARE 行锁并返回 max_active_runs_per_biz_date；用于 Orchestrator 占槽与 Console 降额串行化。';

CREATE OR REPLACE FUNCTION batch.protect_job_instance_workflow_node_reference()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
BEGIN
    IF TG_OP = 'DELETE'
       OR OLD.id IS DISTINCT FROM NEW.id
       OR OLD.tenant_id IS DISTINCT FROM NEW.tenant_id
       OR OLD.biz_date IS DISTINCT FROM NEW.biz_date THEN
        IF EXISTS (
            SELECT 1
              FROM batch.workflow_node_run node_run
             WHERE node_run.job_instance_id = OLD.id
        ) THEN
            RAISE EXCEPTION 'job_instance (%) is still referenced by a hot workflow_node_run', OLD.id
                USING ERRCODE = '23503',
                      CONSTRAINT = 'fk_workflow_node_run_job_instance_reference';
        END IF;
    END IF;

    IF TG_OP <> 'DELETE'
       AND (OLD.id IS DISTINCT FROM NEW.id
            OR OLD.tenant_id IS DISTINCT FROM NEW.tenant_id
            OR OLD.biz_date IS DISTINCT FROM NEW.biz_date)
       AND EXISTS (
            SELECT 1
              FROM batch.workflow_run workflow_run
             WHERE workflow_run.related_job_instance_id = OLD.id
               AND workflow_run.tenant_id = OLD.tenant_id
        ) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23503',
            CONSTRAINT = 'fk_workflow_run_related_job_instance_reference',
            MESSAGE = 'job_instance identity cannot change while referenced by workflow_run history';
    END IF;

    IF TG_OP <> 'DELETE'
       AND (OLD.id IS DISTINCT FROM NEW.id
            OR OLD.tenant_id IS DISTINCT FROM NEW.tenant_id
            OR OLD.biz_date IS DISTINCT FROM NEW.biz_date)
       AND EXISTS (
            SELECT 1
              FROM batch.trigger_request trigger_request
             WHERE trigger_request.related_job_instance_id = OLD.id
               AND trigger_request.tenant_id = OLD.tenant_id
        ) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23503',
            CONSTRAINT = 'fk_trigger_request_related_job_instance_reference',
            MESSAGE = 'job_instance identity cannot change while referenced by trigger_request history';
    END IF;

    IF TG_OP <> 'DELETE'
       AND (OLD.id IS DISTINCT FROM NEW.id
            OR OLD.tenant_id IS DISTINCT FROM NEW.tenant_id
            OR OLD.biz_date IS DISTINCT FROM NEW.biz_date)
       AND EXISTS (
            SELECT 1
              FROM batch.data_quality_check dq_check
             WHERE dq_check.job_instance_id = OLD.id
               AND dq_check.tenant_id = OLD.tenant_id
        ) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23503',
            CONSTRAINT = 'fk_dq_check_job_instance_reference',
            MESSAGE = 'job_instance identity cannot change while referenced by data_quality_check history';
    END IF;

    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.protect_job_instance_workflow_node_reference() IS '保护活跃 WorkflowNodeRun 引用以及 WorkflowRun、TriggerRequest 和 DQ 的弱 lineage 身份，同时允许删除历史弱关联。';

CREATE OR REPLACE FUNCTION batch.protect_workflow_run_trigger_request_reference()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
BEGIN
    IF (OLD.id IS DISTINCT FROM NEW.id
        OR OLD.tenant_id IS DISTINCT FROM NEW.tenant_id
        OR OLD.biz_date IS DISTINCT FROM NEW.biz_date)
       AND EXISTS (
            SELECT 1
              FROM batch.trigger_request trigger_request
             WHERE trigger_request.parent_workflow_run_id = OLD.id
               AND trigger_request.tenant_id = OLD.tenant_id
        ) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23503',
            CONSTRAINT = 'fk_trigger_request_parent_workflow_run_reference',
            MESSAGE = 'WorkflowRun identity cannot change while referenced by TriggerRequest history';
    END IF;
    RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.protect_workflow_run_trigger_request_reference() IS '当 WorkflowRun 作为 TriggerRequest 历史记录保留时，禁止变更其键、租户或业务日期，同时允许归档删除。';

CREATE OR REPLACE FUNCTION batch.record_config_cache_invalidation()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'pg_catalog', 'batch'
AS $function$
DECLARE
    old_tenant TEXT;
    new_tenant TEXT;
    old_code TEXT;
    new_code TEXT;
BEGIN
    IF TG_OP <> 'INSERT' THEN
        old_tenant := to_jsonb(OLD) ->> 'tenant_id';
        old_code := CASE WHEN TG_ARGV[1] = '' THEN 'enabled-first' ELSE to_jsonb(OLD) ->> TG_ARGV[1] END;
        INSERT INTO batch.config_cache_invalidation_outbox (tenant_id, config_type, config_code)
        VALUES (old_tenant, TG_ARGV[0], old_code);
    END IF;
    IF TG_OP <> 'DELETE' THEN
        new_tenant := to_jsonb(NEW) ->> 'tenant_id';
        new_code := CASE WHEN TG_ARGV[1] = '' THEN 'enabled-first' ELSE to_jsonb(NEW) ->> TG_ARGV[1] END;
        IF TG_OP = 'INSERT' OR (new_tenant, new_code) IS DISTINCT FROM (old_tenant, old_code) THEN
            INSERT INTO batch.config_cache_invalidation_outbox (tenant_id, config_type, config_code)
            VALUES (new_tenant, TG_ARGV[0], new_code);
        END IF;
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.record_scheduled_occurrence_supersession()
 RETURNS trigger
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'batch', 'pg_temp'
AS $function$
BEGIN
    IF OLD.occurrence_status IS DISTINCT FROM NEW.occurrence_status
       AND (OLD.occurrence_status = 'SUPERSEDED' OR NEW.occurrence_status = 'SUPERSEDED') THEN
        INSERT INTO batch.scheduled_occurrence_supersession_history (
            tenant_id,
            workflow_definition_id,
            scheduled_fire_time,
            from_status,
            to_status,
            schedule_version,
            calendar_code,
            biz_date,
            request_id
        ) VALUES (
            NEW.tenant_id,
            NEW.workflow_definition_id,
            NEW.scheduled_fire_time,
            OLD.occurrence_status,
            NEW.occurrence_status,
            NEW.schedule_version,
            NEW.calendar_code,
            NEW.biz_date,
            NEW.request_id
        );
    END IF;
    RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.reject_trigger_request_parent_workflow_relink()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
BEGIN
    IF (OLD.parent_workflow_run_id IS DISTINCT FROM NEW.parent_workflow_run_id
        OR OLD.parent_node_code IS DISTINCT FROM NEW.parent_node_code) THEN
        RAISE EXCEPTION USING
            ERRCODE = '23514',
            CONSTRAINT = 'ck_trigger_request_parent_workflow_run_immutable',
            MESSAGE = 'TriggerRequest parent WorkflowRun identity is immutable after creation';
    END IF;
    RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.reject_trigger_request_parent_workflow_relink() IS '创建后保持 TriggerRequest 的父 WorkflowRun/节点快照不可变；初次关联由 V286 批次日准入触发器保护。';

CREATE OR REPLACE FUNCTION batch.resource_tag_identity_lock_key(p_tenant_id text, p_resource_type text, p_resource_code text)
 RETURNS bigint
 LANGUAGE sql
 IMMUTABLE PARALLEL SAFE
AS $function$
    SELECT pg_catalog.hashtextextended(
        p_tenant_id || chr(31) || p_resource_type || chr(31) || p_resource_code,
        0
    )
$function$;

CREATE OR REPLACE FUNCTION batch.sync_legacy_job_dependency()
 RETURNS trigger
 LANGUAGE plpgsql
AS $function$
BEGIN
    DELETE FROM batch.job_dependency
    WHERE tenant_id = NEW.tenant_id
      AND downstream_job_code = NEW.job_code;

    IF nullif(btrim(NEW.depends_on_job_code), '') IS NOT NULL THEN
        INSERT INTO batch.job_dependency (
            tenant_id, downstream_job_code, upstream_job_code, dependency_order, readiness_mode
        ) VALUES (
            NEW.tenant_id, NEW.job_code, btrim(NEW.depends_on_job_code), 0, 'EFFECTIVE_RESULT'
        );
    END IF;
    RETURN NEW;
END;
$function$;

CREATE OR REPLACE FUNCTION batch.validate_resource_tag_target()
 RETURNS trigger
 LANGUAGE plpgsql
 SET search_path TO 'pg_catalog', 'batch', 'pg_temp'
AS $function$
DECLARE
    old_lock_key BIGINT;
    new_lock_key BIGINT;
BEGIN
    new_lock_key := batch.resource_tag_identity_lock_key(
        NEW.tenant_id, NEW.resource_type, NEW.resource_code);

    IF TG_OP = 'UPDATE'
       AND (OLD.tenant_id, OLD.resource_type, OLD.resource_code)
           IS DISTINCT FROM (NEW.tenant_id, NEW.resource_type, NEW.resource_code) THEN
        old_lock_key := batch.resource_tag_identity_lock_key(
            OLD.tenant_id, OLD.resource_type, OLD.resource_code);
        PERFORM pg_catalog.pg_advisory_xact_lock(LEAST(old_lock_key, new_lock_key));
        IF old_lock_key <> new_lock_key THEN
            PERFORM pg_catalog.pg_advisory_xact_lock(GREATEST(old_lock_key, new_lock_key));
        END IF;
    ELSE
        PERFORM pg_catalog.pg_advisory_xact_lock(new_lock_key);
    END IF;

    CASE NEW.resource_type
        WHEN 'JOB' THEN
            PERFORM 1 FROM batch.job_definition
             WHERE tenant_id = NEW.tenant_id AND job_code = NEW.resource_code
             LIMIT 1;
        WHEN 'WORKFLOW' THEN
            PERFORM 1 FROM batch.workflow_definition
             WHERE tenant_id = NEW.tenant_id AND workflow_code = NEW.resource_code
             LIMIT 1;
        WHEN 'FILE_CHANNEL' THEN
            PERFORM 1 FROM batch.file_channel_config
             WHERE tenant_id = NEW.tenant_id AND channel_code = NEW.resource_code
             LIMIT 1;
        WHEN 'FILE_TEMPLATE' THEN
            PERFORM 1 FROM batch.file_template_config
             WHERE tenant_id = NEW.tenant_id AND template_code = NEW.resource_code
             LIMIT 1;
        ELSE
            RAISE EXCEPTION 'unsupported resource tag type: %', NEW.resource_type
                USING ERRCODE = '23514', CONSTRAINT = 'ck_resource_tag_type';
    END CASE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'resource tag target does not exist for tenant/type/code'
            USING ERRCODE = '23503',
                  CONSTRAINT = 'fk_resource_tag_target',
                  SCHEMA = 'batch',
                  TABLE = 'resource_tag';
    END IF;
    RETURN NEW;
END;
$function$;
COMMENT ON FUNCTION batch.validate_resource_tag_target() IS '拒绝无法按租户、类型和编码解析到受支持资源的 resource_tag 记录。';

-- ── 2. 触发器 ───────────────────────────────────────────────────

CREATE TRIGGER trg_batch_window_cache_invalidation AFTER INSERT OR DELETE OR UPDATE ON batch.batch_window FOR EACH ROW EXECUTE FUNCTION batch.record_config_cache_invalidation('batch-window', 'window_code');
CREATE TRIGGER trg_batch_window_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.batch_window FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER trg_business_calendar_cache_invalidation AFTER INSERT OR DELETE OR UPDATE ON batch.business_calendar FOR EACH ROW EXECUTE FUNCTION batch.record_config_cache_invalidation('business-calendar', 'calendar_code');
CREATE TRIGGER trg_business_calendar_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.business_calendar FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER trg_guard_calendar_dependency_acyclic BEFORE INSERT OR UPDATE OF tenant_id, upstream_code, downstream_code, enabled ON batch.calendar_dependency FOR EACH ROW EXECUTE FUNCTION batch.guard_calendar_dependency_acyclic();
CREATE TRIGGER trg_calendar_holiday_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.calendar_holiday FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER trg_dq_check_job_instance_reference BEFORE INSERT OR UPDATE OF tenant_id, job_instance_id ON batch.data_quality_check FOR EACH ROW EXECUTE FUNCTION batch.check_data_quality_check_job_instance_reference();
CREATE TRIGGER file_channel_resource_tag_cleanup AFTER DELETE OR UPDATE OF tenant_id, channel_code ON batch.file_channel_config FOR EACH ROW EXECUTE FUNCTION batch.cleanup_missing_resource_tag_parent('FILE_CHANNEL', 'channel_code', 'file_channel_config');
CREATE TRIGGER file_channel_resource_tag_lock BEFORE INSERT OR DELETE OR UPDATE OF tenant_id, channel_code ON batch.file_channel_config FOR EACH ROW EXECUTE FUNCTION batch.lock_resource_tag_parent_identity('FILE_CHANNEL', 'channel_code');
CREATE TRIGGER trg_file_channel_config_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.file_channel_config FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER file_template_resource_tag_cleanup AFTER DELETE OR UPDATE OF tenant_id, template_code ON batch.file_template_config FOR EACH ROW EXECUTE FUNCTION batch.cleanup_missing_resource_tag_parent('FILE_TEMPLATE', 'template_code', 'file_template_config');
CREATE TRIGGER file_template_resource_tag_lock BEFORE INSERT OR DELETE OR UPDATE OF tenant_id, template_code ON batch.file_template_config FOR EACH ROW EXECUTE FUNCTION batch.lock_resource_tag_parent_identity('FILE_TEMPLATE', 'template_code');
CREATE TRIGGER trg_file_template_config_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.file_template_config FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER job_definition_resource_tag_cleanup AFTER DELETE OR UPDATE OF tenant_id, job_code ON batch.job_definition FOR EACH ROW EXECUTE FUNCTION batch.cleanup_missing_resource_tag_parent('JOB', 'job_code', 'job_definition');
CREATE TRIGGER job_definition_resource_tag_lock BEFORE INSERT OR DELETE OR UPDATE OF tenant_id, job_code ON batch.job_definition FOR EACH ROW EXECUTE FUNCTION batch.lock_resource_tag_parent_identity('JOB', 'job_code');
CREATE TRIGGER trg_job_definition_cache_invalidation AFTER INSERT OR DELETE OR UPDATE ON batch.job_definition FOR EACH ROW EXECUTE FUNCTION batch.record_config_cache_invalidation('job-definition', 'job_code');
CREATE TRIGGER trg_job_definition_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.job_definition FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER trg_sync_legacy_job_dependency AFTER INSERT OR UPDATE OF depends_on_job_code ON batch.job_definition FOR EACH ROW EXECUTE FUNCTION batch.sync_legacy_job_dependency();
CREATE TRIGGER trg_guard_job_dependency_acyclic BEFORE INSERT OR UPDATE OF tenant_id, downstream_job_code, upstream_job_code ON batch.job_dependency FOR EACH ROW EXECUTE FUNCTION batch.guard_job_dependency_acyclic();
CREATE TRIGGER trg_job_instance_workflow_node_reference_guard BEFORE DELETE OR UPDATE OF tenant_id, id, biz_date ON batch.job_instance FOR EACH ROW EXECUTE FUNCTION batch.protect_job_instance_workflow_node_reference();
CREATE TRIGGER trg_job_monitoring_policy_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.job_monitoring_policy FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER trg_resource_queue_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.resource_queue FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER resource_tag_validate_target BEFORE INSERT OR UPDATE OF tenant_id, resource_type, resource_code ON batch.resource_tag FOR EACH ROW EXECUTE FUNCTION batch.validate_resource_tag_target();
CREATE TRIGGER trg_scheduled_occurrence_supersession_history AFTER UPDATE OF occurrence_status ON batch.scheduled_occurrence FOR EACH ROW EXECUTE FUNCTION batch.record_scheduled_occurrence_supersession();
CREATE TRIGGER trg_tenant_quota_policy_cache_invalidation AFTER INSERT OR DELETE OR UPDATE ON batch.tenant_quota_policy FOR EACH ROW EXECUTE FUNCTION batch.record_config_cache_invalidation('tenant-quota-policy', '');
CREATE TRIGGER trg_trigger_request_batch_day_admission BEFORE INSERT ON batch.trigger_request FOR EACH ROW EXECUTE FUNCTION batch.guard_trigger_request_batch_day_admission();
CREATE TRIGGER trg_trigger_request_job_instance_reference BEFORE INSERT OR UPDATE OF tenant_id, related_job_instance_id ON batch.trigger_request FOR EACH ROW EXECUTE FUNCTION batch.check_trigger_request_job_instance_reference();
CREATE TRIGGER trg_trigger_request_parent_workflow_immutable BEFORE UPDATE OF parent_workflow_run_id, parent_node_code ON batch.trigger_request FOR EACH ROW EXECUTE FUNCTION batch.reject_trigger_request_parent_workflow_relink();
CREATE TRIGGER trg_workflow_definition_cache_invalidation AFTER INSERT OR DELETE OR UPDATE ON batch.workflow_definition FOR EACH ROW EXECUTE FUNCTION batch.record_config_cache_invalidation('workflow-definition', 'workflow_code');
CREATE TRIGGER trg_workflow_definition_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.workflow_definition FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER workflow_definition_resource_tag_cleanup AFTER DELETE OR UPDATE OF tenant_id, workflow_code ON batch.workflow_definition FOR EACH ROW EXECUTE FUNCTION batch.cleanup_missing_resource_tag_parent('WORKFLOW', 'workflow_code', 'workflow_definition');
CREATE TRIGGER workflow_definition_resource_tag_lock BEFORE INSERT OR DELETE OR UPDATE OF tenant_id, workflow_code ON batch.workflow_definition FOR EACH ROW EXECUTE FUNCTION batch.lock_resource_tag_parent_identity('WORKFLOW', 'workflow_code');
CREATE TRIGGER trg_workflow_edge_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.workflow_edge FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER trg_workflow_node_tenant_config_revision AFTER INSERT OR DELETE OR UPDATE ON batch.workflow_node FOR EACH ROW EXECUTE FUNCTION batch.bump_tenant_configuration_revision();
CREATE TRIGGER trg_workflow_node_run_job_instance_tenant_check BEFORE INSERT OR UPDATE OF workflow_run_id, job_instance_id ON batch.workflow_node_run FOR EACH ROW EXECUTE FUNCTION batch.check_workflow_node_run_job_instance_tenant();
CREATE TRIGGER trg_workflow_run_tenant_check BEFORE INSERT OR UPDATE OF related_job_instance_id, tenant_id ON batch.workflow_run FOR EACH ROW EXECUTE FUNCTION batch.check_workflow_run_tenant_consistency();
CREATE TRIGGER trg_workflow_run_trigger_request_reference_guard BEFORE UPDATE OF id, tenant_id, biz_date ON batch.workflow_run FOR EACH ROW EXECUTE FUNCTION batch.protect_workflow_run_trigger_request_reference();

-- ── 3. 行级安全（RLS）启用与策略 ────────────────────────────────

ALTER TABLE archive.console_operation_audit_archive ENABLE ROW LEVEL SECURITY;
ALTER TABLE archive.console_operation_audit_archive FORCE ROW LEVEL SECURITY;
CREATE POLICY console_operation_audit_cold_tenant_isolation ON archive.console_operation_audit_archive AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE archive.console_push_job_delivery_archive ENABLE ROW LEVEL SECURITY;
ALTER TABLE archive.console_push_job_delivery_archive FORCE ROW LEVEL SECURITY;
CREATE POLICY console_push_job_delivery_cold_tenant_isolation ON archive.console_push_job_delivery_archive AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE archive.notification_delivery_log_archive ENABLE ROW LEVEL SECURITY;
ALTER TABLE archive.notification_delivery_log_archive FORCE ROW LEVEL SECURITY;
CREATE POLICY notification_delivery_log_cold_tenant_isolation ON archive.notification_delivery_log_archive AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE archive.webhook_delivery_log_archive ENABLE ROW LEVEL SECURITY;
ALTER TABLE archive.webhook_delivery_log_archive FORCE ROW LEVEL SECURITY;
CREATE POLICY webhook_delivery_log_cold_tenant_isolation ON archive.webhook_delivery_log_archive AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE archive.workflow_terminal_notification_receipt_archive ENABLE ROW LEVEL SECURITY;
ALTER TABLE archive.workflow_terminal_notification_receipt_archive FORCE ROW LEVEL SECURITY;
CREATE POLICY workflow_terminal_notification_receipt_cold_tenant_isolation ON archive.workflow_terminal_notification_receipt_archive AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.alert_notification_receipt ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.alert_notification_receipt FORCE ROW LEVEL SECURITY;
CREATE POLICY alert_notification_receipt_tenant_isolation ON batch.alert_notification_receipt AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.batch_day_catchup_control ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.batch_day_catchup_control FORCE ROW LEVEL SECURITY;
CREATE POLICY batch_day_catchup_control_tenant_isolation ON batch.batch_day_catchup_control AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.batch_day_catchup_control_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.batch_day_catchup_control_event FORCE ROW LEVEL SECURITY;
CREATE POLICY batch_day_catchup_control_event_tenant_isolation ON batch.batch_day_catchup_control_event AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.batch_day_catchup_operation ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.batch_day_catchup_operation FORCE ROW LEVEL SECURITY;
CREATE POLICY batch_day_catchup_operation_tenant_isolation ON batch.batch_day_catchup_operation AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.batch_day_open_cursor ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.batch_day_open_cursor FORCE ROW LEVEL SECURITY;
CREATE POLICY batch_day_open_cursor_tenant_isolation ON batch.batch_day_open_cursor AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.calendar_dependency_wait ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.calendar_dependency_wait FORCE ROW LEVEL SECURITY;
CREATE POLICY calendar_dependency_wait_tenant_isolation ON batch.calendar_dependency_wait AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.config_batch_operation ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.config_batch_operation FORCE ROW LEVEL SECURITY;
CREATE POLICY config_batch_operation_tenant_isolation ON batch.config_batch_operation AS PERMISSIVE FOR ALL TO PUBLIC USING (((audit_tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((audit_tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.config_batch_target_receipt ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.config_batch_target_receipt FORCE ROW LEVEL SECURITY;
CREATE POLICY config_batch_receipt_tenant_isolation ON batch.config_batch_target_receipt AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.config_cache_invalidation_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.config_cache_invalidation_outbox FORCE ROW LEVEL SECURITY;
CREATE POLICY config_cache_invalidation_platform ON batch.config_cache_invalidation_outbox AS PERMISSIVE FOR ALL TO CURRENT_USER USING (true) WITH CHECK (true);

ALTER TABLE batch.config_sync_target_receipt ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.config_sync_target_receipt FORCE ROW LEVEL SECURITY;
CREATE POLICY config_sync_receipt_tenant_isolation ON batch.config_sync_target_receipt AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_ai_attachment ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_attachment FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_attachment_tenant_isolation ON batch.console_ai_attachment AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_ai_conversation ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_conversation FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_conversation_tenant_isolation ON batch.console_ai_conversation AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_ai_conversation_share ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_conversation_share FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_conversation_share_tenant_isolation ON batch.console_ai_conversation_share AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_ai_diagnosis_feedback ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_diagnosis_feedback FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_diagnosis_feedback_tenant_isolation ON batch.console_ai_diagnosis_feedback AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_ai_monthly_usage ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_monthly_usage FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_monthly_usage_tenant_isolation ON batch.console_ai_monthly_usage AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_ai_object_cleanup ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_object_cleanup FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_object_cleanup_tenant_isolation ON batch.console_ai_object_cleanup AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_ai_turn ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_ai_turn FORCE ROW LEVEL SECURITY;
CREATE POLICY console_ai_turn_tenant_isolation ON batch.console_ai_turn AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_push_job_delivery ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_push_job_delivery FORCE ROW LEVEL SECURITY;
CREATE POLICY console_push_job_delivery_tenant_isolation ON batch.console_push_job_delivery AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.console_usage_daily ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.console_usage_daily FORCE ROW LEVEL SECURITY;
CREATE POLICY console_usage_daily_tenant_isolation ON batch.console_usage_daily AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.expected_work_occurrence ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.expected_work_occurrence FORCE ROW LEVEL SECURITY;
CREATE POLICY expected_work_tenant_isolation ON batch.expected_work_occurrence AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.external_event_delivery ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.external_event_delivery FORCE ROW LEVEL SECURITY;
CREATE POLICY external_event_delivery_tenant_isolation ON batch.external_event_delivery AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.external_event_delivery_alias ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.external_event_delivery_alias FORCE ROW LEVEL SECURITY;
CREATE POLICY external_event_delivery_alias_tenant_isolation ON batch.external_event_delivery_alias AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.external_event_expectation_definition ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.external_event_expectation_definition FORCE ROW LEVEL SECURITY;
CREATE POLICY external_event_expectation_tenant_isolation ON batch.external_event_expectation_definition AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.file_group_expectation_definition ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.file_group_expectation_definition FORCE ROW LEVEL SECURITY;
CREATE POLICY file_group_expectation_tenant_isolation ON batch.file_group_expectation_definition AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.import_ingress_ownership ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.import_ingress_ownership FORCE ROW LEVEL SECURITY;
CREATE POLICY import_ingress_ownership_owner ON batch.import_ingress_ownership AS PERMISSIVE FOR ALL TO CURRENT_USER USING (true) WITH CHECK (true);

ALTER TABLE batch.import_ingress_ownership_binding ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.import_ingress_ownership_binding FORCE ROW LEVEL SECURITY;
CREATE POLICY import_ingress_ownership_binding_owner ON batch.import_ingress_ownership_binding AS PERMISSIVE FOR ALL TO CURRENT_USER USING (true) WITH CHECK (true);

ALTER TABLE batch.import_ingress_scan_object ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.import_ingress_scan_object FORCE ROW LEVEL SECURITY;
CREATE POLICY import_ingress_scan_object_owner ON batch.import_ingress_scan_object AS PERMISSIVE FOR ALL TO CURRENT_USER USING (true) WITH CHECK (true);

ALTER TABLE batch.import_ingress_scan_state ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.import_ingress_scan_state FORCE ROW LEVEL SECURITY;
CREATE POLICY import_ingress_scan_state_owner ON batch.import_ingress_scan_state AS PERMISSIVE FOR ALL TO CURRENT_USER USING (true) WITH CHECK (true);

ALTER TABLE batch.import_ingress_scan_storage_lease ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.import_ingress_scan_storage_lease FORCE ROW LEVEL SECURITY;
CREATE POLICY import_ingress_scan_storage_owner ON batch.import_ingress_scan_storage_lease AS PERMISSIVE FOR ALL TO CURRENT_USER USING (true) WITH CHECK (true);

ALTER TABLE batch.job_definition_version ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.job_definition_version FORCE ROW LEVEL SECURITY;
CREATE POLICY job_definition_version_tenant_isolation ON batch.job_definition_version AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.job_dependency ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.job_dependency FORCE ROW LEVEL SECURITY;
CREATE POLICY job_dependency_tenant_isolation ON batch.job_dependency AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.job_dependency_waiting_launch ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.job_dependency_waiting_launch FORCE ROW LEVEL SECURITY;
CREATE POLICY job_dependency_wait_tenant_isolation ON batch.job_dependency_waiting_launch AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.replay_operation ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.replay_operation FORCE ROW LEVEL SECURITY;
CREATE POLICY replay_operation_tenant_isolation ON batch.replay_operation AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.replay_operation_preview_token ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.replay_operation_preview_token FORCE ROW LEVEL SECURITY;
CREATE POLICY replay_operation_preview_tenant_isolation ON batch.replay_operation_preview_token AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.scheduled_occurrence_fire ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.scheduled_occurrence_fire FORCE ROW LEVEL SECURITY;
CREATE POLICY scheduled_occurrence_fire_tenant_isolation ON batch.scheduled_occurrence_fire AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.workflow_launch_wait ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.workflow_launch_wait FORCE ROW LEVEL SECURITY;
CREATE POLICY workflow_launch_wait_tenant_isolation ON batch.workflow_launch_wait AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.workflow_monitoring_policy ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.workflow_monitoring_policy FORCE ROW LEVEL SECURITY;
CREATE POLICY workflow_monitoring_policy_tenant_isolation ON batch.workflow_monitoring_policy AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

ALTER TABLE batch.workflow_terminal_notification_receipt ENABLE ROW LEVEL SECURITY;
ALTER TABLE batch.workflow_terminal_notification_receipt FORCE ROW LEVEL SECURITY;
CREATE POLICY workflow_terminal_notification_tenant_isolation ON batch.workflow_terminal_notification_receipt AS PERMISSIVE FOR ALL TO PUBLIC USING (((tenant_id)::text = current_setting('app.tenant_id'::text, true))) WITH CHECK (((tenant_id)::text = current_setting('app.tenant_id'::text, true)));

-- ── 4. 敏感对象 PUBLIC 权限收口 ─────────────────────────────────

REVOKE ALL ON TABLE batch.tenant_configuration_revision FROM PUBLIC;
REVOKE ALL ON TABLE batch.config_cache_invalidation_outbox FROM PUBLIC;
REVOKE ALL ON SEQUENCE batch.config_cache_invalidation_outbox_id_seq FROM PUBLIC;
REVOKE ALL ON TABLE batch.import_ingress_ownership, batch.import_ingress_ownership_binding FROM PUBLIC;
REVOKE ALL ON SEQUENCE batch.import_ingress_ownership_binding_id_seq FROM PUBLIC;
REVOKE ALL ON TABLE batch.import_ingress_scan_storage_lease, batch.import_ingress_scan_state, batch.import_ingress_scan_object FROM PUBLIC;
REVOKE ALL ON SEQUENCE batch.import_ingress_scan_object_id_seq FROM PUBLIC;
REVOKE ALL ON FUNCTION batch.bump_tenant_configuration_revision() FROM PUBLIC;
REVOKE ALL ON FUNCTION batch.current_tenant_configuration_revision(TEXT) FROM PUBLIC;
REVOKE ALL ON FUNCTION batch.lock_tenant_configuration_revision(TEXT) FROM PUBLIC;
REVOKE ALL ON FUNCTION batch.lock_workflow_active_run_limit(VARCHAR, BIGINT) FROM PUBLIC;
REVOKE ALL ON FUNCTION batch.record_config_cache_invalidation() FROM PUBLIC;
REVOKE ALL ON FUNCTION batch.record_scheduled_occurrence_supersession() FROM PUBLIC;
