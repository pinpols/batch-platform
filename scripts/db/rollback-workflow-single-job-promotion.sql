-- ⚠ 破坏性操作警告（DANGER）：本脚本会删除无历史引用的 V405 替换托管壳及升格审计记录，执行前必须完成以下核对：
--   - 目标环境：仅限已执行 V405 且确认需回滚至方案 B 迁移前状态的平台数据库；禁止在未确认数据库和业务窗口下执行。
--   - 前置条件：先完成可恢复备份，确认无在途手动单作业触发，所有替换托管壳无 CREATED/RUNNING/PAUSED 活跃或暂停运行，且已升格工作流未被用户改造成多节点编排。
--   - 恢复方式：回滚本身幂等且不改变原工作流 id 与 workflow_code（Quartz JobKey 连续）；若需重新升格，可再次执行 V405 幂等升格逻辑。
-- 用途：安全回滚 V405 存量定时受管单作业工作流原地升格迁移。
-- 用法：在确认目标库备份与业务窗口后执行 psql -X -v ON_ERROR_STOP=1 -f scripts/db/rollback-workflow-single-job-promotion.sql。
-- 约束：
--   1. 若任意补建托管壳存在活跃或可恢复的暂停运行（CREATED / RUNNING / PAUSED），立即中止回滚并报错，避免破坏在途运行。
--   2. 若任意已升格工作流已被用户改造成多节点编排（非单一 START -> JOB -> END 关联原作业），立即中止回滚并报错，防止破坏用户编排。
--   3. 若补建托管壳已有历史运行或触发请求引用，则不硬删，而是停用并清空其 single_job_definition_id 以释放唯一槽位。
--   4. 原工作流恢复 single_job_definition_id 时保持 id 与 workflow_code 不变，Quartz JobKey 连续，零重复触发。

DO $$
DECLARE
    v_active_shell_runs      BIGINT;
    v_mutated_promoted_count BIGINT;
    rec                      RECORD;
    v_shell_referenced       BOOLEAN;
