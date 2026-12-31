# 用途：验证变更范围分类与测试分片路由。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_detect_change_scope.py。
from __future__ import annotations

import importlib.util
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "detect-change-scope.py"
SPEC = importlib.util.spec_from_file_location("detect_change_scope", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class DetectChangeScopeTest(unittest.TestCase):
    def test_governance_runner_and_inventory_checker_require_governance(self) -> None:
        paths = [
            "scripts/ci/run-java-governance-tests.sh",
            "scripts/ci/check-java-governance-test-coverage.py",
        ]
        for path in paths:
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                self.assertTrue(result["governance"])
                self.assertIn("governance", result)
                self.assertFalse(result["docs-only"])

    def test_shared_build_action_requires_governance(self) -> None:
        result = MODULE.classify_paths([".github/actions/setup-build-env/action.yml"])
        self.assertTrue(result["governance"])
        self.assertFalse(result["workflow-only"])

    def test_maven_mirror_settings_require_only_worker_shard(self) -> None:
        result = MODULE.classify_paths([".github/ci-maven-settings.xml"])
        self.assertTrue(result["ci"])
        self.assertFalse(result["unknown"])
        self.assertEqual(
            {"unit-b2-workers-required"},
            {shard for shard in MODULE.UNIT_SHARD_NAMES if result[shard]},
        )

    def test_quality_rule_xml_triggers_java_static_gate(self) -> None:
        for path in ("config/quality/pmd-ruleset.xml", "config/quality/spotbugs-npe-filter.xml"):
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                self.assertTrue(result["java"])
                self.assertTrue(result["ci"])
                self.assertTrue(result["config"])
                self.assertFalse(result["unknown"])
                self.assertFalse(result["unit-required"])

    def test_quality_directory_readme_remains_docs_only(self) -> None:
        result = MODULE.classify_paths(["config/quality/README.md"])
        self.assertTrue(result["docs-only"])
        self.assertFalse(result["java"])
        self.assertFalse(result["ci"])

    def test_shell_entrypoints_outside_scripts_still_run_script_guards(self) -> None:
        for path in ("deploy/docker/entrypoint.sh", "docs/api/sdk-contract-fixtures/validate.sh", "sdk/python/scripts/run-contract.sh"):
            with self.subTest(path=path):
                self.assertTrue(MODULE.classify_paths([path])["scripts"])

    def test_contract_policy_is_not_docs_only(self) -> None:
        result = MODULE.classify_paths(["docs/governance/java-contract-governance.json"])
        self.assertTrue(result["ci"])
        self.assertFalse(result["docs-only"])

    def test_machine_readable_governance_files_route_to_ci(self) -> None:
        paths = [
            "docs/governance/baseline-expansion-approvals.json",
            "docs/governance/soft-gates.json",
            "docs/governance/application-governance-contract.yaml",
            "docs/governance/direct-config-key-access-baseline.txt",
            "docs/governance/test-conventions-baseline.txt",
        ]

        for path in paths:
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                self.assertTrue(result["ci"])
                self.assertFalse(result["docs-only"])

    def test_governance_explanatory_markdown_remains_docs_only(self) -> None:
        result = MODULE.classify_paths(["docs/governance/README.md"])

        self.assertTrue(result["docs-only"])
        self.assertFalse(result["ci"])

    def test_docs_only_has_no_code_scope(self) -> None:
        result = MODULE.classify_paths(["docs/runbook/ci.md", "CHANGELOG.md"])

        self.assertTrue(result["docs-only"])
        self.assertFalse(result["unit-required"])
        self.assertEqual(["docs"], result["scopes"])
        self.assertFalse(result["java"])

    def test_java_sql_sdk_and_ci_are_reported_independently(self) -> None:
        result = MODULE.classify_paths(
            [
                "batch-orchestrator/src/main/java/example/Job.java",
                "db/migration/V1__job.sql",
                "sdk/python/src/batch_sdk/client.py",
                ".github/workflows/pr-gate.yml",
            ]
        )

        self.assertFalse(result["docs-only"])
        self.assertTrue(result["java"])
        self.assertTrue(result["sql"])
        self.assertTrue(result["database"])
        self.assertTrue(result["sdk"])
        self.assertTrue(result["ci"])
        self.assertTrue(result["unit-required"])

    def test_ci_only_change_skips_maven_unit_but_keeps_ci_scope(self) -> None:
        result = MODULE.classify_paths([".github/workflows/pr-gate.yml"])

        self.assertFalse(result["docs-only"])
        self.assertFalse(result["unit-required"])
        self.assertTrue(result["ci"])

    def test_coverage_runner_and_checker_changes_require_all_unit_shards(self) -> None:
        for path in ("scripts/ci/run-pr-coverage-integration.sh", "scripts/ci/check-diff-coverage.py"):
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                for name in MODULE.UNIT_SHARD_NAMES:
                    self.assertTrue(result[name], name)

    def test_shard_execution_contract_changes_require_all_unit_shards(self) -> None:
        for path in (
            "scripts/ci/check-shard-test-execution.py",
            "scripts/ci/shard-critical-tests.json",
            "scripts/ci/shard-test-exemptions.json",
        ):
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                self.assertTrue(result["unit-required"])
                self.assertTrue(all(result[name] for name in MODULE.UNIT_SHARD_NAMES))

    def test_sdk_test_capture_and_workflow_require_sdk_checks(self) -> None:
        for path in ("scripts/ci/capture-sdk-test.sh", "scripts/ci/report-sdk-test-summary.py",
                     ".github/workflows/sdk-contract-parity.yml"):
            with self.subTest(path=path):
                self.assertTrue(MODULE.classify_paths([path])["sdk"])

    def test_known_root_tool_configs_skip_maven_unit(self) -> None:
        result = MODULE.classify_paths([".nvmrc", ".node-version", "qodana.yaml"])

        self.assertTrue(result["config"])
        self.assertFalse(result["unknown"])
        self.assertFalse(result["unit-required"])
        self.assertFalse(result["docs-only"])

    def test_module_test_source_is_marked_as_test_and_unit_scope(self) -> None:
        result = MODULE.classify_paths(["batch-trigger/src/test/java/example/TriggerTest.java"])

        self.assertTrue(result["tests"])
        self.assertTrue(result["unit-required"])
        self.assertTrue(result["unit-b1-required"])
        self.assertFalse(result["unit-a-required"])
        self.assertFalse(result["unit-b2-workers-required"])
        self.assertFalse(result["unit-b2-console-required"])

    def test_leaf_module_only_selects_its_unit_shard(self) -> None:
        result = MODULE.classify_paths(
            ["batch-console-api/src/main/java/example/ConsoleService.java"]
        )

        self.assertTrue(result["unit-required"])
        self.assertTrue(result["unit-b2-console-required"])
        self.assertFalse(result["unit-a-required"])
        self.assertFalse(result["unit-b1-required"])
        self.assertFalse(result["unit-b2-workers-required"])

    def test_worker_core_selects_all_worker_shards(self) -> None:
        result = MODULE.classify_paths(
            ["batch-worker/core/src/main/java/example/WorkerRuntime.java"]
        )

        self.assertTrue(result["unit-a-required"])
        self.assertTrue(result["unit-b1-required"])
        self.assertTrue(result["unit-b2-workers-required"])
        self.assertFalse(result["unit-b2-console-required"])

    def test_shared_module_selects_every_unit_shard(self) -> None:
        result = MODULE.classify_paths(
            ["batch-common/src/main/java/example/SharedContract.java"]
        )

        for shard in MODULE.UNIT_SHARD_NAMES:
            self.assertTrue(result[shard])

    def test_e2e_source_relies_on_compile_and_post_merge_e2e(self) -> None:
        result = MODULE.classify_paths(
            ["batch-e2e-tests/src/test/java/example/FlowE2eIT.java"]
        )

        self.assertTrue(result["java"])
        self.assertTrue(result["tests"])
        self.assertFalse(result["unit-required"])
        for shard in MODULE.UNIT_SHARD_NAMES:
            self.assertFalse(result[shard])

    def test_openapi_is_api_and_triggers_console_shard(self) -> None:
        result = MODULE.classify_paths(["docs/api/console-api.openapi.yaml"])

        self.assertFalse(result["docs-only"])
        self.assertTrue(result["unit-required"])
        self.assertTrue(result["unit-b2-console-required"])
        self.assertTrue(result["docs"])
        self.assertTrue(result["api"])

    def test_console_contract_dto_triggers_api_scope(self) -> None:
        for path in (
            "batch-console-api/src/main/java/io/github/pinpols/batch/console/application/contract/request/job/JobRequest.java",
            "batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/rbac/application/contract/response/TenantResponse.java",
        ):
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                self.assertTrue(result["api"])
                self.assertTrue(result["unit-b2-console-required"])

    def test_business_sql_and_seed_require_all_unit_shards(self) -> None:
        for path in ("scripts/db/business/001-biz.sql", "scripts/db/test-seed/seed.sql"):
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                self.assertTrue(result["database"])
                self.assertTrue(all(result[name] for name in MODULE.UNIT_SHARD_NAMES))

    def test_excel_test_fixture_is_test_scope_and_triggers_console_shard(self) -> None:
        result = MODULE.classify_paths(
            ["test-data/tenant-config-packages/ta-tenant-config-package-test.xlsx"]
        )

        self.assertFalse(result["docs"])
        self.assertTrue(result["tests"])
        self.assertFalse(result["docs-only"])
        self.assertTrue(result["unit-required"])
        self.assertTrue(result["unit-b2-console-required"])

    def test_shared_sim_fixtures_are_test_scope(self) -> None:
        for path in ("test-data/sim/probe.sql", "test-data/sim/probe.json"):
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                self.assertTrue(result["tests"])
                self.assertFalse(result["docs"])
                self.assertFalse(result["docs-only"])
                self.assertFalse(result["unknown"])

    def test_unknown_files_fail_closed(self) -> None:
        result = MODULE.classify_paths(["some-new-root-format.bin"])

        self.assertFalse(result["docs-only"])
        self.assertTrue(result["unit-required"])
        self.assertTrue(result["unknown"])
        for shard in MODULE.UNIT_SHARD_NAMES:
            self.assertTrue(result[shard])

    def test_non_pull_request_falls_back_to_full_scope(self) -> None:
        result = MODULE.full_result()

        self.assertFalse(result["docs-only"])
        self.assertTrue(result["java"])
        self.assertTrue(result["sql"])
        self.assertTrue(result["sdk"])
        self.assertFalse(result["unknown"])
        for shard in MODULE.UNIT_SHARD_NAMES:
            self.assertTrue(result[shard])

    def test_workflow_change_is_ci_and_requires_static_checks(self) -> None:
        result = MODULE.classify_paths([".github/workflows/full-ci-gate.yml"])

        self.assertTrue(result["ci"])
        self.assertFalse(result["unit-required"])
        self.assertFalse(result["docs-only"])

    def test_workflow_only_change_narrows_java_analysis_scope(self) -> None:
        result = MODULE.classify_paths([".github/workflows/sdk-release-validation.yml"])

        self.assertTrue(result["ci"])
        self.assertTrue(result["workflow-only"])
        self.assertFalse(result["ci-policy"])
        self.assertFalse(result["java"])
        self.assertFalse(result["java-main"])
        self.assertFalse(result["docs-only"])

    def test_ci_script_or_contract_change_enables_ci_policy(self) -> None:
        for path in (
            "scripts/ci/check-java-readability.py",
            "docs/governance/soft-gates.json",
            ".github/actions/setup-build-env/action.yml",
        ):
            with self.subTest(path=path):
                result = MODULE.classify_paths([path])
                self.assertTrue(result["ci"])
                self.assertTrue(result["ci-policy"])
                self.assertFalse(result["workflow-only"])

    def test_java_test_only_change_sets_java_but_not_java_main(self) -> None:
        result = MODULE.classify_paths(["batch-trigger/src/test/java/example/TriggerTest.java"])
        self.assertTrue(result["java"])
        self.assertTrue(result["tests"])
        self.assertFalse(result["java-main"])

    def test_java_main_change_sets_both_java_and_java_main(self) -> None:
        result = MODULE.classify_paths(["batch-trigger/src/main/java/example/TriggerService.java"])
        self.assertTrue(result["java"])
        self.assertTrue(result["java-main"])

    def test_unknown_and_full_fallback_enable_java_main_and_ci_policy(self) -> None:
        unknown = MODULE.classify_paths(["unexpected-root-file.xyz"])
        full = MODULE.full_result()
        for res in (unknown, full):
            self.assertTrue(res["java-main"])
            self.assertTrue(res["ci-policy"])

    def test_shared_action_change_is_not_workflow_only(self) -> None:
        result = MODULE.classify_paths(
            [
                ".github/workflows/pr-gate.yml",
                ".github/actions/setup-build-env/action.yml",
            ]
        )

        self.assertTrue(result["ci"])
        self.assertFalse(result["workflow-only"])

    def test_workflow_with_source_change_is_not_workflow_only(self) -> None:
        result = MODULE.classify_paths(
            [
                ".github/workflows/pr-gate.yml",
                "batch-common/src/main/java/io/github/pinpols/batch/common/enums/JobInstanceStatus.java",
            ]
        )

        self.assertTrue(result["java"])
        self.assertFalse(result["workflow-only"])

    def test_docs_change_is_not_workflow_only(self) -> None:
        result = MODULE.classify_paths(["docs/runbook/ci.md"])

        self.assertTrue(result["docs-only"])
        self.assertFalse(result["workflow-only"])

    def test_full_fallback_keeps_java_analysis_required(self) -> None:
        self.assertFalse(MODULE.full_result()["workflow-only"])

    def test_deployment_change_hits_config_docker_and_helm(self) -> None:
        result = MODULE.classify_paths(
            ["docker/worker/Dockerfile", "helm/batch-platform/values-prod.yaml"]
        )

        self.assertTrue(result["config"])
        self.assertTrue(result["docker"])
        self.assertTrue(result["helm"])
        self.assertFalse(result["docs-only"])

    def test_unclassified_file_cannot_be_docs_only(self) -> None:
        result = MODULE.classify_paths(["new-root-tool.txt", "docs/runbook/ci.md"])

        self.assertTrue(result["unknown"])
        self.assertTrue(result["unit-required"])
        self.assertFalse(result["docs-only"])
        self.assertEqual("L3", result["risk-tier"])
        self.assertTrue(result["disable-tia-pruning"])

    def test_risk_tier_l0_l1_l2_l3_escalation(self) -> None:
        l0 = MODULE.classify_paths(["docs/runbook/ci.md"])
        self.assertEqual("L0", l0["risk-tier"])
        self.assertFalse(l0["disable-tia-pruning"])

        l1 = MODULE.classify_paths(["batch-console-api/src/main/java/io/github/pinpols/batch/console/service/DemoService.java"])
        self.assertEqual("L1", l1["risk-tier"])
        self.assertFalse(l1["disable-tia-pruning"])

        l2 = MODULE.classify_paths(["batch-console-api/src/main/java/io/github/pinpols/batch/console/domain/job/mapper/JobMapper.java"])
        self.assertEqual("L2", l2["risk-tier"])
        self.assertTrue(l2["disable-tia-pruning"])
        self.assertTrue(l2["db-contract-required"])

        for l3_path in (
            "db/migration/V410__example.sql",
            "scripts/db/rollback-workflow-single-job-promotion.sql",
            "batch-console-api/src/main/resources/mapper/JobDefinitionMapper.xml",
            "batch-common/src/main/java/io/github/pinpols/batch/common/enums/JobStatus.java",
            "batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/lease/PartitionLeaseService.java",
        ):
            with self.subTest(path=l3_path):
                res = MODULE.classify_paths([l3_path])
                self.assertEqual("L3", res["risk-tier"])
                self.assertTrue(res["disable-tia-pruning"])

        rollback_sql = MODULE.classify_paths(["scripts/db/rollback-workflow-single-job-promotion.sql"])
        self.assertTrue(rollback_sql["db-contract-required"])
        self.assertTrue(rollback_sql["unit-a-required"])
        self.assertTrue(rollback_sql["unit-b2-console-required"])

    def test_atomic_datasource_and_sql_executor_changes_escalate_to_l2_and_e2e_guard(self) -> None:
        for path in (
            "batch-worker/atomic/src/main/java/io/github/pinpols/batch/worker/atomic/config/AtomicPlatformDataSourceConfiguration.java",
            "batch-worker/atomic/src/main/java/io/github/pinpols/batch/worker/atomic/runtime/AtomicExecutorProductionGuard.java",
            "batch-worker/atomic/src/main/java/io/github/pinpols/batch/worker/atomic/sql/SqlTaskExecutor.java",
            "batch-worker/atomic/src/main/java/io/github/pinpols/batch/worker/atomic/storedproc/StoredProcTaskExecutor.java",
            "batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/config/WorkerDataSourceSupport.java",
        ):
            with self.subTest(path=path):
                res = MODULE.classify_paths([path])
                self.assertEqual("L2", res["risk-tier"])
                self.assertTrue(res["disable-tia-pruning"])
                self.assertTrue(res["atomic-recovery-e2e-required"])
                self.assertTrue(res["unit-b2-workers-required"])

        ordinary = MODULE.classify_paths(
            ["batch-console-api/src/main/java/io/github/pinpols/batch/console/service/DemoService.java"]
        )
        self.assertFalse(ordinary["atomic-recovery-e2e-required"])


if __name__ == "__main__":
    unittest.main()
