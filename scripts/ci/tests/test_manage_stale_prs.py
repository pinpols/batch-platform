# 用途：验证陈旧 PR 判定逻辑（豁免、打标、恢复、超时关闭）。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_manage_stale_prs.py。
from __future__ import annotations

import datetime as dt
import importlib.util
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "manage-stale-prs.py"
SPEC = importlib.util.spec_from_file_location("manage_stale_prs", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class ManageStalePrsTest(unittest.TestCase):
    def setUp(self) -> None:
        self.now = dt.datetime(2026, 12, 24, 4, 0, tzinfo=dt.timezone.utc)

    def test_exempt_label_never_marked(self) -> None:
        pr = {
            "updated_at": "2026-10-01T00:00:00Z",
            "labels": [{"name": "keep-open"}],
        }
        self.assertEqual("exempt", MODULE.decide_stale_action(pr, self.now))

    def test_marks_stale_after_threshold(self) -> None:
        pr = {
            "updated_at": "2026-12-09T00:00:00Z",
            "labels": [],
        }
        self.assertEqual("mark_stale", MODULE.decide_stale_action(pr, self.now))

    def test_unmarks_stale_when_recently_updated(self) -> None:
        pr = {
            "updated_at": "2026-12-23T00:00:00Z",
            "labels": [{"name": "stale"}],
        }
        self.assertEqual("unmark", MODULE.decide_stale_action(pr, self.now))

    def test_closes_after_stale_plus_close_window(self) -> None:
        pr = {
            "updated_at": "2026-11-20T00:00:00Z",
            "labels": [{"name": "stale"}],
        }
        self.assertEqual("close", MODULE.decide_stale_action(pr, self.now))


if __name__ == "__main__":
    unittest.main()
