# 用途：验证 docs/changelog.d/*.md 碎片汇总至 CHANGELOG.md 与清理行为。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_assemble_changelog_fragments.py。
from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "assemble-changelog-fragments.py"
SPEC = importlib.util.spec_from_file_location("assemble_changelog_fragments", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class AssembleChangelogFragmentsTest(unittest.TestCase):
    def test_assembles_fragments_into_target_version_and_removes_files(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            changelog = root / "CHANGELOG.md"
            changelog.write_text(
                "# 变更日志\n\n## [Unreleased]\n\n---\n\n## [1.2.0] - 2026-12-24\n\n### Changed\n- 既有条目\n",
                encoding="utf-8",
            )
            frag_dir = root / "docs" / "changelog.d"
            frag_dir.mkdir(parents=True)
            (frag_dir / "README.md").write_text("# 说明\n", encoding="utf-8")
            (frag_dir / "01-feature.md").write_text(
                "### Added\n- 新增碎片功能\n", encoding="utf-8"
            )
            (frag_dir / "02-fix.md").write_text(
                "### Fixed\n- 修复并发问题\n", encoding="utf-8"
            )

            manifest = root / "consumed.txt"
            assembled = MODULE.assemble_fragments(root, version="1.2.0", manifest_out=manifest)
            self.assertEqual(2, len(assembled))
            updated = changelog.read_text(encoding="utf-8")
            self.assertIn("### Added\n- 新增碎片功能", updated)
            self.assertIn("### Fixed\n- 修复并发问题", updated)
            self.assertEqual(
                ["docs/changelog.d/01-feature.md", "docs/changelog.d/02-fix.md"],
                manifest.read_text(encoding="utf-8").splitlines(),
            )
            self.assertTrue((frag_dir / "README.md").is_file())

    def test_untyped_fragment_defaults_to_changed(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            changelog = root / "CHANGELOG.md"
            changelog.write_text("# 变更日志\n\n## [Unreleased]\n\n---\n", encoding="utf-8")
            frag_dir = root / "docs" / "changelog.d"
            frag_dir.mkdir(parents=True)
            frag = frag_dir / "plain.md"
            frag.write_text("无标题的普通改动说明\n", encoding="utf-8")

            assembled = MODULE.assemble_fragments(root, version=None)
            self.assertEqual(1, len(assembled))
            self.assertTrue(frag.is_file())
            self.assertIn("### Changed\n- 无标题的普通改动说明", changelog.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
