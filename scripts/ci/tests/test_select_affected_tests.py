#!/usr/bin/env python3
# 用途：验证 PR 变更选测器与高风险集成测试增量选测器的模块命中、异常传播与边界行为。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_select_affected_tests.py。
"""验证 PR 变更选测器与高风险集成测试增量选测器的模块命中、异常传播与边界行为。"""

from __future__ import annotations

import contextlib
import importlib.util
import io
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock
import os


ROOT = Path(__file__).resolve().parents[3]
# ───── test_select_affected_tests.py ─────

SCRIPT = Path(__file__).resolve().parents[1] / "select-affected-tests.py"


SPEC = importlib.util.spec_from_file_location("select_affected_tests", SCRIPT)


MODULE = importlib.util.module_from_spec(SPEC)


SPEC.loader.exec_module(MODULE)


class SelectAffectedTestsTest(unittest.TestCase):
    def test_source_inventory_excludes_ignored_backups_but_keeps_new_sources(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            subprocess.run(["git", "init", "-q", str(root)], check=True)
            (root / ".gitignore").write_text("logs/\nTracked.java\n", encoding="utf-8")
            paths = {
                "main": "module/src/main/java/example/Plugin.java",
                "test": "module/src/test/java/example/PluginTest.java",
                "old_main": "logs/old/src/main/java/example/Plugin.java",
                "old_test": "logs/old/src/test/java/example/PluginTest.java",
                "deleted": "module/src/main/java/example/Removed.java",
                "tracked_ignored": "module/src/main/java/example/Tracked.java",
            }
            for name in paths.values():
                source = root / name
                source.parent.mkdir(parents=True, exist_ok=True)
                source.write_text("package example; class Fixture {}\n", encoding="utf-8")
            subprocess.run(["git", "add", paths["deleted"]], cwd=root, check=True)
            subprocess.run(["git", "add", "-f", paths["tracked_ignored"]], cwd=root, check=True)
            (root / paths["deleted"]).unlink()
            with mock.patch.object(MODULE, "REPO_ROOT", root):
                self.assertEqual(
                    MODULE.all_main_files(), [root / paths["main"], root / paths["tracked_ignored"]]
                )
                self.assertEqual(MODULE.all_test_files(), [root / paths["test"]])

    def test_discovers_only_top_level_test_classes_and_keeps_fallback(self):
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "ExampleTest.java"
            source.write_text(
                'package example;\n// class FakeTest {}\n'
                'class FirstIT { String text = "class FakeIT {}"; class NestedTest {} }\n'
                'class SecondTest {}\n',
                encoding="utf-8",
            )
            self.assertEqual(MODULE.test_class_names(source), {"FirstIT", "SecondTest"})
            source.write_text("package example;\ninterface TestMarker {}\n", encoding="utf-8")
            self.assertEqual(MODULE.test_class_names(source), {"ExampleTest"})

    def test_real_mismatched_test_file_resolves_actual_class(self):
        source = (
            SCRIPT.parents[2]
            / "batch-worker/export/src/test/java/io/github/pinpols/batch/worker/exports/plugin"
            / "ExportPartitionSliceIntegrationTest.java"
        )
        self.assertEqual(MODULE.test_class_names(source), {"ExportPartitionSliceIT"})

    def test_selects_actual_class_for_changed_and_referencing_test(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            test_root = root / "worker/src/test/java/example"
            main_root = root / "worker/src/main/java/example"
            test_root.mkdir(parents=True)
            main_root.mkdir(parents=True)
            production = main_root / "Plugin.java"
            production.write_text("package example; class Plugin {}", encoding="utf-8")
            direct = test_root / "SliceIntegrationTest.java"
            direct.write_text(
                "package example;\nclass SliceIT { class NestedTest {} }\n", encoding="utf-8"
            )
            dependent = test_root / "PluginIntegrationTest.java"
            dependent.write_text(
                "package example;\nclass PluginIT { Plugin value; }\n", encoding="utf-8"
            )
            ordinary = test_root / "OrdinaryTest.java"
            ordinary.write_text("package example;\nclass OrdinaryTest {}\n", encoding="utf-8")
            output = io.StringIO()
            with (
                mock.patch.object(MODULE, "REPO_ROOT", root),
                mock.patch.object(MODULE, "changed_java_files", return_value=[direct, production]),
                mock.patch.object(MODULE, "all_main_files", return_value=[production]),
                mock.patch.object(MODULE, "all_test_files", return_value=[direct, dependent, ordinary]),
                contextlib.redirect_stdout(output),
                contextlib.redirect_stderr(io.StringIO()),
            ):
                self.assertEqual(MODULE.main([]), 0)
            self.assertEqual(output.getvalue().splitlines(), ["PluginIT", "SliceIT"])

    def test_supertype_expansion_covers_spring_di_interface_callers(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            main_root = root / "batch-console-api/src/main/java/io/github/pinpols/batch/svc"
            test_root = root / "batch-console-api/src/test/java/io/github/pinpols/batch/svc"
            main_root.mkdir(parents=True)
            test_root.mkdir(parents=True)

            iface = main_root / "FooService.java"
            iface.write_text("package io.github.pinpols.batch.svc;\npublic interface FooService {}\n", encoding="utf-8")
            impl = main_root / "DefaultFooService.java"
            impl.write_text(
                "package io.github.pinpols.batch.svc;\npublic class DefaultFooService implements FooService {}\n",
                encoding="utf-8",
            )
            caller_test = test_root / "FooControllerTest.java"
            caller_test.write_text(
                "package io.github.pinpols.batch.svc;\nclass FooControllerTest { FooService svc; }\n",
                encoding="utf-8",
            )
            unrelated = test_root / "OtherTest.java"
            unrelated.write_text("package io.github.pinpols.batch.svc;\nclass OtherTest {}\n", encoding="utf-8")

            with (
                mock.patch.object(MODULE, "REPO_ROOT", root),
                mock.patch.object(MODULE, "all_main_files", return_value=[iface, impl]),
                mock.patch.object(MODULE, "all_test_files", return_value=[caller_test, unrelated]),
            ):
                impacted, selected, _ = MODULE.compute_impacted_and_selected([impl])
            self.assertIn("io.github.pinpols.batch.svc.FooService", impacted)
            self.assertEqual(selected, {"FooControllerTest"})

    def test_coverage_index_fusion_adds_indirect_tests(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            main_root = root / "batch-console-api/src/main/java/example"
            test_root = root / "batch-console-api/src/test/java/example"
            main_root.mkdir(parents=True)
            test_root.mkdir(parents=True)
            svc = main_root / "HiddenService.java"
            svc.write_text("package example;\nclass HiddenService {}\n", encoding="utf-8")
            indirect = test_root / "IndirectBehaviorTest.java"
            indirect.write_text("package example;\nclass IndirectBehaviorTest {}\n", encoding="utf-8")

            with (
                mock.patch.object(MODULE, "REPO_ROOT", root),
                mock.patch.object(MODULE, "all_main_files", return_value=[svc]),
                mock.patch.object(MODULE, "all_test_files", return_value=[indirect]),
            ):
                _, selected, _ = MODULE.compute_impacted_and_selected(
                    [svc],
                    coverage_index={"example.HiddenService": ["IndirectBehaviorTest", "DeletedGhostTest"]},
                )
            self.assertEqual(selected, {"IndirectBehaviorTest"})

    def test_pr_shard_pure_test_change_narrows_and_includes_critical_tests(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            test_root = root / "batch-console-api/src/test/java/example"
            test_root.mkdir(parents=True)
            t1 = test_root / "ChangedUnitTest.java"
            t1.write_text("package example;\nclass ChangedUnitTest {}\n", encoding="utf-8")
            t2 = test_root / "CriticalUnitTest.java"
            t2.write_text("package example;\nclass CriticalUnitTest {}\n", encoding="utf-8")
            extras = []
            for i in range(6):
                p = test_root / f"Unrelated{i}Test.java"
                p.write_text(f"package example;\nclass Unrelated{i}Test {{}}\n", encoding="utf-8")
                extras.append(p)
            crit = root / "critical.json"
            crit.write_text(
                '{"unit-it-b2-console": [{"class": "example.CriticalUnitTest", "reason": "core"}]}',
                encoding="utf-8",
            )
            with (
                mock.patch.object(MODULE, "REPO_ROOT", root),
                mock.patch.object(MODULE, "changed_all_files", return_value=["batch-console-api/src/test/java/example/ChangedUnitTest.java"]),
                mock.patch.object(MODULE, "deleted_or_renamed_java_files", return_value=[]),
                mock.patch.object(MODULE, "all_main_files", return_value=[]),
                mock.patch.object(MODULE, "all_test_files", return_value=[t1, t2, *extras]),
            ):
                plan = MODULE.plan_pr_shard(
                    event_name="pull_request",
                    base="aaa",
                    head="bbb",
                    shard="unit-it-b2-console",
                    modules=["batch-console-api"],
                    critical_file=crit,
                    coverage_index={},
                )
            self.assertEqual(plan["tia_mode"], "tia")
            self.assertEqual(plan["mvn_test_filter"], "ChangedUnitTest,CriticalUnitTest")

    def test_pr_shard_fails_closed_on_unsafe_changes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            cfg = root / "batch-console-api/src/main/java/example/AppConfig.java"
            cfg.parent.mkdir(parents=True)
            cfg.write_text("package example;\n@Configuration\nclass AppConfig {}\n", encoding="utf-8")

            # 非 PR 事件回退
            res = MODULE.plan_pr_shard(
                event_name="push", base="a", head="b", shard="s", modules=["m"],
                critical_file=None, coverage_index={},
            )
            self.assertEqual(res["tia_mode"], "full")

            # 非 Java 配置/SQL 变更回退
            with (
                mock.patch.object(MODULE, "REPO_ROOT", root),
                mock.patch.object(MODULE, "changed_all_files", return_value=["db/migration/V99__x.sql"]),
                mock.patch.object(MODULE, "deleted_or_renamed_java_files", return_value=[]),
            ):
                res = MODULE.plan_pr_shard(
                    event_name="pull_request", base="a", head="b", shard="s", modules=["m"],
                    critical_file=None, coverage_index={},
                )
            self.assertEqual(res["tia_mode"], "full")

            # 共享模块 batch-common 变更回退
            with (
                mock.patch.object(MODULE, "REPO_ROOT", root),
                mock.patch.object(MODULE, "changed_all_files", return_value=["batch-common/src/main/java/x/A.java"]),
                mock.patch.object(MODULE, "deleted_or_renamed_java_files", return_value=[]),
            ):
                res = MODULE.plan_pr_shard(
                    event_name="pull_request", base="a", head="b", shard="s", modules=["batch-console-api"],
                    critical_file=None, coverage_index={},
                )
            self.assertEqual(res["tia_mode"], "full")

            # @Configuration 类变更回退
            with (
                mock.patch.object(MODULE, "REPO_ROOT", root),
                mock.patch.object(MODULE, "changed_all_files", return_value=["batch-console-api/src/main/java/example/AppConfig.java"]),
                mock.patch.object(MODULE, "deleted_or_renamed_java_files", return_value=[]),
            ):
                res = MODULE.plan_pr_shard(
                    event_name="pull_request", base="a", head="b", shard="s", modules=["batch-console-api"],
                    critical_file=None, coverage_index={},
                )
            self.assertEqual(res["tia_mode"], "full")

            # L2/L3 风险升档或显式 disable_tia_pruning 一律回退全模块
            escalated = MODULE.plan_pr_shard(
                event_name="pull_request",
                base="a",
                head="b",
                shard="s",
                modules=["batch-console-api"],
                critical_file=None,
                coverage_index={},
                risk_tier="L3",
                disable_tia_pruning=True,
            )
            self.assertEqual(escalated["tia_mode"], "full")
            self.assertIn("risk-tier escalation", str(escalated["tia_reason"]))

# ───── test_select_high_risk_integration_tests.py ─────

HIGH_RISK_SCRIPT = Path(__file__).resolve().parents[1] / "select-high-risk-integration-tests.py"


HIGH_RISK_SPEC = importlib.util.spec_from_file_location("select_high_risk_integration_tests", HIGH_RISK_SCRIPT)


assert HIGH_RISK_SPEC is not None and HIGH_RISK_SPEC.loader is not None


HIGH_RISK_MODULE = importlib.util.module_from_spec(HIGH_RISK_SPEC)


HIGH_RISK_SPEC.loader.exec_module(HIGH_RISK_MODULE)


class SelectHighRiskIntegrationTestsTest(unittest.TestCase):
    """验证 L1 不扩跑、L2/L3 与迁移/Mapper 变更自动命中历史漏检集成测试。"""

    def test_l1_ordinary_change_adds_no_extra_its(self) -> None:
        selected = HIGH_RISK_MODULE.select_high_risk_its(
            root=ROOT,
            shard="a",
            risk_tier="L1",
            db_contract_required=False,
            paths=["batch-console-api/src/main/java/example/OrdinaryService.java"],
        )
        self.assertEqual({}, selected)

    def test_migration_and_db_script_change_selects_platform_migration_it(self) -> None:
        selected = HIGH_RISK_MODULE.select_high_risk_its(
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
        selected = HIGH_RISK_MODULE.select_high_risk_its(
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
        selected = HIGH_RISK_MODULE.select_high_risk_its(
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

    def test_db_migration_and_archive_changes_select_db_baseline_and_archive_its(self) -> None:
        orchestrator_expected = (
            "BatchDayReplayOutputsOnlyIntegrationTest",
            "LineageEvidenceArchiveFallbackIntegrationTest",
            "MonitoringAlertRecoveryIntegrationTest",
            "OutboxReferenceIntegrityIntegrationTest",
        )
        change_cases = (
            ["db/migration/V10__platform_archive_tables.sql"],
            ["batch-orchestrator/src/main/java/io/github/pinpols/batch/orchestrator/application/archive/SuccessInstanceArchiveService.java"],
            ["batch-orchestrator/src/main/resources/mapper/SuccessInstanceArchiveMapper.xml"],
        )
        for paths in change_cases:
            with self.subTest(paths=paths):
                selected_a = HIGH_RISK_MODULE.select_high_risk_its(
                    root=ROOT,
                    shard="a",
                    risk_tier="L1",
                    db_contract_required=False,
                    paths=paths,
                )
                self.assertIn("batch-orchestrator", selected_a)
                for cls in orchestrator_expected:
                    self.assertIn(cls, selected_a["batch-orchestrator"])

                selected_b2_workers = HIGH_RISK_MODULE.select_high_risk_its(
                    root=ROOT,
                    shard="b2-workers",
                    risk_tier="L1",
                    db_contract_required=False,
                    paths=paths,
                )
                self.assertIn("batch-worker/import", selected_b2_workers)
                self.assertIn(
                    "ImportIngressScanPersistenceIntegrationTest",
                    selected_b2_workers["batch-worker/import"],
                )

                self.assertEqual(
                    {},
                    HIGH_RISK_MODULE.select_high_risk_its(
                        root=ROOT,
                        shard="a-extra",
                        risk_tier="L3",
                        db_contract_required=True,
                        paths=paths,
                    ),
                )


if __name__ == "__main__":
    unittest.main()
