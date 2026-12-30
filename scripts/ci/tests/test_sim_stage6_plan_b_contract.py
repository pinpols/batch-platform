# 用途：验证 Stage 6c/6d 定时 Trigger 夹具与脚本遵守方案 B（纯工作流持有调度）契约。
# 用法：python3 -m unittest scripts/ci/tests/test_sim_stage6_plan_b_contract.py。
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[3]
FIXTURE_SQL = ROOT / "test-data/sim/sim-stage6c-trigger-fixtures.sql"
STAGE6D_SCRIPT = ROOT / "scripts/sim/24-trigger-stage6d.sh"


class SimStage6PlanBContractTest(unittest.TestCase):
    def test_stage6c_scheduled_workflows_are_not_managed_single_job_shells(self):
        sql = FIXTURE_SQL.read_text(encoding="utf-8")
        insert_match = re.search(
            r"INSERT INTO batch\.workflow_definition\s*\((.*?)\)\s*SELECT(.*?)ON CONFLICT(.*?);",
            sql,
            re.DOTALL | re.IGNORECASE,
        )
        self.assertIsNotNone(insert_match, "未找到 workflow_definition 写入语句")
        select_clause = insert_match.group(2)
        conflict_clause = insert_match.group(3)

        self.assertNotIn(
            "job.id",
            select_clause,
            "方案 B 下定时 Workflow 不能绑定 single_job_definition_id=job.id，否则 TriggerDefinitionMapper 会忽略调度注册",
        )
        self.assertRegex(
            conflict_clause,
            r"single_job_definition_id\s*=\s*NULL",
            "ON CONFLICT 分支也必须保证 single_job_definition_id = NULL，防止存量托管壳残留阻断 Quartz 注册",
        )

    def test_stage6d_resolves_misfire_workflow_by_workflow_code(self):
        script = STAGE6D_SCRIPT.read_text(encoding="utf-8")
        self.assertNotIn(
            'workflow_id_for_fixture("ta", "TA_TRIGGER_STAGE6C_MISFIRE")',
            script,
            "Stage 6d 停用标准定时 Workflow 时不能通过单作业托管壳辅助函数解析 ID",
        )
        self.assertIn(
            '"select-workflow-definition-id.sql"',
            script,
            "Stage 6d 应通过 select-workflow-definition-id.sql 按 workflow_code 解析 WF-TA_TRIGGER_STAGE6C_MISFIRE",
        )
        self.assertIn(
            '"WF-TA_TRIGGER_STAGE6C_MISFIRE"',
            script,
        )


if __name__ == "__main__":
    unittest.main()
