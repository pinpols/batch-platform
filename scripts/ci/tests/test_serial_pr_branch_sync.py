#!/usr/bin/env python3
# 用途：验证串行队头 PR 分支同步决策器的主干健康门控、串行防惊群与工作流安全契约。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_serial_pr_branch_sync.py。
"""验证 select-serial-pr-to-update.py 与 serial-pr-branch-sync.yml 的正反例边界。"""

from __future__ import annotations

import importlib.util
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[3]
SCRIPT_PATH = ROOT / "scripts/ci/select-serial-pr-to-update.py"
WORKFLOW_PATH = ROOT / ".github/workflows/serial-pr-branch-sync.yml"


def _load_selector():
    spec = importlib.util.spec_from_file_location("select_serial_pr_to_update", SCRIPT_PATH)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _make_pr(
    number: int,
    *,
    merge_state: str = "BEHIND",
    mergeable: str = "MERGEABLE",
    automerge: bool = True,
    draft: bool = False,
    author: str = "pinpols",
    head_repo: str = "pinpols/batch-platform",
    labels: list[str] | None = None,
    sha_char: str = "a",
) -> dict[str, object]:
    return {
        "number": number,
        "isDraft": draft,
        "baseRefName": "main",
        "headRefOid": sha_char * 40,
        "mergeable": mergeable,
        "mergeStateStatus": merge_state,
        "autoMergeRequest": {"enabledAt": "2026-12-31T05:00:00Z"} if automerge else None,
        "author": {"login": author},
        "headRepository": {"nameWithOwner": head_repo},
        "labels": {"nodes": [{"name": name} for name in (labels or [])]},
    }


HEALTHY_RUNS = [{"status": "completed", "conclusion": "success"}]
PENDING_RUNS = [
    {"status": "in_progress", "conclusion": None},
    {"status": "completed", "conclusion": "success"},
]
RED_RUNS = [{"status": "completed", "conclusion": "failure"}]


