#!/usr/bin/env python3
# 用途：校验平台库授权生成器的生产/非生产双轨拆分与跨模块写权限精确棘轮。
# 用法：python3 -m unittest scripts/ci/tests/test_generate_platform_worker_grants.py
"""BE-ARCH-0101：平台授权生成器双轨拆分与写权限棘轮单测。"""

from __future__ import annotations

import copy
import importlib.util
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
GENERATOR = ROOT / "scripts/db/generate-platform-worker-grants.py"


def load_generator():
    spec = importlib.util.spec_from_file_location("platform_worker_grants", GENERATOR)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class GeneratePlatformWorkerGrantsTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.module = load_generator()
        cls.control_plane = cls.module.build_control_plane_manifest()
        cls.workers = cls.module.build_manifest()
        cls.cleanup = cls.module.build_cleanup_manifest()

    def test_control_plane_excludes_cleanup_mapper_and_separates_cleanup_manifest(self):
        orchestrator = self.control_plane["modules"]["orchestrator"]["tables"]
        for table, entry in orchestrator.items():
            self.assertFalse(
                any("AdminTestDataCleanupMapper.xml" in source for source in entry["sources"]),
                f"{table} 仍引用清理 Mapper 作为生产控制面授权来源",
            )
        for table in self.module.CLEANUP_ONLY_DELETE_TABLES:
            self.assertNotIn("DELETE", orchestrator.get(table, {}).get("privileges", []), f"{table} 仍有生产 DELETE")
        for table in self.module.CLEANUP_ONLY_TABLES:
            self.assertNotIn(table, orchestrator)

        cleanup_tables = self.cleanup["tables"]
        for table in self.module.CLEANUP_ONLY_TABLES:
            self.assertNotIn(table, orchestrator)
            self.assertIn("DELETE", cleanup_tables[table]["privileges"])
            self.assertIn("SELECT", cleanup_tables[table]["privileges"])
        self.assertIn("DELETE", cleanup_tables["batch.job_definition"]["privileges"])
        self.assertIn("DELETE", cleanup_tables["batch.tenant"]["privileges"])
        self.assertEqual(
            cleanup_tables["batch.job_instance"].get("update_columns"), ["parent_instance_id"]
        )
        self.assertEqual(self.cleanup["rls"]["mode"], "bypassrls")
        cleanup_sql = (ROOT / "scripts/db/test-data-cleanup-role.sql").read_text(encoding="utf-8")
        self.assertIn("role_has_no_membership", cleanup_sql)
        self.assertIn("BYPASSRLS", cleanup_sql)

    def test_write_ratchet_baseline_matches_and_blocks_added_write(self):
        self.assertEqual(
            self.module.check_write_ratchet(self.workers, self.control_plane), []
        )
        mutated = copy.deepcopy(self.control_plane)
        entry = mutated["modules"]["orchestrator"]["tables"].setdefault(
            "batch.job_definition", {"privileges": [], "sources": []}
        )
        entry["privileges"] = sorted(set(entry.get("privileges", [])) | {"DELETE"})
        errors = self.module.check_write_ratchet(self.workers, mutated)
        self.assertTrue(any("新增/变更写权限" in error for error in errors), errors)

        mutated_column = copy.deepcopy(self.control_plane)
        job_task = mutated_column["modules"]["orchestrator"]["tables"]["batch.job_task"]
        job_task["update_columns"] = sorted(set(job_task.get("update_columns", [])) | {"tenant_id"})
        errors = self.module.check_write_ratchet(self.workers, mutated_column)
        self.assertTrue(any("tenant_id" in error for error in errors), errors)

    def test_write_ratchet_fails_closed_when_baseline_missing(self):
        with tempfile.TemporaryDirectory() as directory:
            errors = self.module.check_write_ratchet(
                self.workers, self.control_plane, Path(directory) / "missing.json"
            )
        self.assertTrue(any("缺少写权限棘轮基线" in error for error in errors), errors)

    def test_atomic_worker_excludes_file_pipeline_mappers_and_keeps_only_runtime_tables(self):
        atomic_tables = self.workers["workers"]["atomic"]["tables"]
        self.assertEqual(
            sorted(atomic_tables.keys()),
            [
                "batch.business_tenant_placement",
                "batch.stateful_backend_binding",
                "batch.stateful_backend_cutover_history",
                "batch.worker_report_outbox",
            ],
        )
        for table, entry in atomic_tables.items():
            for excluded in self.module.ATOMIC_EXCLUDED_CORE_MAPPERS:
                self.assertFalse(
                    any(excluded in source for source in entry["sources"]),
                    f"atomic 表 {table} 不应引用已剥离的文件流水线 Mapper {excluded}",
                )

    def test_cli_check_passes_with_generated_outputs(self):
        result = subprocess.run(
            [sys.executable, str(GENERATOR)],
            cwd=ROOT,
            capture_output=True,
            text=True,
        )
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        cleanup_manifest = json.loads(
            (ROOT / "scripts/db/test-data-cleanup-grants.json").read_text(encoding="utf-8")
        )
        self.assertEqual(cleanup_manifest["rls"]["allowedProfiles"],
                         ["local", "dev", "test", "e2e", "staging"])


if __name__ == "__main__":
    unittest.main()
