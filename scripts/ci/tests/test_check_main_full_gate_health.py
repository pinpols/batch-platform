# 用途：验证主干 Full CI 漏触发（含 Java SDK 路径一致）、四态健康 fail-closed 与红灯撤销自动合并逻辑。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_main_full_gate_health.py。
from __future__ import annotations

import datetime as dt
import importlib.util
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = Path(__file__).resolve().parents[1] / "check-main-full-gate-health.py"
SPEC = importlib.util.spec_from_file_location("check_main_full_gate_health", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class CheckMainFullGateHealthTest(unittest.TestCase):
    """验证漏触发补跑、Java SDK 路径策略一致、四态 fail-closed 与红灯撤销候选筛选。"""

    def test_java_sdk_requires_full_gate_while_non_java_sdks_are_ignored(self) -> None:
        patterns = MODULE.load_full_gate_paths_ignore(ROOT)
        self.assertNotIn("sdk/**", patterns)
        self.assertTrue(
            MODULE.commit_requires_full_gate(
                ["sdk/java/core/src/main/java/io/github/pinpols/batch/sdk/Client.java"],
                root=ROOT,
            )
        )
        for non_java in (
            "sdk/python/src/client.py",
            "sdk/go/client.go",
            "sdk/rust/src/lib.rs",
            "sdk/typescript/src/index.ts",
        ):
            with self.subTest(path=non_java):
                self.assertFalse(MODULE.commit_requires_full_gate([non_java], root=ROOT))

    def test_dispatches_when_non_ignored_head_has_no_run_past_grace(self) -> None:
        now = dt.datetime(2026, 12, 29, 12, 0, tzinfo=dt.timezone.utc)
        res = MODULE.evaluate_watchdog(
            head_sha="a" * 40,
            head_committed_at="2026-12-29T11:50:00Z",
            changed_files=["sdk/java/core/src/main/java/Foo.java"],
            runs=[
                {
                    "id": 100,
                    "head_sha": "b" * 40,
                    "status": "completed",
                    "conclusion": "success",
                    "updated_at": "2026-12-29T11:00:00Z",
                }
            ],
            now=now,
            root=ROOT,
        )
        self.assertTrue(res["needs_dispatch"])
        self.assertEqual("healthy", res["main_health"])
        self.assertFalse(res["escalate"])

    def test_automerge_four_states_and_fail_closed_on_api_error_or_empty(self) -> None:
        # API 错误或空结论一律 fail-closed 暂停普通 PR 自动合并
        api_err = MODULE.evaluate_automerge(api_status="error", pr_labels=[])
        self.assertFalse(api_err["allow_automerge"])
        self.assertEqual("unknown", api_err["main_health"])

        empty = MODULE.evaluate_automerge(latest_conclusion="", api_status="ok", pr_labels=[])
        self.assertFalse(empty["allow_automerge"])
        self.assertEqual("unknown", empty["main_health"])

        pending = MODULE.evaluate_automerge(main_health="pending", api_status="ok", pr_labels=[])
        self.assertFalse(pending["allow_automerge"])
        self.assertEqual("pending", pending["main_health"])

        # 最新运行进行中且上次成功 -> 严格串行健康保护判定为 pending 并暂停普通自动合并
        state_active_after_ok, _ = MODULE.classify_main_health(
            [
                {"id": 2, "status": "in_progress", "conclusion": None},
                {"id": 1, "status": "completed", "conclusion": "success"},
            ],
            api_ok=True,
        )
        self.assertEqual("pending", state_active_after_ok)
        self.assertFalse(
            MODULE.evaluate_automerge(main_health=state_active_after_ok, pr_labels=[])["allow_automerge"]
        )

        red_normal = MODULE.evaluate_automerge(main_health="red", pr_labels=["area/backend"])
        self.assertFalse(red_normal["allow_automerge"])

        red_recovery = MODULE.evaluate_automerge(main_health="red", pr_labels=["fix-main"])
        self.assertTrue(red_recovery["allow_automerge"])
        self.assertTrue(red_recovery["is_recovery"])

        healthy = MODULE.evaluate_automerge(main_health="healthy", pr_labels=[])
        self.assertTrue(healthy["allow_automerge"])

    def test_selects_only_non_recovery_automerge_prs_to_revoke_on_red_main(self) -> None:
        prs = [
            {"number": 10, "base": {"ref": "main"}, "auto_merge": {"merge_method": "squash"}, "labels": [{"name": "area/ci"}]},
            {"number": 11, "base": {"ref": "main"}, "auto_merge": {"merge_method": "squash"}, "labels": [{"name": "fix-main"}]},
            {"number": 12, "base": {"ref": "main"}, "auto_merge": None, "labels": []},
            {"number": 13, "base": {"ref": "other"}, "auto_merge": {"merge_method": "squash"}, "labels": []},
        ]
        self.assertEqual([10], MODULE.select_prs_to_revoke_automerge(prs))


if __name__ == "__main__":
    unittest.main()