class SerialPrBranchSyncTest(unittest.TestCase):
    """覆盖串行队头选择、主干健康保护、异常 fail-closed 与工作流契约。"""

    def setUp(self) -> None:
        self.selector = _load_selector()

    def test_healthy_main_picks_lowest_behind_automerge_pr_only(self) -> None:
        prs = [
            _make_pr(1735, sha_char="c"),
            _make_pr(1732, sha_char="b"),
            _make_pr(1730, automerge=False),
            _make_pr(1729, draft=True),
            _make_pr(1728, author="external-user"),
            _make_pr(1727, head_repo="fork-user/batch-platform"),
            _make_pr(1726, mergeable="CONFLICTING"),
        ]
        result = self.selector.select_pr_to_update(
            runs=HEALTHY_RUNS, prs=prs, owner="pinpols", repo="pinpols/batch-platform"
        )
        self.assertEqual("update", result["action"])
        self.assertEqual("1732", result["pr_number"])
        self.assertEqual("b" * 40, result["head_sha"])
        self.assertEqual("healthy", result["main_health"])

    def test_skips_when_another_queue_pr_is_already_in_flight(self) -> None:
        prs = [
            _make_pr(1732, merge_state="BLOCKED", mergeable="MERGEABLE"),
            _make_pr(1733, merge_state="BEHIND", mergeable="MERGEABLE"),
        ]
        result = self.selector.select_pr_to_update(
            runs=HEALTHY_RUNS, prs=prs, owner="pinpols", repo="pinpols/batch-platform"
        )
        self.assertEqual("skip", result["action"])
        self.assertIn("#1732", result["reason"])

    def test_pending_and_red_main_pause_normal_prs_but_allow_recovery_pr(self) -> None:
        normal_only = [_make_pr(1733, merge_state="BEHIND")]
        for runs, expected_health in ((PENDING_RUNS, "pending"), (RED_RUNS, "red")):
            res = self.selector.select_pr_to_update(
                runs=runs, prs=normal_only, owner="pinpols", repo="pinpols/batch-platform"
            )
            self.assertEqual("skip", res["action"])
            self.assertEqual(expected_health, res["main_health"])

        with_recovery = [
            _make_pr(1733, merge_state="BEHIND", sha_char="a"),
            _make_pr(1734, merge_state="BEHIND", automerge=False, labels=["fix-main"], sha_char="f"),
        ]
        for runs, expected_health in ((PENDING_RUNS, "pending"), (RED_RUNS, "red")):
            res = self.selector.select_pr_to_update(
                runs=runs, prs=with_recovery, owner="pinpols", repo="pinpols/batch-platform"
            )
            self.assertEqual("update", res["action"])
            self.assertEqual("1734", res["pr_number"])
            self.assertEqual("f" * 40, res["head_sha"])
            self.assertEqual(expected_health, res["main_health"])

    def test_api_error_fails_closed(self) -> None:
        result = self.selector.select_pr_to_update(
            runs=HEALTHY_RUNS,
            prs=[_make_pr(1733)],
            owner="pinpols",
            repo="pinpols/batch-platform",
            api_ok=False,
        )
        self.assertEqual("skip", result["action"])
        self.assertEqual("unknown", result["main_health"])

    def test_main_sha_binding_ignores_stale_failure_when_current_sha_is_green_or_running(self) -> None:
        current_sha = "1" * 40
        previous_sha = "0" * 40
        normal_prs = [_make_pr(1733, merge_state="BEHIND", sha_char="a")]

        # (a1) 旧 SHA 失败 + 当前 SHA 已绿 -> 放行普通 PR
        green_current_runs = [
            {"head_sha": current_sha, "status": "completed", "conclusion": "success"},
            {"head_sha": previous_sha, "status": "completed", "conclusion": "failure"},
        ]
        res_green = self.selector.select_pr_to_update(
            runs=green_current_runs,
            prs=normal_prs,
            owner="pinpols",
            repo="pinpols/batch-platform",
            main_sha=current_sha,
        )
        self.assertEqual("update", res_green["action"])
        self.assertEqual("1733", res_green["pr_number"])
        self.assertEqual("healthy", res_green["main_health"])

        # (a2) 旧 SHA 失败 + 当前 SHA 正在运行 -> 判定为 pending（而非被旧失败拖入 red）
        running_current_runs = [
            {"head_sha": current_sha, "status": "in_progress", "conclusion": None},
            {"head_sha": previous_sha, "status": "completed", "conclusion": "failure"},
        ]
        res_running_normal = self.selector.select_pr_to_update(
            runs=running_current_runs,
            prs=normal_prs,
            owner="pinpols",
            repo="pinpols/batch-platform",
            main_sha=current_sha,
        )
        self.assertEqual("skip", res_running_normal["action"])
        self.assertEqual("pending", res_running_normal["main_health"])

        # (c) 当前 SHA 尚无运行记录（仅有旧 SHA 绿灯）-> fail-closed 判 unknown
        stale_only_runs = [
            {"head_sha": previous_sha, "status": "completed", "conclusion": "success"},
        ]
        res_stale = self.selector.select_pr_to_update(
            runs=stale_only_runs,
            prs=normal_prs,
            owner="pinpols",
            repo="pinpols/batch-platform",
            main_sha=current_sha,
        )
        self.assertEqual("skip", res_stale["action"])
        self.assertEqual("unknown", res_stale["main_health"])

    def test_main_sha_binding_blocks_sync_when_current_sha_failed(self) -> None:
        current_sha = "2" * 40
        previous_sha = "1" * 40
        runs = [
            {"head_sha": current_sha, "status": "completed", "conclusion": "failure"},
            {"head_sha": previous_sha, "status": "completed", "conclusion": "success"},
        ]
        res = self.selector.select_pr_to_update(
            runs=runs,
            prs=[_make_pr(1735, merge_state="BEHIND", sha_char="b")],
            owner="pinpols",
            repo="pinpols/batch-platform",
            main_sha=current_sha,
        )
        self.assertEqual("skip", res["action"])
        self.assertEqual("red", res["main_health"])

    def test_cli_reads_graphql_payload_and_writes_github_output(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            runs_file = tmp_dir / "runs.json"
            prs_file = tmp_dir / "prs.json"
            out_file = tmp_dir / "github_output.txt"
            current_sha = "9" * 40
            runs_file.write_text(
                json.dumps(
                    {
                        "workflow_runs": [
                            {"head_sha": current_sha, "status": "completed", "conclusion": "success"},
                            {"head_sha": "8" * 40, "status": "completed", "conclusion": "failure"},
                        ]
                    }
                ),
                encoding="utf-8",
            )
            prs_file.write_text(
                json.dumps({"data": {"repository": {"pullRequests": {"nodes": [_make_pr(1740, sha_char="d")]}}}}),
                encoding="utf-8",
            )
            subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT_PATH),
                    "--runs-json",
                    str(runs_file),
                    "--prs-json",
                    str(prs_file),
                    "--owner",
                    "pinpols",
                    "--repo",
                    "pinpols/batch-platform",
                    "--main-sha",
                    current_sha,
                    "--github-output",
                    str(out_file),
                ],
                check=True,
                stdout=subprocess.DEVNULL,
            )
            output_text = out_file.read_text(encoding="utf-8")
        self.assertIn("action=update\n", output_text)
        self.assertIn("pr_number=1740\n", output_text)
        self.assertIn(f"head_sha={'d' * 40}\n", output_text)

    def test_workflow_contract_has_kill_switch_app_token_and_expected_head_sha(self) -> None:
        workflow = yaml.load(WORKFLOW_PATH.read_text(encoding="utf-8"), Loader=yaml.BaseLoader)
        triggers = workflow.get("on", workflow.get("true", {}))
        self.assertNotIn("workflow_run", triggers, "禁止使用 workflow_run 危险触发器")
        job = workflow["jobs"]["sync-head-pr"]
        self.assertEqual("vars.CI_ENABLE_SERIAL_PR_SYNC != 'false'", job["if"])
        steps = job["steps"]
        checkout = steps[0]
        self.assertEqual("main", checkout["with"]["ref"])
        self.assertEqual("false", checkout["with"]["persist-credentials"])
        select_step = next(step for step in steps if step.get("id") == "select")
        self.assertIn("repos/${REPO}/git/ref/heads/main", select_step["run"])
        self.assertIn('--main-sha "$main_sha"', select_step["run"])
        token = next(step for step in steps if step.get("id") == "sync-token")
        self.assertTrue(token["uses"].startswith("actions/create-github-app-token@"))
        update = next(step for step in steps if "update-branch" in step.get("run", ""))
        self.assertIn("expected_head_sha=${HEAD_SHA}", update["run"])
        self.assertEqual("${{ steps.sync-token.outputs.token }}", update["env"]["GH_TOKEN"])


if __name__ == "__main__":
    unittest.main()
