-- 用途：为业务库时序表（biz.transaction / biz.risk_score / biz.risk_alert）幂等预建当前月到未来 N 个月的月分区；若父表已启用 RLS，则同步补齐子分区 strict RLS 并校验 writer DML 权限。
-- 用法：psql -X -v ON_ERROR_STOP=1 -d batch_business -v months_ahead=12 \
--         -v writer_role=batch_business_writer -f scripts/db/business/add-future-biz-partitions.sql
-- 角色：必须由父表 owner 执行；启用了 RLS 的库须由执行过 rls-phase-a.sql 中 ALTER DEFAULT PRIVILEGES 的同一 owner 运行，否则新分区不会自动获得 writer DML。
-- 幂等：已存在且边界（以及在父表启用 RLS 时 strict policy）均合规的月分区只做只读校验，不再执行 ALTER/POLICY，避免对热分区申请 ACCESS EXCLUSIVE 锁。
-- 锁等待：建分区需要父表与 DEFAULT 分区的排他锁，脚本设 lock_timeout（默认 5s，-v lock_timeout=… 可调），遇长事务快速非零退出，由调度重试。
-- 失败：任一目标月创建、边界校验或授权校验失败时汇总并以非零状态退出，本轮 DO 内新建分区整体回滚；执行前已提交的分区不受影响。
-- DEFAULT 冲突：目标月数据已落入 *_default 分区时 attach 会报 "default partition would be violated by some row"。脚本不自动 DETACH 或迁移数据，须按 docs/runbook/pg-table-partitioning.md 保存边界与行数证据后走受控变更。
\set ON_ERROR_STOP on

\if :{?months_ahead}
\else
  \set months_ahead 12
\endif

\if :{?writer_role}
\else
  \set writer_role batch_business_writer
\endif

\if :{?lock_timeout}
\else
  \set lock_timeout 5s
\endif

SELECT set_config('lock_timeout', :'lock_timeout'::text, false);
SELECT set_config('batch.biz_months_ahead', :'months_ahead'::text, false);
SELECT set_config('batch.biz_writer_role', :'writer_role'::text, false);

DO $$
DECLARE
    months_ahead INT := current_setting('batch.biz_months_ahead')::int;
    writer_role_name TEXT := current_setting('batch.biz_writer_role');
    target_table TEXT;
    partition_key TEXT;
    parent_oid OID;
    parent_owner NAME;
    parent_rls_enabled BOOLEAN;
    m INT;
    start_month DATE;
    end_month DATE;
    partition_name TEXT;
    expected_bound TEXT;
    child_oid OID;
    expected_predicate CONSTANT TEXT := 'tenant_id=current_setting''app.tenant_id'',true';
    is_compliant BOOLEAN;
    needs_rls_repair BOOLEAN;
    created_count INT := 0;
    repaired_count INT := 0;
    unchanged_count INT := 0;
    failed INT := 0;
    failed_list TEXT := '';
    state TEXT;
    message TEXT;
