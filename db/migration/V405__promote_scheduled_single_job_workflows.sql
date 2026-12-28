-- 方案 B（纯工作流持有调度）：将存量配置了调度的受管单作业工作流原地升格为标准用户工作流，
-- 并为原作业补建严格 MANUAL / schedule_enabled = FALSE 的内部托管壳。
-- 升格保留原工作流 id 与 workflow_code 不变，确保 Quartz JobKey（tenantId:WF:workflowCode）、
-- misfire 恢复键（tenantId:RECOVERY:workflowDefinitionId）及历史运行记录完全连续，零重复触发。

CREATE TABLE IF NOT EXISTS batch.workflow_single_job_promotion_log (
    tenant_id                        VARCHAR(64)  NOT NULL,
    workflow_definition_id           BIGINT       NOT NULL,
    original_single_job_definition_id BIGINT      NOT NULL,
    original_workflow_code           VARCHAR(128) NOT NULL,
    replacement_shell_workflow_id    BIGINT,
    promoted_at                      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_workflow_single_job_promotion_log
        PRIMARY KEY (tenant_id, workflow_definition_id),
    CONSTRAINT uk_workflow_single_job_promotion_log_job
        UNIQUE (tenant_id, original_single_job_definition_id),
    CONSTRAINT fk_wf_promo_log_workflow_def
        FOREIGN KEY (tenant_id, workflow_definition_id)
        REFERENCES batch.workflow_definition (tenant_id, id),
    CONSTRAINT fk_wf_promo_log_job_def
        FOREIGN KEY (tenant_id, original_single_job_definition_id)
        REFERENCES batch.job_definition (tenant_id, id),
    CONSTRAINT fk_wf_promo_log_replacement_shell
        FOREIGN KEY (tenant_id, replacement_shell_workflow_id)
        REFERENCES batch.workflow_definition (tenant_id, id)
);

COMMENT ON TABLE batch.workflow_single_job_promotion_log IS
    '方案 B 存量定时受管单作业工作流原地升格迁移审计表，支持幂等重跑与安全回滚。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.workflow_definition_id IS
    '原地升格为标准工作流的原 workflow_definition.id（保持 id 与 workflow_code 不变）。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.original_single_job_definition_id IS
    '升格前该工作流绑定的 job_definition.id，用于回滚恢复 single_job_definition_id。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.original_workflow_code IS
    '升格前原工作流的 workflow_code 快照，用于核对 Quartz JobKey 连续性。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.replacement_shell_workflow_id IS
    '升格后为原作业补建的纯手动内部托管壳 workflow_definition.id。';
COMMENT ON COLUMN batch.workflow_single_job_promotion_log.promoted_at IS
    '执行原地升格迁移的时间戳。';

DO $$
DECLARE
    rec             RECORD;
    v_shell_id      BIGINT;
    v_shell_code    VARCHAR(128);
    v_candidate     VARCHAR(128);
    v_suffix        INTEGER;
    v_calendar_code VARCHAR(128);
    v_timezone      VARCHAR(64);
