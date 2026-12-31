# 用途：防止自动合并再次使用会抑制主干 push 工作流的内置令牌。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_automerge_workflow.py。
from pathlib import Path
import unittest

import yaml


WORKFLOWS = Path(__file__).resolve().parents[3] / ".github/workflows"


class AutoMergeWorkflowTest(unittest.TestCase):
    def setUp(self):
        workflow = yaml.load((WORKFLOWS / "label-automerge.yml").read_text(), Loader=yaml.BaseLoader)
        self.job = workflow["jobs"]["enable-auto-merge"]

    def test_merge_uses_repository_app_token(self):
        steps = self.job["steps"]
        merge = next(step for step in steps if "gh pr merge" in step.get("run", ""))
        self.assertEqual(merge["env"]["GH_TOKEN"], "${{ steps.merge-token.outputs.token }}")
        token = next(step for step in steps if step.get("id") == "merge-token")
        self.assertLess(steps.index(token), steps.index(merge))
        health = next(step for step in steps if step.get("id") == "main-health")
        self.assertLess(steps.index(health), steps.index(token))
        self.assertEqual(
            token["if"],
            "steps.main-health.outputs.allow_automerge == 'true' && vars.AUTOMERGE_APP_CLIENT_ID != ''",
        )
        self.assertEqual(
            merge["if"],
            "steps.main-health.outputs.allow_automerge == 'true' && steps.merge-token.outcome == 'success'",
        )
        self.assertNotIn("continue-on-error", token)
        self.assertTrue(token["uses"].startswith("actions/create-github-app-token@"))
        # 不传 owner 和 repositories 时，Action 默认只为当前仓库签发令牌。
        self.assertEqual(token["with"], {
            "client-id": "${{ vars.AUTOMERGE_APP_CLIENT_ID }}",
            "private-key": "${{ secrets.AUTOMERGE_APP_PRIVATE_KEY }}",
            "permission-contents": "write",
            "permission-pull-requests": "write",
        })
        self.assertNotIn("--admin", merge["run"])

    def test_owner_only_and_main_push_preserved(self):
        for condition in (
            "github.event.pull_request.head.repo.full_name == github.repository",
            "github.event.pull_request.user.login == github.repository_owner",
            "github.event.pull_request.draft == false",
            "github.event.pull_request.base.ref == 'main'",
        ):
            self.assertIn(condition, self.job["if"])
        full = yaml.load((WORKFLOWS / "full-ci-gate.yml").read_text(), Loader=yaml.BaseLoader)
        self.assertIn("main", full["on"]["push"]["branches"])

    def test_main_failure_triage_revokes_automerge_with_app_token_and_verifies_null(self):
        full = yaml.load((WORKFLOWS / "full-ci-gate.yml").read_text(), Loader=yaml.BaseLoader)
        steps = full["jobs"]["main-failure-triage"]["steps"]
        token = next(step for step in steps if step.get("id") == "revoke-token")
        revoke = next(step for step in steps if "--disable-auto" in step.get("run", ""))
        self.assertLess(steps.index(token), steps.index(revoke))
        self.assertEqual(token["if"], "vars.AUTOMERGE_APP_CLIENT_ID != ''")
        self.assertTrue(token["uses"].startswith("actions/create-github-app-token@"))
        self.assertEqual(token["with"], {
            "client-id": "${{ vars.AUTOMERGE_APP_CLIENT_ID }}",
            "private-key": "${{ secrets.AUTOMERGE_APP_PRIVATE_KEY }}",
            "permission-contents": "write",
            "permission-pull-requests": "write",
        })
        self.assertEqual(revoke["if"], "steps.revoke-token.outcome == 'success'")
        self.assertEqual(revoke["env"]["GH_TOKEN"], "${{ steps.revoke-token.outputs.token }}")
        self.assertIn("--json autoMergeRequest", revoke["run"])
        self.assertIn('"$auto_merge_state" != "null"', revoke["run"])
        self.assertIn("exit 1", revoke["run"])

    def test_main_health_watchdog_revokes_automerge_with_app_token_and_verifies_null(self):
        watchdog = yaml.load((WORKFLOWS / "main-health-watchdog.yml").read_text(), Loader=yaml.BaseLoader)
        steps = watchdog["jobs"]["watchdog"]["steps"]
        token = next(step for step in steps if step.get("id") == "revoke-token")
        revoke = next(step for step in steps if "--disable-auto" in step.get("run", ""))
        self.assertLess(steps.index(token), steps.index(revoke))
        self.assertEqual(
            token["if"],
            "steps.inspect.outputs.main_health == 'red' && vars.AUTOMERGE_APP_CLIENT_ID != ''",
        )
        self.assertTrue(token["uses"].startswith("actions/create-github-app-token@"))
        self.assertEqual(token["with"], {
            "client-id": "${{ vars.AUTOMERGE_APP_CLIENT_ID }}",
            "private-key": "${{ secrets.AUTOMERGE_APP_PRIVATE_KEY }}",
            "permission-contents": "write",
            "permission-pull-requests": "write",
        })
        self.assertEqual(
            revoke["if"],
            "steps.inspect.outputs.main_health == 'red' && steps.revoke-token.outcome == 'success'",
        )
        self.assertEqual(revoke["env"]["GH_TOKEN"], "${{ steps.revoke-token.outputs.token }}")
        self.assertIn("--json autoMergeRequest", revoke["run"])
        self.assertIn('"$auto_merge_state" != "null"', revoke["run"])
        self.assertIn("exit 1", revoke["run"])
