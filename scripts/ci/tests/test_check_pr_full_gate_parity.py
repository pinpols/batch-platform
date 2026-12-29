# 用途：验证 PR Gate 与 Full CI Gate 覆盖差异矩阵守卫与真实分片归属校验的正反例。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_pr_full_gate_parity.py。
from __future__ import annotations

import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "check-pr-full-gate-parity.py"
SPEC = importlib.util.spec_from_file_location("check_pr_full_gate_parity", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class CheckPrFullGateParityTest(unittest.TestCase):
    """验证当前仓库覆盖矩阵通过，以及未登记作业、丢文件或错误分片归属会被拦截。"""

    def test_current_repo_matrix_passes(self) -> None:
        repo_root = Path(__file__).resolve().parents[3]
        self.assertEqual([], MODULE.validate_parity(repo_root))

    def test_detects_unregistered_full_job_and_wrong_shard_ownership(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / ".github/workflows").mkdir(parents=True)
            (root / "docs/governance").mkdir(parents=True)
            (root / "scripts/ci/test-shards").mkdir(parents=True)
            (root / "batch-orchestrator/src/test/java").mkdir(parents=True)
            (root / "batch-orchestrator/src/test/java/RealMigrationIntegrationTest.java").write_text(
                "class RealMigrationIntegrationTest {}",
                encoding="utf-8",
            )
            (root / "scripts/ci/test-shards/heavy.txt").write_text(
                "OtherHeavyIntegrationTest\n",
                encoding="utf-8",
            )
            (root / ".github/workflows/full-ci-gate.yml").write_text(
                "jobs:\n"
                "  unit-it-a-heavy:\n"
                "    runs-on: ubuntu-latest\n"
                "    steps:\n"
                "      - run: |\n"
                "          heavy=$(paste -sd, scripts/ci/test-shards/heavy.txt)\n"
                "          ./mvnw verify -pl batch-orchestrator -Dtest=\"$heavy\" -DskipITs=false\n"
                "  brand-new-job:\n"
                "    runs-on: ubuntu-latest\n",
                encoding="utf-8",
            )
            (root / ".github/workflows/pr-gate.yml").write_text(
                "jobs:\n  unit-it-a:\n    runs-on: ubuntu-latest\n",
                encoding="utf-8",
            )
            (root / "docs/governance/ci-gate-coverage-matrix.json").write_text(
                json.dumps(
                    {
                        "full_gate_jobs": {
                            "unit-it-a-heavy": {
                                "pr_coverage": "full-only",
                                "pr_jobs": ["unit-it-a"],
                                "rationale": "编排重型集成测试分片。",
                            }
                        },
                        "historical_regression_tests": [
                            {
                                "class": "RealMigrationIntegrationTest",
                                "path": "batch-orchestrator/src/test/java/RealMigrationIntegrationTest.java",
                                "shard_job": "unit-it-a-heavy",
                            }
                        ],
                    }
                ),
                encoding="utf-8",
            )

            errors = MODULE.validate_parity(root)
            self.assertTrue(any("brand-new-job" in e for e in errors))
            self.assertTrue(any("未列在 shard_job 'unit-it-a-heavy' 的白名单" in e for e in errors))


if __name__ == "__main__":
    unittest.main()
