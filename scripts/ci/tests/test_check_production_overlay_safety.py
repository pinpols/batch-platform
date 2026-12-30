#!/usr/bin/env python3
# 用途：验证生产覆盖安全门禁对垃圾回收器选择与已移除选项的拦截。
# 用法：python3 -m unittest scripts/ci/tests/test_check_production_overlay_safety.py
"""验证 check-production-overlay-safety.py 的 GC 校验与 JDK 24+ ZGenerational 防回归。"""

import importlib.util
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
MODULE_PATH = ROOT / "scripts/ci/check-production-overlay-safety.py"
SPEC = importlib.util.spec_from_file_location("check_production_overlay_safety", MODULE_PATH)
MOD = importlib.util.module_from_spec(SPEC)
assert SPEC is not None and SPEC.loader is not None
SPEC.loader.exec_module(MOD)


class CheckProductionOverlaySafetyTest(unittest.TestCase):
    def _base_values(self) -> dict:
        return {
            "javaOpts": "-XX:+UseContainerSupport -XX:+UseCompactObjectHeaders",
            "consoleApi": {"javaOptsExtra": "-XX:+UseG1GC"},
            "trigger": {"javaOptsExtra": "-XX:+UseG1GC"},
            "orchestrator": {"javaOptsExtra": "-XX:+UseZGC"},
            "workerImport": {"javaOptsExtra": "-XX:+UseG1GC"},
            "workerExport": {"javaOptsExtra": "-XX:+UseG1GC"},
            "workerProcess": {"javaOptsExtra": "-XX:+UseG1GC"},
            "workerAtomic": {"javaOptsExtra": "-XX:+UseG1GC"},
            "workerDispatch": {"javaOptsExtra": "-XX:+UseG1GC"},
        }

    def test_accepts_jdk25_zgc_and_compact_object_headers(self) -> None:
        errors: list[str] = []
        MOD.validate_gc_configuration("prod", self._base_values(), errors)
        self.assertEqual(errors, [])

    def test_rejects_removed_zgenerational_in_service_and_common_opts(self) -> None:
        values = self._base_values()
        values["orchestrator"]["javaOptsExtra"] = "-XX:+UseZGC -XX:+ZGenerational"
        errors: list[str] = []
        MOD.validate_gc_configuration("prod", values, errors)
        self.assertTrue(any("ZGenerational" in err for err in errors), errors)

        values2 = self._base_values()
        values2["javaOpts"] += " -XX:+ZGenerational"
        errors2: list[str] = []
        MOD.validate_gc_configuration("prod", values2, errors2)
        self.assertTrue(any("ZGenerational" in err for err in errors2), errors2)

    def test_rejects_obsolete_security_egd_option(self) -> None:
        values = self._base_values()
        values["javaOpts"] += " -Djava.security.egd=file:/dev/./urandom"
        errors: list[str] = []
        MOD.validate_gc_configuration("prod", values, errors)
        self.assertTrue(any("java.security.egd" in err for err in errors), errors)


if __name__ == "__main__":
    unittest.main()