BEGIN
    PERFORM set_config('DateStyle', 'ISO, YMD', true);
    IF months_ahead < 0 OR months_ahead > 60 THEN
        RAISE EXCEPTION 'months_ahead 必须在 0..60 之间，实际为 %', months_ahead;
    END IF;

    FOR target_table, partition_key IN VALUES
        ('transaction', 'txn_date'),
        ('risk_score', 'score_date'),
        ('risk_alert', 'alert_date')
    LOOP
        parent_oid := to_regclass(format('biz.%I', target_table));
        IF parent_oid IS NULL THEN
            RAISE EXCEPTION '父表 biz.% 不存在；请先在 batch_business 库执行 scripts/db/business/create_biz_tables.sql',
                target_table;
        END IF;

        SELECT pg_get_userbyid(c.relowner), c.relrowsecurity
          INTO parent_owner, parent_rls_enabled
          FROM pg_class c
         WHERE c.oid = parent_oid;

        IF parent_owner <> current_user THEN
            RAISE EXCEPTION '必须由 biz.% 的 owner 执行分区维护：current_user=%, owner=%',
                target_table, current_user, parent_owner;
        END IF;

        FOR m IN 0..months_ahead LOOP
            start_month := (date_trunc('month', CURRENT_DATE) + (m || ' months')::interval)::date;
            end_month := (start_month + interval '1 month')::date;
            partition_name := target_table || '_p_' || to_char(start_month, 'YYYYMM');
            expected_bound := format('FOR VALUES FROM (%L) TO (%L)', start_month, end_month);

            BEGIN
                child_oid := to_regclass(format('biz.%I', partition_name));
                needs_rls_repair := false;

                IF child_oid IS NULL THEN
                    EXECUTE format(
                        'CREATE TABLE biz.%I PARTITION OF biz.%I FOR VALUES FROM (%L) TO (%L)',
                        partition_name, target_table, start_month, end_month);
                    child_oid := format('biz.%I', partition_name)::regclass;
                    created_count := created_count + 1;
                    needs_rls_repair := parent_rls_enabled;
                ELSE
                    IF NOT EXISTS (
                            SELECT 1 FROM pg_inherits i
                             WHERE i.inhrelid = child_oid AND i.inhparent = parent_oid) THEN
                        RAISE EXCEPTION
                            '同名表 biz.% 已存在但不是 biz.% 的分区；需人工处置，脚本不自动 ATTACH',
                            partition_name, target_table;
                    END IF;

                    IF NOT EXISTS (
                            SELECT 1 FROM pg_class c
                             WHERE c.oid = child_oid
                               AND pg_get_expr(c.relpartbound, c.oid) = expected_bound) THEN
                        RAISE EXCEPTION
                            '分区边界不匹配：biz.% 期望 %，实际对象被其他日期范围占用',
                            partition_name, expected_bound;
                    END IF;

                    IF parent_rls_enabled THEN
                        SELECT c.relrowsecurity
                               AND c.relforcerowsecurity
                               AND EXISTS (
                                   SELECT 1 FROM pg_policy p
                                    WHERE p.polrelid = child_oid
                                      AND p.polname = 'tenant_isolation_strict'
                                      AND p.polcmd = '*'
                                      AND p.polpermissive
                                      AND p.polroles = ARRAY[0::oid]
                                      AND lower(regexp_replace(
                                              pg_get_expr(p.polqual, p.polrelid),
                                              '[[:space:]()]|::text', '', 'g')) = expected_predicate
                                      AND lower(regexp_replace(
                                              pg_get_expr(p.polwithcheck, p.polrelid),
                                              '[[:space:]()]|::text', '', 'g')) = expected_predicate)
                               AND NOT EXISTS (
                                   SELECT 1 FROM pg_policy p
                                    WHERE p.polrelid = child_oid AND p.polpermissive
                                      AND p.polname <> 'tenant_isolation_strict')
                          INTO is_compliant
                          FROM pg_class c
                         WHERE c.oid = child_oid;

                        IF is_compliant THEN
                            unchanged_count := unchanged_count + 1;
                        ELSE
                            repaired_count := repaired_count + 1;
                            needs_rls_repair := true;
                        END IF;
                    ELSE
                        unchanged_count := unchanged_count + 1;
                    END IF;
                END IF;

                IF parent_rls_enabled AND needs_rls_repair THEN
                    IF EXISTS (
                            SELECT 1 FROM pg_policy p
                             WHERE p.polrelid = child_oid
                               AND p.polpermissive
                               AND p.polname NOT IN ('tenant_isolation_strict', 'tenant_isolation_transition')) THEN
                        RAISE EXCEPTION
                            '月分区 biz.% 存在额外 PERMISSIVE 策略；需人工确认后删除，脚本不自动放行',
                            partition_name;
                    END IF;

                    EXECUTE format('ALTER TABLE biz.%I ENABLE ROW LEVEL SECURITY', partition_name);
                    EXECUTE format('ALTER TABLE biz.%I FORCE ROW LEVEL SECURITY', partition_name);
                    EXECUTE format('DROP POLICY IF EXISTS tenant_isolation_transition ON biz.%I', partition_name);
                    EXECUTE format('DROP POLICY IF EXISTS tenant_isolation_strict ON biz.%I', partition_name);
                    EXECUTE format(
                        'CREATE POLICY tenant_isolation_strict ON biz.%I AS PERMISSIVE FOR ALL TO PUBLIC '
                            || 'USING (tenant_id = current_setting(''app.tenant_id'', true)) '
                            || 'WITH CHECK (tenant_id = current_setting(''app.tenant_id'', true))',
                        partition_name);
                END IF;

                IF parent_rls_enabled AND to_regrole(writer_role_name) IS NOT NULL THEN
                    IF NOT has_table_privilege(writer_role_name, child_oid, 'INSERT')
                            OR NOT has_table_privilege(writer_role_name, child_oid, 'SELECT')
                            OR NOT has_table_privilege(writer_role_name, child_oid, 'UPDATE')
                            OR NOT has_table_privilege(writer_role_name, child_oid, 'DELETE') THEN
                        RAISE EXCEPTION
                            '月分区 biz.% 未自动获得角色 % 的 DML；确认脚本由执行过 ALTER DEFAULT PRIVILEGES 的同一 owner 运行',
                            partition_name, writer_role_name;
                    END IF;
                END IF;
            EXCEPTION WHEN OTHERS THEN
                GET STACKED DIAGNOSTICS state = RETURNED_SQLSTATE, message = MESSAGE_TEXT;
                failed := failed + 1;
                IF state = '55P03' THEN
                    failed_list := failed_list || format(
                        E'\n  - biz.%s [%s~%s): 锁等待超时（lock_timeout），存在长事务持有父表或 DEFAULT 分区锁；稍后重试',
                        partition_name, start_month, end_month);
                ELSIF state = '23514' OR position('default partition' IN message) > 0 THEN
                    failed_list := failed_list || format(
                        E'\n  - biz.%s [%s~%s): DEFAULT 分区冲突（%s）；先按 docs/runbook/pg-table-partitioning.md 处置 DEFAULT 中该月数据，脚本不自动迁移',
                        partition_name, start_month, end_month, message);
                ELSE
                    failed_list := failed_list || format(
                        E'\n  - biz.%s [%s~%s): [%s] %s',
                        partition_name, start_month, end_month, state, message);
                END IF;
            END;
        END LOOP;
    END LOOP;

    IF failed > 0 THEN
        RAISE EXCEPTION 'add-future-biz-partitions: % 个月分区维护失败:%', failed, failed_list;
    END IF;

    RAISE NOTICE 'biz 月分区维护完成：created=%, repaired=%, unchanged=%',
        created_count, repaired_count, unchanged_count;
END $$;

\echo '=== 当前 biz 时序表分区数 ==='
SELECT parent.relname AS parent_table,
       count(*) AS partitions,
       count(*) FILTER (WHERE child.relname LIKE '%\_default' ESCAPE '\') AS default_partitions
  FROM pg_inherits inh
  JOIN pg_class parent ON parent.oid = inh.inhparent
  JOIN pg_namespace ns ON ns.oid = parent.relnamespace
  JOIN pg_class child ON child.oid = inh.inhrelid
 WHERE ns.nspname = 'biz'
   AND parent.relname IN ('transaction', 'risk_score', 'risk_alert')
 GROUP BY parent.relname
 ORDER BY parent.relname;
