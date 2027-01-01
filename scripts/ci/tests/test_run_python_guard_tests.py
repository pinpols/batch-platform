#!/usr/bin/env python3
# 用途：验证 run-python-guard-tests.py 的自动发现、去重排除、并行执行与失败阻断契约。
# 用法：python3 -m unittest scripts/ci/tests/test_run_python_guard_tests.py

from __future__ import annotations

import importlib.util
from pathlib import Path
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "run-python-guard-tests.py"
SPEC = importlib.util.spec_from_file_location("run_python_guard_tests", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class RunPythonGuardTestsTest(unittest.TestCase):
    def test_discovers_and_excludes_deduplicated_files(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ci_tests = root / "scripts/ci/tests"
            local_tests = root / "scripts/local/tests"
            ci_tests.mkdir(parents=True)
            local_tests.mkdir(parents=True)
            (ci_tests / "test_alpha.py").write_text("import unittest\n", encoding="utf-8")
            (ci_tests / "test_beta.py").write_text("import unittest\n", encoding="utf-8")
            (ci_tests / "test_openapi_skip_reason_cutover.py").write_text("import unittest\n", encoding="utf-8")
            (local_tests / "test_extra.py").write_text("import unittest\n", encoding="utf-8")

            discovered = MODULE.discover_test_files(
                root=root,
                extra_includes=["scripts/local/tests/test_extra.py"],
                excludes={"scripts/ci/tests/test_beta.py"},
                skip_oasdiff_if_missing=False,
                always_skip_oasdiff=True,
            )
            self.assertEqual(
                discovered,
                ["scripts/ci/tests/test_alpha.py", "scripts/local/tests/test_extra.py"],
            )

    def test_parallel_execution_reports_pass_and_fails_closed_on_error(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ci_tests = root / "scripts/ci/tests"
            ci_tests.mkdir(parents=True)
            (ci_tests / "test_ok.py").write_text(
                "import unittest\nclass T(unittest.TestCase):\n    def test_a(self): self.assertTrue(True)\n",
                encoding="utf-8",
            )
            (ci_tests / "test_bad.py").write_text(
                "import unittest\nclass T(unittest.TestCase):\n    def test_b(self): self.assertTrue(False)\n",
                encoding="utf-8",
            )

            rc_ok = MODULE.main(["--root", str(root), "--jobs", "2", "--exclude", "test_bad.py"])
            self.assertEqual(rc_ok, 0)

            rc_fail = MODULE.main(["--root", str(root), "--jobs", "2"])
            self.assertEqual(rc_fail, 1)

    def test_fails_closed_when_zero_files_discovered(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "scripts/ci/tests").mkdir(parents=True)
            rc = MODULE.main(["--root", str(root), "--jobs", "2"])
            self.assertEqual(rc, 1)


if __name__ == "__main__":
    unittest.main()
