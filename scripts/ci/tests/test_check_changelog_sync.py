# 用途：验证 Changelog 同步检查支持 CHANGELOG.md 与无冲突片段文件 docs/changelog.d/<slug>.md。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_changelog_sync.py。
from __future__ import annotations

import importlib.util
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "check-changelog-sync.py"
SPEC = importlib.util.spec_from_file_location("check_changelog_sync", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class CheckChangelogSyncTest(unittest.TestCase):
    def test_accepts_root_changelog(self) -> None:
        self.assertTrue(MODULE.has_release_changelog_entry({"pom.xml", "CHANGELOG.md"}))

    def test_accepts_per_pr_changelog_fragment(self) -> None:
        self.assertTrue(
            MODULE.has_release_changelog_entry(
                {"pom.xml", "docs/changelog.d/2026-12-24-ci-speedup.md"}
            )
        )

    def test_rejects_readme_only_or_non_markdown_fragment(self) -> None:
        self.assertFalse(
            MODULE.has_release_changelog_entry({"pom.xml", "docs/changelog.d/README.md"})
        )
        self.assertFalse(
            MODULE.has_release_changelog_entry({"pom.xml", "docs/changelog.d/note.txt"})
        )
        self.assertFalse(MODULE.has_release_changelog_entry({"pom.xml"}))


if __name__ == "__main__":
    unittest.main()
