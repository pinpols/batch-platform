#!/usr/bin/env python3
# 用途：验证 Full CI 复用 PR Gate 判定脚本的正反例与 fail-closed 边界。
# 用法：python3 -m unittest scripts/ci/tests/test_resolve_full_ci_pr_reuse.py。
"""测试 resolve-full-ci-pr-reuse.py 的等价性校验与安全降级行为。"""

from __future__ import annotations

from datetime import datetime, timedelta, timezone
import importlib.util
from pathlib import Path
import unittest


SCRIPT = Path(__file__).parents[1] / "resolve-full-ci-pr-reuse.py"
SPEC = importlib.util.spec_from_file_location("resolve_full_ci_pr_reuse", SCRIPT)
assert SPEC and SPEC.loader
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class ResolveFullCiPrReuseTest(unittest.TestCase):

    def setUp(self) -> None:
        self.now = datetime(2026, 12, 24, 4, 0, 0, tzinfo=timezone.utc)
        self.recent = (self.now - timedelta(minutes=20)).isoformat().replace("+00:00", "Z")

    def _mock_fetcher(self, *, base_sha="base111", gov_conclusion="success", updated_at=None):
        ts = updated_at or self.recent

        def fetch(endpoint: str):
            if endpoint.endswith("/pulls"):
                return [
                    {
                        "number": 1651,
                        "merged_at": ts,
                        "merge_commit_sha": "merge222",
                        "base": {"ref": "main", "sha": base_sha},
                        "head": {"sha": "head333"},
                    }
                ]
            if "workflow_runs" in endpoint or "/runs?" in endpoint:
                return {
                    "workflow_runs": [
                        {"id": 999, "status": "completed", "conclusion": "success", "updated_at": ts}
                    ]
                }
            if "/jobs?" in endpoint:
                return {
                    "jobs": [
                        {"name": "Unit & IT / 08 Java Arch & Conventions", "conclusion": gov_conclusion}
                    ]
                }
            raise AssertionError(f"unexpected endpoint: {endpoint}")

        return fetch

    def test_reuses_java_governance_when_pr_gate_succeeded_on_exact_base(self) -> None:
        result = MODULE.evaluate_pr_reuse(
            event_name="push",
            head_sha="merge222",
            before_sha="base111",
            repo="pinpols/file-batch-system",
            now_utc=self.now,
            api_fetcher=self._mock_fetcher(),
        )
        self.assertEqual(result["skip-java-governance"], "true")

    def test_does_not_reuse_when_pr_gate_job_was_skipped(self) -> None:
        result = MODULE.evaluate_pr_reuse(
            event_name="push",
            head_sha="merge222",
            before_sha="base111",
            repo="pinpols/file-batch-system",
            now_utc=self.now,
            api_fetcher=self._mock_fetcher(gov_conclusion="skipped"),
        )
        self.assertEqual(result["skip-java-governance"], "false")

    def test_does_not_reuse_when_base_sha_drifted(self) -> None:
        result = MODULE.evaluate_pr_reuse(
            event_name="push",
            head_sha="merge222",
            before_sha="other999",
            repo="pinpols/file-batch-system",
            now_utc=self.now,
            api_fetcher=self._mock_fetcher(base_sha="base111"),
        )
        self.assertEqual(result["skip-java-governance"], "false")
        self.assertEqual(result["reason"], "base-sha-drifted-since-pr")

    def test_never_reuses_on_schedule(self) -> None:
        result = MODULE.evaluate_pr_reuse(
            event_name="schedule",
            head_sha="merge222",
            before_sha="base111",
            repo="pinpols/file-batch-system",
            now_utc=self.now,
            api_fetcher=self._mock_fetcher(),
        )
        self.assertEqual(result["skip-java-governance"], "false")
        self.assertEqual(result["reason"], "schedule-always-full")

    def test_fails_closed_on_api_error(self) -> None:
        def boom(_endpoint: str):
            raise RuntimeError("rate limit")

        result = MODULE.evaluate_pr_reuse(
            event_name="push",
            head_sha="merge222",
            before_sha="base111",
            repo="pinpols/file-batch-system",
            now_utc=self.now,
            api_fetcher=boom,
        )
        self.assertEqual(result["skip-java-governance"], "false")


if __name__ == "__main__":
    unittest.main()