BEGIN
    SELECT COUNT(*)
      INTO v_active_shell_runs
      FROM batch.workflow_single_job_promotion_log log
      JOIN batch.workflow_run wr
        ON wr.tenant_id = log.tenant_id
       AND wr.workflow_definition_id = log.replacement_shell_workflow_id
     WHERE log.replacement_shell_workflow_id IS NOT NULL
       AND wr.run_status IN ('CREATED', 'RUNNING', 'PAUSED');

    IF v_active_shell_runs > 0 THEN
        RAISE EXCEPTION
            'Cannot rollback V405 promotion: % active or paused workflow_run(s) still reference replacement shell workflows',
            v_active_shell_runs;
    END IF;

    -- 校验已升格工作流未被用户改造成多节点编排或改绑其他作业
    SELECT COUNT(*)
      INTO v_mutated_promoted_count
      FROM batch.workflow_single_job_promotion_log log
      JOIN batch.job_definition jd
        ON jd.tenant_id = log.tenant_id
       AND jd.id = log.original_single_job_definition_id
     WHERE EXISTS (
         SELECT 1
           FROM (
               SELECT COUNT(*) AS total_nodes,
                      COUNT(*) FILTER (WHERE wn.node_type = 'JOB') AS job_nodes,
                      COUNT(*) FILTER (
                          WHERE wn.node_type = 'JOB'
                            AND wn.related_job_code = jd.job_code
                      ) AS matching_job_nodes
                 FROM batch.workflow_node wn
                WHERE wn.tenant_id = log.tenant_id
                  AND wn.workflow_definition_id = log.workflow_definition_id
           ) stats
          WHERE stats.total_nodes <> 3
             OR stats.job_nodes <> 1
             OR stats.matching_job_nodes <> 1
     );

    IF v_mutated_promoted_count > 0 THEN
        RAISE EXCEPTION
            'Cannot rollback V405 promotion: % promoted workflow(s) have been modified into multi-node or rebound orchestrations',
            v_mutated_promoted_count;
    END IF;

    FOR rec IN
        SELECT tenant_id,
               workflow_definition_id,
               original_single_job_definition_id,
               replacement_shell_workflow_id
          FROM batch.workflow_single_job_promotion_log
         ORDER BY tenant_id, workflow_definition_id
    LOOP
        -- 1. 先解除审计表对替换托管壳的外键引用
        UPDATE batch.workflow_single_job_promotion_log
           SET replacement_shell_workflow_id = NULL
         WHERE tenant_id = rec.tenant_id
           AND workflow_definition_id = rec.workflow_definition_id;

        -- 2. 清理或归档停用替换托管壳，释放 (tenant_id, single_job_definition_id) 唯一索引槽位
        IF rec.replacement_shell_workflow_id IS NOT NULL THEN
            SELECT EXISTS (
                SELECT 1
                  FROM batch.workflow_run wr
                 WHERE wr.tenant_id = rec.tenant_id
                   AND wr.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.trigger_request tr
                 WHERE tr.tenant_id = rec.tenant_id
                   AND tr.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.workflow_definition_version wdv
                 WHERE wdv.tenant_id = rec.tenant_id
                   AND wdv.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.scheduled_occurrence so
                 WHERE so.tenant_id = rec.tenant_id
                   AND so.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.scheduled_occurrence_coverage soc
                 WHERE soc.tenant_id = rec.tenant_id
                   AND soc.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.expected_work_occurrence ewo
                 WHERE ewo.tenant_id = rec.tenant_id
                   AND ewo.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.trigger_misfire_pending tmp
                 WHERE tmp.tenant_id = rec.tenant_id
                   AND tmp.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.readiness_wait rw
                 WHERE rw.tenant_id = rec.tenant_id
                   AND rw.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.file_group_expectation_definition fged
                 WHERE fged.tenant_id = rec.tenant_id
                   AND fged.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.external_event_expectation_definition eeed
                 WHERE eeed.tenant_id = rec.tenant_id
                   AND eeed.workflow_definition_id = rec.replacement_shell_workflow_id
            ) OR EXISTS (
                SELECT 1
                  FROM batch.workflow_launch_wait wlw
                 WHERE wlw.tenant_id = rec.tenant_id
                   AND wlw.workflow_definition_id = rec.replacement_shell_workflow_id
            )
              INTO v_shell_referenced;

            IF v_shell_referenced THEN
                UPDATE batch.workflow_definition
                   SET single_job_definition_id = NULL,
                       enabled = FALSE,
                       schedule_enabled = FALSE,
                       updated_at = CURRENT_TIMESTAMP
                 WHERE tenant_id = rec.tenant_id
                   AND id = rec.replacement_shell_workflow_id;
            ELSE
                DELETE FROM batch.workflow_edge
                 WHERE tenant_id = rec.tenant_id
                   AND workflow_definition_id = rec.replacement_shell_workflow_id;

                DELETE FROM batch.workflow_node
                 WHERE tenant_id = rec.tenant_id
                   AND workflow_definition_id = rec.replacement_shell_workflow_id;

                DELETE FROM batch.workflow_definition
                 WHERE tenant_id = rec.tenant_id
                   AND id = rec.replacement_shell_workflow_id;
            END IF;
        END IF;

        -- 3. 原地恢复原工作流的 single_job_definition_id（不改 id 与 workflow_code）
        UPDATE batch.workflow_definition
           SET single_job_definition_id = rec.original_single_job_definition_id,
               updated_at = CURRENT_TIMESTAMP
         WHERE tenant_id = rec.tenant_id
           AND id = rec.workflow_definition_id;

        -- 4. 删除已回滚的审计记录
        DELETE FROM batch.workflow_single_job_promotion_log
         WHERE tenant_id = rec.tenant_id
           AND workflow_definition_id = rec.workflow_definition_id;
    END LOOP;
END;
$$;