BEGIN
    FOR rec IN
        SELECT wd.id                           AS workflow_definition_id,
               wd.tenant_id                    AS tenant_id,
               wd.workflow_code                AS workflow_code,
               wd.single_job_definition_id     AS single_job_definition_id,
               wd.calendar_code                AS workflow_calendar_code,
               wd.timezone                     AS workflow_timezone,
               jd.job_code                     AS job_code,
               jd.job_name                     AS job_name,
               jd.window_code                  AS job_window_code,
               jd.calendar_code                AS job_calendar_code,
               jd.timezone                     AS job_timezone
          FROM batch.workflow_definition wd
          JOIN batch.job_definition jd
            ON jd.tenant_id = wd.tenant_id
           AND jd.id = wd.single_job_definition_id
         WHERE wd.single_job_definition_id IS NOT NULL
           AND (
               COALESCE(wd.schedule_enabled, FALSE) = TRUE
               OR UPPER(COALESCE(wd.schedule_type, 'MANUAL')) <> 'MANUAL'
               OR NULLIF(BTRIM(wd.schedule_expr), '') IS NOT NULL
               OR UPPER(COALESCE(wd.trigger_mode, 'MANUAL')) <> 'MANUAL'
           )
         ORDER BY wd.tenant_id, wd.id
    LOOP
        -- 1. 写入幂等审计日志
        INSERT INTO batch.workflow_single_job_promotion_log (
            tenant_id,
            workflow_definition_id,
            original_single_job_definition_id,
            original_workflow_code
        ) VALUES (
            rec.tenant_id,
            rec.workflow_definition_id,
            rec.single_job_definition_id,
            rec.workflow_code
        )
        ON CONFLICT (tenant_id, workflow_definition_id) DO NOTHING;

        -- 2. 原地升格为标准工作流：保留 id、workflow_code、调度配置与节点边，仅清空 single_job_definition_id
        UPDATE batch.workflow_definition
           SET single_job_definition_id = NULL,
               updated_at = CURRENT_TIMESTAMP
         WHERE tenant_id = rec.tenant_id
           AND id = rec.workflow_definition_id
           AND single_job_definition_id IS NOT NULL;

        -- 3. 检查该 Job 是否已有托管壳；若无则补建严格 MANUAL / schedule_enabled = FALSE 内部托管壳
        SELECT id
          INTO v_shell_id
          FROM batch.workflow_definition
         WHERE tenant_id = rec.tenant_id
           AND single_job_definition_id = rec.single_job_definition_id
         LIMIT 1;

        IF v_shell_id IS NULL THEN
            v_candidate := 'JOB-WF-' || rec.single_job_definition_id;
            IF EXISTS (
                SELECT 1
                  FROM batch.workflow_definition
                 WHERE tenant_id = rec.tenant_id
                   AND workflow_code = v_candidate
            ) THEN
                v_candidate := 'JOB-SHELL-' || rec.single_job_definition_id;
                v_suffix := 1;
                WHILE EXISTS (
                    SELECT 1
                      FROM batch.workflow_definition
                     WHERE tenant_id = rec.tenant_id
                       AND workflow_code = v_candidate
                ) LOOP
                    v_suffix := v_suffix + 1;
                    v_candidate := 'JOB-SHELL-' || rec.single_job_definition_id || '-' || v_suffix;
                END LOOP;
            END IF;
            v_shell_code := v_candidate;

            v_calendar_code := COALESCE(
                NULLIF(BTRIM(rec.workflow_calendar_code), ''),
                NULLIF(BTRIM(rec.job_calendar_code), '')
            );
            IF v_calendar_code IS NULL THEN
                SELECT bc.calendar_code
                  INTO v_calendar_code
                  FROM batch.business_calendar bc
                 WHERE bc.tenant_id = rec.tenant_id
                   AND bc.calendar_code = 'default_calendar'
                   AND bc.enabled = TRUE
                 LIMIT 1;
            END IF;

            v_timezone := COALESCE(
                NULLIF(BTRIM(rec.workflow_timezone), ''),
                NULLIF(BTRIM(rec.job_timezone), ''),
                'Asia/Shanghai'
            );

            INSERT INTO batch.workflow_definition (
                tenant_id,
                workflow_code,
                workflow_name,
                workflow_type,
                version,
                enabled,
                description,
                single_job_definition_id,
                schedule_enabled,
                schedule_type,
                schedule_expr,
                timezone,
                trigger_mode,
                calendar_code,
                depends_on_job_code,
                created_by,
                updated_by
            ) VALUES (
                rec.tenant_id,
                v_shell_code,
                rec.job_code || ' 单作业工作流',
                'DAG',
                1,
                TRUE,
                'System-managed single-job workflow for ' || rec.job_code,
                rec.single_job_definition_id,
                FALSE,
                'MANUAL',
                NULL,
                v_timezone,
                'MANUAL',
                v_calendar_code,
                NULL,
                'system-migration-v405',
                'system-migration-v405'
            )
            RETURNING id INTO v_shell_id;

            -- 补建托管壳的 START -> JOB -> END 固定单作业图
            INSERT INTO batch.workflow_node (
                tenant_id,
                workflow_definition_id,
                node_code,
                node_name,
                node_type,
                related_job_code,
                window_code,
                node_order,
                retry_policy,
                retry_max_count,
                timeout_seconds,
                enabled
            ) VALUES
                (rec.tenant_id, v_shell_id, 'START', '开始', 'START', NULL, NULL, 0, 'NONE', 0, 0, TRUE),
                (rec.tenant_id, v_shell_id, 'JOB', rec.job_name, 'JOB', rec.job_code, rec.job_window_code, 1, 'NONE', 0, 0, TRUE),
                (rec.tenant_id, v_shell_id, 'END', '结束', 'END', NULL, NULL, 2, 'NONE', 0, 0, TRUE)
            ON CONFLICT (tenant_id, workflow_definition_id, node_code) DO NOTHING;

            INSERT INTO batch.workflow_edge (
                tenant_id,
                workflow_definition_id,
                from_node_code,
                to_node_code,
                edge_type,
                enabled
            ) VALUES
                (rec.tenant_id, v_shell_id, 'START', 'JOB', 'SUCCESS', TRUE),
                (rec.tenant_id, v_shell_id, 'JOB', 'END', 'SUCCESS', TRUE)
            ON CONFLICT (tenant_id, workflow_definition_id, from_node_code, to_node_code, edge_type) DO NOTHING;
        END IF;

        -- 4. 回写替换托管壳 ID
        UPDATE batch.workflow_single_job_promotion_log
           SET replacement_shell_workflow_id = v_shell_id
         WHERE tenant_id = rec.tenant_id
           AND workflow_definition_id = rec.workflow_definition_id
           AND replacement_shell_workflow_id IS NULL;
    END LOOP;
END;
$$;
