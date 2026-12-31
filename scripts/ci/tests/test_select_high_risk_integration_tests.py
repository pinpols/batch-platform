# 用途：验证高风险 PR 集成测试增量选测器能够提前命中 #1693 历史迁移与 Mapper 集成测试。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_select_high_risk_integration_tests.py。
from __future__ import annotations

import importlib.util
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = Path(__file__).resolve().parents[1] / "select-high-risk-integration-tests.py"
SPEC = importlib.util.spec_from_file_location("select_high_risk_integration_tests", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class SelectHighRiskIntegrationTestsTest(unittest.TestCase):
    """验证 L1 不扩跑、L2/L3 与迁移/Mapper 变更自动命中历史漏检集成测试。"""

    def test_l1_ordinary_change_adds_no_extra_its(self) -> None:
        selected = MODULE.select_high_risk_its(
            root=ROOT,
            shard="a",
            risk_tier="L1",
            db_contract_required=False,
            paths=["batch-console-api/src/main/java/example/OrdinaryService.java"],
        )
        self.assertEqual({}, selected)

    def test_migration_and_db_script_change_selects_platform_migration_it(self) -> None:
        selected = MODULE.select_high_risk_its(
            root=ROOT,
            shard="a",
            risk_tier="L3",
            db_contract_required=True,
            paths=["scripts/db/wipe-tenants.sql"],
        )
        self.assertIn("batch-orchestrator", selected)
        self.assertIn(
            "LocalFlywayPlatformMigrationsIntegrationTest",
            selected["batch-orchestrator"],
        )
        self.assertIn(
            "BatchDaySqlMigrationsIntegrationTest",
            selected["batch-orchestrator"],
        )

    def test_mapper_xml_change_selects_job_monitoring_policy_mapper_it(self) -> None:
        selected = MODULE.select_high_risk_its(
            root=ROOT,
            shard="b2-console",
            risk_tier="L3",
            db_contract_required=True,
            paths=["batch-console-api/src/main/resources/mapper/JobDefinitionMapper.xml"],
        )
        self.assertIn("batch-console-api", selected)
        self.assertIn(
            "JobMonitoringPolicyMapperIntegrationTest",
            selected["batch-console-api"],
        )

    def test_run_pr_coverage_integration_propagates_selector_failure(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bad_selector = Path(tmp) / "fail_selector.py"
            bad_selector.write_text("import sys; sys.exit(42)\n", encoding="utf-8")
            proc = subprocess.run(
                ["bash", str(ROOT / "scripts/ci/run-pr-coverage-integration.sh"), "a", "--list"],
                env={
                    **os.environ,
                    "CHANGE_RISK_TIER": "L3",
                    "DB_CONTRACT_REQUIRED": "true",
                    "HIGH_RISK_IT_SELECTOR": str(bad_selector),
                },
                capture_output=True,
                text=True,
            )
            self.assertEqual(42, proc.returncode)

    def test_atomic_datasource_and_executor_change_selects_atomic_integration_tests(self) -> None:
        selected = MODULE.select_high_risk_its(
            root=ROOT,
            shard="b2-workers",
            risk_tier="L2",
            db_contract_required=False,
            paths=[
                "batch-worker/atomic/src/main/java/io/github/pinpols/batch/worker/atomic/config/AtomicPlatformDataSourceConfiguration.java"
            ],
            already_scheduled={"BatchWorkerAtomicApplicationIntegrationTest"},
        )
        self.assertIn("batch-worker/atomic", selected)
        for cls in (
            "BatchWorkerAtomicEndToEndIntegrationTest",
            "SqlTaskExecutorIntegrationTest",
            "StoredProcHardeningIntegrationTest",
        ):
            self.assertIn(cls, selected["batch-worker/atomic"])


if __name__ == "__main__":
    unittest.main()
