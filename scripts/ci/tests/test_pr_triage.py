# 用途：验证 PR 标题规范校验、size/area 分类与单条汇总评论渲染。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_pr_triage.py。
from __future__ import annotations

import importlib.util
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "pr-triage.py"
SPEC = importlib.util.spec_from_file_location("pr_triage", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class PrTriageTest(unittest.TestCase):
    def test_validate_pr_title_accepts_conventional_and_revert(self) -> None:
        for title in (
            "feat(console): add export preview",
            "fix!: breaking fix",
            "perf(ci): split console shards",
            "release: prepare platform v1.0.1",
            'Revert "feat(console): add export preview"',
        ):
            ok, _ = MODULE.validate_pr_title(title)
            self.assertTrue(ok, title)

    def test_validate_pr_title_rejects_non_conventional(self) -> None:
        for title in ("", "update code", "feat:no-space", "unknown(ci): bad type"):
            ok, _ = MODULE.validate_pr_title(title)
            self.assertFalse(ok, title)

    def test_classify_size_and_area_labels(self) -> None:
        self.assertEqual("size/XS", MODULE.classify_size_label(10))
        self.assertEqual("size/S", MODULE.classify_size_label(120))
        self.assertEqual("size/M", MODULE.classify_size_label(450))
        self.assertEqual("size/L", MODULE.classify_size_label(900))
        self.assertEqual("size/XL", MODULE.classify_size_label(1500))

        areas = MODULE.classify_area_labels(
            [
                "batch-console-api/src/main/java/Foo.java",
                ".github/workflows/pr-gate.yml",
                "db/migration/V403__demo.sql",
            ]
        )
        self.assertEqual(["area/console", "area/db", "area/ci"], areas)

    def test_render_summary_includes_marker_and_xl_hint(self) -> None:
        body = MODULE.render_summary_comment(
            files_count=12,
            additions=900,
            deletions=300,
            size_label="size/XL",
            area_labels=["area/console", "area/ci"],
            precheck_markdown="- test precheck",
        )
        self.assertIn(MODULE.SUMMARY_MARKER, body)
        self.assertIn("拆分建议", body)
        self.assertIn("`area/console`, `area/ci`", body)
        self.assertIn("```text\n- test precheck\n```", body)

    def test_compute_target_labels_replaces_stale_size_and_area_labels(self) -> None:
        updated = MODULE.compute_target_labels(
            ["automerge", "size/XL", "area/db", "area/ci"],
            "size/S",
            ["area/ci", "area/docs"],
        )
        self.assertEqual(["automerge", "size/S", "area/ci", "area/docs"], updated)


if __name__ == "__main__":
    unittest.main()
