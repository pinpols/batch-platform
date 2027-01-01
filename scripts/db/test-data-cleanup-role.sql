-- 用途：为非生产测试数据清理专用角色授予/撤销最小权限（BE-ARCH-0101）；由 generate-platform-worker-grants.py 生成，勿手改。
-- 用法：psql -X -v ON_ERROR_STOP=1 -v action=grant|revoke -v cleanup_role=专用角色 -f scripts/db/test-data-cleanup-role.sql
-- 仅限 Local/Test/E2E/Staging 显式开启 batch.admin.test-data-cleanup.enabled=true 时使用；禁止用于生产。
-- 跨租户清理需要该专用角色非 SUPERUSER 且具备 BYPASSRLS；不得与生产 orchestrator 运行时角色共用。
-- 每个角色先撤销 batch/archive 下全部表、序列与函数权限，再按清理 Mapper 推导清单授予；action=revoke 时撤销后不再授予。

\set ON_ERROR_STOP on

BEGIN;

\if :{?action}
\else
  DO $$ BEGIN RAISE EXCEPTION '必须通过 action 指定 grant 或 revoke'; END $$;
\endif
SELECT (:'action' = 'grant') AS is_grant, (:'action' = 'revoke') AS is_revoke \gset
\if :is_grant
\elif :is_revoke
\else
  DO $$ BEGIN RAISE EXCEPTION 'action 只能是 grant 或 revoke'; END $$;
\endif

SELECT (:{?cleanup_role}) AS has_any_role \gset
\if :has_any_role
\else
  DO $$ BEGIN RAISE EXCEPTION '至少指定一个 *_role 参数'; END $$;
\endif

-- ===== 测试数据清理专用角色 =====
\if :{?cleanup_role}
  SELECT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'cleanup_role' AND lower(rolname) <> 'public' AND NOT rolsuper AND rolbypassrls) AS role_ok \gset
  \if :role_ok
  \else
    DO $$ BEGIN RAISE EXCEPTION 'cleanup_role 不存在、为 PUBLIC、为 SUPERUSER 或缺少跨租户清理所需 BYPASSRLS'; END $$;
  \endif
  SELECT NOT EXISTS (SELECT 1 FROM pg_auth_members m JOIN pg_roles r ON r.oid = m.member
    WHERE r.rolname = :'cleanup_role') AS role_has_no_membership \gset
  \if :role_has_no_membership
  \else
    DO $$ BEGIN RAISE EXCEPTION 'cleanup_role 存在角色成员继承关系，必须使用无成员关系的独立清理角色'; END $$;
  \endif
  SELECT format('REVOKE ALL ON ALL TABLES IN SCHEMA batch FROM %I', :'cleanup_role') WHERE EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'batch') \gexec
  SELECT format('REVOKE ALL ON ALL SEQUENCES IN SCHEMA batch FROM %I', :'cleanup_role') WHERE EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'batch') \gexec
  SELECT format('REVOKE ALL ON ALL FUNCTIONS IN SCHEMA batch FROM %I', :'cleanup_role') WHERE EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'batch') \gexec
  SELECT format('REVOKE USAGE ON SCHEMA batch FROM %I', :'cleanup_role') WHERE EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'batch') \gexec
  SELECT format('REVOKE ALL ON ALL TABLES IN SCHEMA archive FROM %I', :'cleanup_role') WHERE EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'archive') \gexec
  SELECT format('REVOKE ALL ON ALL SEQUENCES IN SCHEMA archive FROM %I', :'cleanup_role') WHERE EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'archive') \gexec
  SELECT format('REVOKE ALL ON ALL FUNCTIONS IN SCHEMA archive FROM %I', :'cleanup_role') WHERE EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'archive') \gexec
  SELECT format('REVOKE USAGE ON SCHEMA archive FROM %I', :'cleanup_role') WHERE EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'archive') \gexec
  \if :is_grant
    SELECT format('GRANT USAGE ON SCHEMA archive TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT USAGE ON SCHEMA batch TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT SELECT ON archive.job_instance_archive TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.alert_routing_config TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.api_key TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.approval_command TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.archive_policy TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.batch_day_waiting_launch TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.compensation_command TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.console_user_account TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT SELECT ON batch.data_quality_check TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.event_delivery_log TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.event_outbox_retry TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.expected_work_occurrence TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.external_event_expectation_definition TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.file_channel_config TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.file_dispatch_record TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.file_error_record TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.file_group_expectation_definition TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.file_record TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.file_template_config TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_definition TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_dependency TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_dependency_waiting_launch TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_execution_log TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_instance TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT UPDATE (parent_instance_id) ON batch.job_instance TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_monitoring_alert_claim TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_partition TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_step_instance TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.job_task TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.outbox_event TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.outbox_event_dedup_key TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.pipeline_instance TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.pipeline_step_run TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.scheduled_occurrence TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.scheduled_occurrence_catch_up_audit TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.scheduled_occurrence_coverage TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.tenant TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.tenant_quota_policy TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.trigger_misfire_pending TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.trigger_outbox_event TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.trigger_request TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.workflow_definition TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.workflow_edge TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.workflow_launch_wait TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.workflow_node TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.workflow_node_run TO %I', :'cleanup_role') \gexec
    SELECT format('GRANT DELETE, SELECT ON batch.workflow_run TO %I', :'cleanup_role') \gexec
  \endif
\endif

COMMIT;
