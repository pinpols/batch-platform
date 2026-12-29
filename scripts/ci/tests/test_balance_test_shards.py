# 用途：验证 Surefire/Failsafe 历史耗时分片均衡与 P95 预算判定。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_balance_test_shards.py。
from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "balance-test-shards.py"
SPEC = importlib.util.spec_from_file_location("balance_test_shards", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class BalanceTestShardsTest(unittest.TestCase):
    """覆盖 JUnit XML 解析、LPT 均衡分配与 P95 预算超限告警。"""

    def test_lpt_balances_uneven_suites_and_checks_budget(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            suites = [
                ("SlowAlphaTest", "120.0", "10"),
                ("SlowBetaTest", "110.0", "8"),
                ("MidGammaTest", "60.0", "6"),
                ("MidDeltaTest", "50.0", "5"),
                ("FastEpsTest", "10.0", "2"),
            ]
            for cls_name, secs, count in suites:
                (root / f"TEST-{cls_name}.xml").write_text(
                    f'<testsuite name="{cls_name}" tests="{count}" time="{secs}"/>',
                    encoding="utf-8",
                )
            timings = MODULE.collect_suite_timings(root)
            report = MODULE.evaluate_balance(timings, shard_count=2, budget_profile="pr-normal")
            self.assertEqual(5, report["total_classes"])
            self.assertTrue(report["within_budget"])
            self.assertLessEqual(report["imbalance_ratio"], 1.1)

    def test_flags_budget_exceeded(self) -> None:
        timings = [{"name": "HugeIT", "seconds": 600.0, "tests": 20, "source": "TEST-HugeIT.xml"}]
        report = MODULE.evaluate_balance(timings, shard_count=2, budget_profile="pr-normal")
        self.assertFalse(report["within_budget"])


if __name__ == "__main__":
    unittest.main()
