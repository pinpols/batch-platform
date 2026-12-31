#!/usr/bin/env python3
# 用途：验证 SIM 导出分片产物、故障渠道清理、导入编排、OSS 列表、Profile 归属、SFTP 公钥与租户夹具契约。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_sim_stage_contracts.py。
"""验证 SIM 导出分片产物、故障渠道清理、导入编排、OSS 列表、Profile 归属、SFTP 公钥与租户夹具契约。"""

from __future__ import annotations

import contextlib
import io
import json
import os
import subprocess
import unittest
from pathlib import Path
from unittest import mock
from scripts.sim.export_partition_evidence import verify_partition_contents
from scripts.sim.load_orchestration import (
    launch_exports_after_imports,
    wait_for_import_terminal,
)
from scripts.sim.oss_listing import summarize_listing
import re
import tempfile
import base64
import hashlib
import importlib.util
import sys
from zipfile import ZipFile
from openpyxl import load_workbook


ROOT = Path(__file__).resolve().parents[3]
# ───── test_sim_export_partition_evidence.py ─────

def document(*numbers):
    return json.dumps({"details": [
        {"tenant_id": "ta", "customer_no": f"EXP3B-{number:04d}"} for number in numbers
    ]})


class SimExportPartitionEvidenceTest(unittest.TestCase):
    def test_accepts_exact_coverage_across_partitions(self):
        contents = {"one": document(1, 3), "two": document(2, 4)}
        verify_partition_contents(["one", "two"], 2, 4, contents.__getitem__)

    def test_rejects_duplicate_with_equal_total_and_missing_row(self):
        contents = {"one": document(1, 2), "two": document(2, 4)}
        with self.assertRaisesRegex(ValueError, "duplicate"):
            verify_partition_contents(["one", "two"], 2, 4, contents.__getitem__)

    def test_rejects_missing_row_and_incorrect_tenant(self):
        contents = {"one": document(1, 2), "two": document(3)}
        with self.assertRaisesRegex(ValueError, "missing"):
            verify_partition_contents(["one", "two"], 2, 4, contents.__getitem__)
        wrong_tenant = '{"details":[{"tenant_id":"tb","customer_no":"EXP3B-0001"}]}'
        with self.assertRaisesRegex(ValueError, "tenant"):
            verify_partition_contents(["one"], 1, 1, lambda _: wrong_tenant)

    def test_rejects_duplicate_object_or_invalid_document(self):
        with self.assertRaisesRegex(ValueError, "objects"):
            verify_partition_contents(["one", "one"], 2, 4, lambda _: document(1))
        with self.assertRaisesRegex(ValueError, "details"):
            verify_partition_contents(["one"], 1, 1, lambda _: '{"details":null}')


class SimExportScenarioWiringTest(unittest.TestCase):
    def run_scenario(self, script, partitions, rows, duplicate=False):
        root = Path(__file__).resolve().parents[3]
        script_text = (root / "scripts/sim" / script).read_text()
        python_code = script_text.split("<<'PY'", 1)[1].split("\n", 1)[1].split("\nPY", 1)[0]
        sql_dir = root / "scripts/sim/sql"
        names = [f"path-{number}" for number in range(partitions)]
        records = [{"bucket": "bucket", "path": name} for name in names]
        values = list(range(1, rows + 1))
        if duplicate:
            values[-1] = values[0]
        contents = {
            f"s3://bucket/{name}": document(*values[index::partitions])
            for index, name in enumerate(names)
        }
        sql_results = {
            "select-request-instance-status.sql": "1|SUCCESS",
            "select-export-stage3b-assertion.sql": "4|4|4|40",
            "count-export-stage3c-terminal.sql": "3",
            "select-export-stage3c-instance.sql": "1",
            "select-export-stage3c-dedup-check.sql": "1|1",
            "select-export-stage3c-shard-check.sql": "8|8|8|80",
            "count-export-stage3c-tenant-files.sql": "3",
            "count-export-stage3c-success.sql": "3",
            "select-export-partition-objects.sql": json.dumps(records),
        }
        sql_by_text = {
            (sql_dir / name).read_text(): value for name, value in sql_results.items()
        }

        def run_psql(args, **kwargs):
            return subprocess.CompletedProcess(args, 0, stdout=sql_by_text.get(kwargs["input"], ""))

        class Response:
            status = 200

            def __enter__(self):
                return self

            def __exit__(self, *args):
                return False

            def read(self):
                return b'{"code":"SUCCESS"}'

        env = {
            "TRIGGER_BASE": "http://example.invalid",
            "INTERNAL_SECRET": "fixture",
            "BIZ_DATE": "2026-10-30",
            "BATCH_NO": "batch-fixture",
            "START_TS": "2026-10-30T10:00:00Z",
            "PG_CONTAINER": "pg-fixture",
            "POSTGRES_USER": "fixture",
            "PLATFORM_DB": "fixture",
            "SIM_SQL_DIR": str(sql_dir),
        }
        def fake_read(args, **_):
            self.assertEqual(["bash", "scripts/lib/oss-cli.sh", "s3", "cp"], args[:4])
            self.assertEqual("-", args[-1])
            return contents[args[4]]

        with (
            mock.patch.dict(os.environ, env),
            mock.patch("subprocess.run", side_effect=run_psql),
            mock.patch("subprocess.check_output", side_effect=fake_read),
            mock.patch("urllib.request.urlopen", return_value=Response()),
            mock.patch("scripts.sim.launch_contract.workflow_id_for_fixture", return_value=1),
            contextlib.redirect_stdout(io.StringIO()),
        ):
            exec(compile(python_code, script, "exec"), {})

    def test_both_scenarios_read_actual_partition_contents(self):
        self.run_scenario("12-export-stage3b.sh", 4, 40)
        self.run_scenario("18-export-stage3c.sh", 8, 80)

    def test_equal_count_duplicate_fails_both_scenarios(self):
        for script, partitions, rows in (
            ("12-export-stage3b.sh", 4, 40),
            ("18-export-stage3c.sh", 8, 80),
        ):
            with self.subTest(script=script), self.assertRaisesRegex(ValueError, "duplicate"):
                self.run_scenario(script, partitions, rows, duplicate=True)

# ───── test_sim_fault_channel_cleanup.py ─────

class SimFaultChannelCleanupTest(unittest.TestCase):
    def test_mockserver_port_default_is_centralized_and_override_is_used(self):
        endpoint_command = "source scripts/sim/env-common.sh; sim_mockserver_base_url"
        test_env = os.environ.copy()
        test_env.update(
            {
                "BATCH_SCRIPT_RUNTIME": "host",
                "REPORT_DIR": "/tmp",
                "SIM_STAGE_NAME": "sim-port-default-test",
            }
        )
        test_env.pop("MOCKSERVER_HOST_PORT", None)

        default_result = subprocess.run(
            ["bash", "-c", endpoint_command],
            cwd=ROOT,
            env=test_env,
            check=True,
            capture_output=True,
            text=True,
        )
        self.assertEqual("http://localhost:11080", default_result.stdout.strip())

        runtime_defaults = (ROOT / "scripts/lib/runtime-defaults.sh").read_text()
        env_common = (ROOT / "scripts/lib/env-common.sh").read_text()
        self.assertIn("BATCH_DEFAULT_MOCKSERVER_HOST_PORT=11080", runtime_defaults)
        self.assertIn(
            'export MOCKSERVER_HOST_PORT="${MOCKSERVER_HOST_PORT:-$BATCH_DEFAULT_MOCKSERVER_HOST_PORT}"',
            env_common,
        )

    def test_mockserver_endpoint_uses_host_override_or_compose_service_name(self):
        endpoint_command = "source scripts/sim/env-common.sh; sim_mockserver_base_url"
        test_env = os.environ.copy()
        test_env.update(
            {
                "BATCH_SCRIPT_RUNTIME": "host",
                "MOCKSERVER_HOST_PORT": "11999",
                "REPORT_DIR": "/tmp",
                "SIM_STAGE_NAME": "sim-port-override-test",
            }
        )

        host_result = subprocess.run(
            ["bash", "-c", endpoint_command],
            cwd=ROOT,
            env=test_env,
            check=True,
            capture_output=True,
            text=True,
        )
        self.assertEqual("http://localhost:11999", host_result.stdout.strip())

        test_env["BATCH_SCRIPT_RUNTIME"] = "docker"
        compose_result = subprocess.run(
            ["bash", "-c", endpoint_command],
            cwd=ROOT,
            env=test_env,
            check=True,
            capture_output=True,
            text=True,
        )
        self.assertEqual("http://mockserver:1080", compose_result.stdout.strip())

    def test_cleanup_is_safe_before_schema_creation_and_scoped_to_owned_fixture(self):
        sql = (ROOT / "scripts/local/sql/disable-stage5b-fault-channel.sql").read_text()

        self.assertIn("to_regclass('batch.file_channel_config') IS NOT NULL", sql)
        for predicate in (
            "tenant_id = 'tb'",
            "channel_code = 'tb_api_fail'",
            "channel_name = 'TB API fail channel [SIM:dispatch-stage5b]'",
            "channel_type = 'API'",
        ):
            with self.subTest(predicate=predicate):
                self.assertIn(predicate, sql)

    def test_harness_and_stage_fail_if_cleanup_does_not_complete(self):
        harness = (ROOT / "scripts/local/sim-harness.sh").read_text()
        stage = (ROOT / "scripts/sim/14-dispatch-stage5b.sh").read_text()
        fixture = (ROOT / "test-data/sim/sim-stage5b-dispatch-fixtures.sql").read_text()
        cleanup_sql = (ROOT / "scripts/local/sql/disable-stage5b-fault-channel.sql").read_text()

        self.assertIn("sim_platform_sql disable-stage5b-fault-channel.sql", harness)
        self.assertIn('|| { c_red "  ❌ SIM 故障配置恢复未完成"; return 1; }', harness)
        self.assertIn("cleanup_stage5b_fault_channel", stage)
        self.assertIn('MOCKSERVER_BASE_URL="$(sim_mockserver_base_url)"', stage)
        self.assertIn('STAGE5B_FAULT_PATH="/tb/fail"', stage)
        self.assertIn(
            'STAGE5B_FAULT_ENDPOINT="${MOCKSERVER_BASE_URL%/}${STAGE5B_FAULT_PATH}"',
            stage,
        )
        self.assertIn('-v "target_endpoint=$STAGE5B_FAULT_ENDPOINT"', stage)
        self.assertIn("target_endpoint', :'target_endpoint'", fixture)
        self.assertNotIn("localhost:11080", fixture)
        self.assertNotIn("11080", cleanup_sql)

# ───── test_sim_load_orchestration.py ─────

class SimLoadOrchestrationTest(unittest.TestCase):
    def test_waits_for_import_terminal_before_launching_exports(self):
        events = []
        statuses = {"ta": "SUCCESS", "tb": "SUCCESS"}

        def wait_import(tenant, job, request_id):
            events.append(("wait", tenant, request_id))
            return statuses[tenant]

        ready, errors = launch_exports_after_imports(
            tenants=("ta", "tb"),
            imports_by_tenant={"ta": (("TA_IMPORT", "ta-1"),), "tb": (("TB_IMPORT", "tb-1"),)},
            expected_import_counts={"ta": 1, "tb": 1},
            wait_import_terminal=wait_import,
            launch_export=lambda tenant: events.append(("export", tenant)),
            report=lambda _: None,
        )

        self.assertEqual({"ta": True, "tb": True}, ready)
        self.assertEqual([], errors)
        self.assertEqual(
            [
                ("wait", "ta", "ta-1"),
                ("wait", "tb", "tb-1"),
                ("export", "ta"),
                ("export", "tb"),
            ],
            events,
        )

    def test_skips_exports_when_import_failed_or_launch_was_rejected(self):
        exports = []
        ready, errors = launch_exports_after_imports(
            tenants=("ta", "tb"),
            imports_by_tenant={"ta": (("TA_IMPORT", "ta-1"),), "tb": ()},
            expected_import_counts={"ta": 1, "tb": 1},
            wait_import_terminal=lambda *_: "FAILED",
            launch_export=exports.append,
            report=lambda _: None,
        )

        self.assertEqual({"ta": False, "tb": False}, ready)
        self.assertEqual(
            ["IMPORT ta/TA_IMPORT did not reach SUCCESS before dependent EXPORT: FAILED"], errors
        )
        self.assertEqual([], exports)

    def test_one_failed_tenant_does_not_block_another_tenants_export(self):
        exports = []
        ready, errors = launch_exports_after_imports(
            tenants=("ta", "tb"),
            imports_by_tenant={"ta": (("TA_IMPORT", "ta-1"),), "tb": (("TB_IMPORT", "tb-1"),)},
            expected_import_counts={"ta": 1, "tb": 1},
            wait_import_terminal=lambda tenant, *_: "SUCCESS" if tenant == "ta" else "FAILED",
            launch_export=exports.append,
            report=lambda _: None,
        )

        self.assertEqual({"ta": True, "tb": False}, ready)
        self.assertEqual(["ta"], exports)
        self.assertEqual(
            ["IMPORT tb/TB_IMPORT did not reach SUCCESS before dependent EXPORT: FAILED"], errors
        )

    def test_wait_for_import_returns_terminal_failure_and_times_out(self):
        statuses = iter(("RUNNING", "FAILED"))
        times = iter((0, 1, 2, 3))
        self.assertEqual(
            "FAILED",
            wait_for_import_terminal(
                "ta", "TA_IMPORT", "request-1", lambda *_: next(statuses),
                timeout_seconds=3, poll_interval_seconds=1,
                now=times.__next__, pause=lambda _: None,
            ),
        )
        self.assertEqual(
            "TIMEOUT",
            wait_for_import_terminal(
                "ta", "TA_IMPORT", "request-1", lambda *_: "RUNNING",
                timeout_seconds=2, poll_interval_seconds=1,
                now=iter((0, 1, 2)).__next__, pause=lambda _: None,
            ),
        )

# ───── test_sim_oss_listing.py ─────

class OssListingTest(unittest.TestCase):
    def test_counts_files_and_detects_zero_byte_export(self):
        listing = json.dumps(
            {
                "Contents": [
                    {"Key": "outbound/", "Size": 0},
                    {"Key": "outbound/report.csv", "Size": 128},
                    {"Key": "outbound/empty.csv", "Size": 0},
                ]
            }
        )

        self.assertEqual((2, 1), summarize_listing(listing))

    def test_ignores_keep_markers_folders_and_empty_responses(self):
        for listing in (
            "",
            "{}",
            json.dumps(
                {
                    "Contents": [
                        {"Key": "outbound/", "Size": 0},
                        {"Key": "outbound/.keep", "Size": 0},
                    ]
                }
            ),
        ):
            with self.subTest(listing=listing):
                self.assertEqual((0, 0), summarize_listing(listing))

    def test_rejects_malformed_json_and_invalid_file_size(self):
        for listing in (
            "not json",
            "[]",
            json.dumps({"Contents": "bad"}),
            json.dumps({"Contents": [{"Key": "outbound/report.csv", "Size": -1}]}),
            json.dumps({"Contents": [{"Key": "outbound/report.csv", "Size": "1"}]}),
            json.dumps({"Contents": [{"Key": "", "Size": 1}]}),
        ):
            with self.subTest(listing=listing), self.assertRaises(ValueError):
                summarize_listing(listing)

# ───── test_sim_profile_ownership.py ─────

class SimProfileOwnershipTest(unittest.TestCase):
    def run_stage(self, name, result=0):
        source = (ROOT / 'scripts/local/sim-harness.sh').read_text()
        function = re.search(r'(?ms)^run_sim_stage\(\) \{.*?^\}', source)
        self.assertIsNotNone(function, 'harness must explicitly own initial/final profile switching')
        with tempfile.TemporaryDirectory() as temporary:
            script = Path(temporary) / name
            script.write_text('printf "%s|%s|%s|%s\\n" "${RESTART_IMPORT_WITH_SKIP-unset}" '
                              '"${RESTORE_IMPORT_AFTER_SKIP-unset}" '
                              '"${RESTART_IMPORT_WITH_CHECKPOINT-unset}" '
                              '"${RESTORE_IMPORT_AFTER_CHECKPOINT-unset}"\nexit "${SIM_TEST_EXIT:-0}"\n')
            return subprocess.run(['bash', '-c', function.group(0) + '\nrun_sim_stage "$1"',
                                   'profile-owner', str(script)], text=True, capture_output=True,
                                  env=dict(os.environ, SIM_TEST_EXIT=str(result)))

    def test_skip_stage_delegates_initial_and_final_restart_to_harness(self):
        result = self.run_stage('23-import-stage2d.sh')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), '0|0|unset|unset')

    def test_checkpoint_stage_delegates_profile_while_retaining_its_fault_restart(self):
        result = self.run_stage('25-import-stage2e-checkpoint-crash.sh')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), 'unset|unset|0|0')
        stage = (ROOT / 'scripts/sim/25-import-stage2e-checkpoint-crash.sh').read_text()
        self.assertIn('restart_worker()', stage)

    def test_other_stages_do_not_inherit_mode_overrides(self):
        result = self.run_stage('20-dispatch-stage5c.sh')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), 'unset|unset|unset|unset')

    def test_failure_is_preserved_and_main_loop_uses_owned_runner(self):
        result = self.run_stage('23-import-stage2d.sh', 7)
        self.assertEqual(result.returncode, 7, result.stderr)
        source = (ROOT / 'scripts/local/sim-harness.sh').read_text()
        self.assertIn('if run_sim_stage "$s" </dev/null >"$stage_log" 2>&1; then', source)

    def test_standalone_skip_restore_failure_cannot_be_swallowed(self):
        source = (ROOT / 'scripts/sim/23-import-stage2d.sh').read_text()
        function = re.search(r'(?ms)^restore_import_default\(\) \{.*?^\}', source)
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            script = directory / 'scripts/local/restart.sh'
            script.parent.mkdir(parents=True)
            script.write_text('exit 9\n')
            command = function.group(0) + ('\n__RESTARTED_IMPORT_WITH_SKIP=1\n'
                                          'RESTORE_IMPORT_AFTER_SKIP=1\n'
                                          'trap restore_import_default EXIT\nexit 0')
            result = subprocess.run(['bash', '-c', command], text=True, capture_output=True,
                                    env=dict(os.environ, ROOT=str(directory)))
            self.assertNotEqual(result.returncode, 0)

    def validate_selection(self, arguments, files):
        source = (ROOT / 'scripts/local/sim-harness.sh').read_text()
        function = re.search(r'(?ms)^validate_sim_stage_selection\(\) \{.*?^\}', source)
        self.assertIsNotNone(function)
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            scripts = directory / 'scripts/sim'
            scripts.mkdir(parents=True)
            for filename in files:
                (scripts / filename).write_text('exit 0\n')
            return subprocess.run(['bash', '-c', function.group(0) + '\nvalidate_sim_stage_selection "$@"',
                                   'selection', *arguments], text=True, capture_output=True,
                                  env=dict(os.environ, ROOT=str(directory)))

    def test_explicit_existing_stage_selection_is_accepted(self):
        result = self.validate_selection(['23', '25'], ['23-import.sh', '25-checkpoint.sh'])
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_empty_invalid_and_duplicate_selection_fail_before_execution(self):
        for arguments in ([], ['03'], ['99'], ['23', '23'], ['23,25']):
            with self.subTest(arguments=arguments):
                result = self.validate_selection(arguments, ['23-import.sh'])
                self.assertEqual(result.returncode, 2, result.stderr)

    def test_missing_stage_file_cannot_produce_an_empty_pass(self):
        result = self.validate_selection(['25'], ['23-import.sh'])
        self.assertEqual(result.returncode, 2, result.stderr)

    def test_selected_scope_is_explicit_and_full_mode_keeps_zero_skip_contract(self):
        source = (ROOT / 'scripts/local/sim-harness.sh').read_text()
        self.assertIn('SCOPE selected: $requested_stages (not a full SIM run)', source)
        self.assertIn('== sim:全量 04→30(零跳过) ==', source)
        self.assertIn('sim-selected) shift; validate_sim_stage_selection "$@" && sim "$@"', source)

    def test_sim_entry_scope_message_runs_with_nounset(self):
        source = (ROOT / 'scripts/local/sim-harness.sh').read_text()
        entry = re.search(r'(?ms)^sim\(\) \{.*?(?=^  \( unset BATCH_ENV_LOADED)', source)
        self.assertIsNotNone(entry)
        for arguments, expected in (([], '全量 04→30'), (['23', '25'], '定向阶段 23 25')):
            with self.subTest(arguments=arguments):
                command = 'set -eu\n' + entry.group(0) + '\n}\nsim "$@"'
                result = subprocess.run(['bash', '-c', command, 'sim-entry', *arguments],
                                        text=True, errors='replace', capture_output=True)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn(expected, result.stdout)
        unsafe = re.findall(r'\$[A-Za-z_][A-Za-z_0-9]*[^\x00-\x7F]', source)
        self.assertEqual(unsafe, [], 'variables adjacent to Chinese punctuation need braces')

    def test_restore_waits_for_ready_and_preserves_primary_failure(self):
        source = (ROOT / 'scripts/sim/23-import-stage2d.sh').read_text()
        wait = re.search(r'(?ms)^wait_import_ready\(\) \{.*?^\}', source).group(0)
        restore = re.search(r'(?ms)^restore_import_default\(\) \{.*?^\}', source).group(0)
        for original, curl_exit, expected in ((0, 0, 0), (0, 9, 1), (7, 9, 7)):
            with self.subTest(original=original, curl_exit=curl_exit):
                with tempfile.TemporaryDirectory() as temporary:
                    directory = Path(temporary)
                    script = directory / 'scripts/local/restart.sh'
                    script.parent.mkdir(parents=True)
                    script.write_text('exit 0\n')
                    for program, content in [('curl', f'#!/bin/bash\nexit {curl_exit}\n'),
                                             ('sleep', '#!/bin/bash\nexit 0\n')]:
                        command = directory / program
                        command.write_text(content)
                        command.chmod(0o755)
                    command = wait + '\n' + restore + ('\n__RESTARTED_IMPORT_WITH_SKIP=1\n'
                        'RESTORE_IMPORT_AFTER_SKIP=1\ntrap restore_import_default EXIT\nexit "$1"')
                    result = subprocess.run(['bash', '-c', command, 'restore', str(original)],
                        text=True, capture_output=True, env=dict(os.environ, ROOT=str(directory),
                        WORKER_IMPORT_PORT='18083', PATH=str(directory) + os.pathsep + os.environ['PATH']))
                    self.assertEqual(result.returncode, expected, result.stdout + result.stderr)

    def test_checkpoint_fixture_preserves_unrelated_pipeline_progress(self):
        fixture = (ROOT / 'test-data/sim/sim-stage2e-import-checkpoint.sql').read_text()
        self.assertNotRegex(fixture, r'(?i)DELETE\s+FROM\s+batch\.pipeline_progress')
        query = (ROOT / 'scripts/sim/sql/checkpoint-request-state.sql').read_text()
        self.assertIn('progress.pipeline_instance_id = pipeline.id', query)
        self.assertIn(":'request_id'", query)

    def run_checkpoint_restore(self, original=0, restored='1000', docker_exit=0,
                               worker=False, restart_exit=0, curl_exit=0):
        source = (ROOT / 'scripts/sim/25-import-stage2e-checkpoint-crash.sh').read_text()
        functions = []
        for name in ('wait_import_ready', 'restore_checkpoint_chunk_size', 'restore_import_default'):
            match = re.search(r'(?ms)^' + name + r'\(\) \{.*?^\}', source)
            self.assertIsNotNone(match)
            functions.append(match.group(0))
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            sql = directory / 'scripts/sim/sql/restore-checkpoint-template-chunk-size.sql'
            sql.parent.mkdir(parents=True)
            sql.write_text((ROOT / 'scripts/sim/sql/restore-checkpoint-template-chunk-size.sql').read_text())
            restart = directory / 'scripts/local/restart.sh'
            restart.parent.mkdir(parents=True)
            restart.write_text(f'exit {restart_exit}\n')
            docker = directory / 'docker'
            docker.write_text(f'#!/bin/bash\ncat >/dev/null\nprintf "%s\\n" "{restored}"\nexit {docker_exit}\n')
            docker.chmod(0o755)
            for name, code in [('curl', curl_exit), ('sleep', 0)]:
                program = directory / name
                program.write_text(f'#!/bin/bash\nexit {code}\n')
                program.chmod(0o755)
            command = '\n'.join(functions) + ('\n__RESTARTED_IMPORT_WITH_CHECKPOINT=1\n'
                'CHECKPOINT_BASELINE_CHUNK_SIZE=1000\ntrap restore_import_default EXIT\nexit "$1"')
            return subprocess.run(['bash', '-c', command, 'checkpoint-restore', str(original)],
                text=True, capture_output=True, env=dict(os.environ, ROOT=str(directory),
                RESTORE_IMPORT_AFTER_CHECKPOINT='1' if worker else '0', PG_CONTAINER='owned-platform',
                POSTGRES_USER='test-user', PG_PLATFORM_DB='isolated-platform', WORKER_IMPORT_PORT='18083',
                PATH=str(directory) + os.pathsep + os.environ['PATH']))

    def test_checkpoint_fixture_restore_detects_database_failure_and_conflict(self):
        for original, restored, docker_exit, expected in (
                (0, '1000', 0, 0), (0, '1024', 0, 1), (0, '', 9, 1), (7, '', 9, 7)):
            with self.subTest(original=original, restored=restored, docker_exit=docker_exit):
                result = self.run_checkpoint_restore(original, restored, docker_exit)
                self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
        sql = (ROOT / 'scripts/sim/sql/restore-checkpoint-template-chunk-size.sql').read_text()
        self.assertIn('AND chunk_size = 1', sql)
        self.assertIn("tenant_id = :'tenant_id'", sql)
        self.assertIn("template_code = :'template_code'", sql)

    def test_checkpoint_worker_restore_requires_ready_and_preserves_primary_failure(self):
        for original, restart_exit, curl_exit, expected in ((0, 9, 0, 9), (0, 0, 9, 1), (7, 9, 0, 7), (0, 0, 0, 0)):
            with self.subTest(original=original, restart_exit=restart_exit, curl_exit=curl_exit):
                result = self.run_checkpoint_restore(original, worker=True,
                    restart_exit=restart_exit, curl_exit=curl_exit)
                self.assertEqual(result.returncode, expected, result.stdout + result.stderr)

# ───── test_sim_sftp_known_hosts.py ─────

PUBLIC_KEY = "ssh-ed25519 " + base64.b64encode(
    len(b"ssh-ed25519").to_bytes(4, "big") + b"ssh-ed25519"
    + (32).to_bytes(4, "big") + bytes(range(32))
).decode("ascii")


class SimSftpKnownHostsTest(unittest.TestCase):
    def run_endpoint(self, runtime='host', running_project='', port=None, stopped=False, docker_exit=0):
        source = (ROOT / 'scripts/sim/env-common.sh').read_text()
        helpers = '\n'.join(re.search(r'(?ms)^' + name + r'\(\) \{.*?^\}', source).group()
                            for name in ('sim_container_stack_active', 'sim_sftp_endpoint'))
        docker = r'''
docker() {
  [[ "$SIM_TEST_DOCKER_EXIT" == 0 ]] || return "$SIM_TEST_DOCKER_EXIT"
  if [[ "$1" == ps && "$SIM_TEST_RUNNING_PROJECT" == "$COMPOSE_PROJECT_NAME" ]]; then
    if [[ "$SIM_TEST_CONSOLE_STOPPED" == 1 && " $* " != *" --all "* ]]; then
      return 0
    fi
    printf '%s\n' owned-console
  fi
}
'''
        environment = dict(os.environ, BATCH_SCRIPT_RUNTIME=runtime,
                           COMPOSE_PROJECT_NAME='isolated-sim', SFTP_HOST='127.0.0.1',
                           SFTP_HOST_PORT='22222', SIM_TEST_RUNNING_PROJECT=running_project,
                           SIM_TEST_CONSOLE_STOPPED=str(int(stopped)),
                           SIM_TEST_DOCKER_EXIT=str(docker_exit))
        environment.pop('SFTP_PORT', None)
        if port is not None:
            environment['SFTP_PORT'] = port
        return subprocess.run(['bash', '-c', docker + helpers + '\nsim_sftp_endpoint'],
                              env=environment, text=True, capture_output=True)

    def test_host_runtime_uses_selected_port_even_with_shared_console_running(self):
        result = self.run_endpoint('host', 'batch-platform')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), '127.0.0.1 22222')

    def test_auto_runtime_ignores_another_projects_console(self):
        result = self.run_endpoint('auto', 'batch-platform')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), '127.0.0.1 22222')

    def test_auto_runtime_recognizes_selected_projects_console(self):
        result = self.run_endpoint('auto', 'isolated-sim')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), 'sftp 22')

    def test_auto_runtime_keeps_compose_ownership_while_console_is_stopped(self):
        result = self.run_endpoint('auto', 'isolated-sim', stopped=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), 'sftp 22')

    def test_explicit_docker_runtime_uses_service_endpoint_before_apps_start(self):
        result = self.run_endpoint('docker')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), 'sftp 22')

    def test_host_endpoint_preserves_explicit_port_for_preflight_validation(self):
        result = self.run_endpoint(port='23222')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), '127.0.0.1 23222')

    def test_auto_runtime_inspection_failure_cannot_fall_back_to_host(self):
        result = self.run_endpoint('auto', docker_exit=9)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, '')

    def test_invalid_runtime_cannot_silently_choose_host_endpoint(self):
        result = self.run_endpoint('unknown')
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, '')

    def run_known_hosts_path(self, project):
        source = (ROOT / 'scripts/sim/env-common.sh').read_text()
        helper = re.search(r'(?ms)^sim_sftp_known_hosts_path\(\) \{.*?^\}', source)
        self.assertIsNotNone(helper, 'host-key paths must be scoped to the selected project')
        return subprocess.run(['bash', '-c', helper.group() + '\nsim_sftp_known_hosts_path'],
                              env=dict(os.environ, COMPOSE_PROJECT_NAME=project),
                              text=True, capture_output=True)

    def test_host_key_paths_do_not_overlap_between_projects(self):
        paths = []
        for project in ('batch-platform', 'workflow-daily-test'):
            result = self.run_known_hosts_path(project)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.strip(), f'/tmp/batch/sim-channel-trust/{project}/known_hosts')
            paths.append(result.stdout.strip())
        self.assertNotEqual(paths[0], paths[1])

    def test_project_identity_cannot_escape_host_key_directory(self):
        for project in ('../shared', 'project/other', '/tmp/shared', 'project\nother'):
            with self.subTest(project=project):
                result = self.run_known_hosts_path(project)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stdout, '')

    def test_probe_fixture_preparation_is_scoped_and_key_failure_blocks_sql(self):
        source = (ROOT / 'scripts/sim/env-common.sh').read_text()
        helper = re.search(r'(?ms)^sim_prepare_sftp_probe_channels\(\) \{.*?^\}', source)
        self.assertIsNotNone(helper)
        with tempfile.TemporaryDirectory() as temporary:
            marker = Path(temporary) / 'database-called'
            command = ('mkdir() { :; }; sim_sftp_endpoint() { echo "127.0.0.1 12222"; }; '
                       'sim_sftp_known_hosts_path() { echo /tmp/owned/known_hosts; }; '
                       'sim_write_sftp_known_hosts() { return 7; }; '
                       'docker() { touch "$SIM_TEST_MARKER"; };\n' + helper.group(0)
                       + '\nsim_prepare_sftp_probe_channels')
            result = subprocess.run(['bash', '-c', command], text=True, capture_output=True,
                                    env=dict(os.environ, SIM_TEST_MARKER=str(marker)))
            self.assertEqual(result.returncode, 1, result.stderr)
            self.assertFalse(marker.exists())
        sql = (ROOT / 'scripts/sim/sql/prepare-sftp-probe-fixtures.sql').read_text()
        self.assertIn("AND (tenant_id, channel_code) IN", sql)
        for tenant, code in (('ta', 'ta_sftp_inbound'), ('tb', 'tb_sftp_inbound'), ('tc', 'tc_sftp_score')):
            self.assertIn(f"('{tenant}', '{code}')", sql)
        self.assertIn("'sftp_strict_host_key_checking', 'yes'", sql)

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.keys = self.root / "host_public_keys"
        self.keys.write_text(PUBLIC_KEY + " controlled-server\n")
        self.calls = self.root / "docker_calls"
        docker = self.bin / "docker"
        docker.write_text(
            '#!/bin/bash\n'
            'printf "%s\\n" "$*" >> "$SIM_TEST_DOCKER_CALLS"\n'
            'cat "$SIM_TEST_PUBLIC_KEYS"\n'
            'exit "${SIM_TEST_DOCKER_EXIT:-0}"\n'
        )
        docker.chmod(0o755)
        self.output = self.root / "shared data" / "known hosts"
        self.output.parent.mkdir()
        source = (ROOT / "scripts/sim/env-common.sh").read_text()
        function = re.search(r"(?ms)^sim_write_sftp_known_hosts\(\) \{.*?^\}", source)
        self.assertIsNotNone(function, "shared SFTP host-key writer must exist")
        self.function = function.group(0)

    def run_writer(self, host="127.0.0.1", port="12222", *, docker_exit=0):
        env = {
            "PATH": str(self.bin) + os.pathsep + os.environ["PATH"],
            "SFTP_CONTAINER": "controlled-sim-sftp",
            "SIM_TEST_DOCKER_CALLS": str(self.calls),
            "SIM_TEST_PUBLIC_KEYS": str(self.keys),
            "SIM_TEST_DOCKER_EXIT": str(docker_exit),
            "LC_ALL": "C",
        }
        return subprocess.run(
            ["bash", "-c", self.function + '\nsim_write_sftp_known_hosts "$1" "$2" "$3"',
             "sftp-host-keys", str(self.output), host, port],
            env=env, text=True, capture_output=True, check=False,
        )

    def assert_no_partial_files(self):
        self.assertEqual(sorted(p.name for p in self.output.parent.iterdir()), [self.output.name])

    def test_public_keys_are_pinned_from_owned_container_for_both_alias_forms(self):
        result = self.run_writer()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.output.read_text(), f"127.0.0.1,[127.0.0.1]:12222 {PUBLIC_KEY}\n")
        self.assertEqual(self.output.stat().st_mode & 0o777, 0o644)
        calls = self.calls.read_text()
        self.assertIn("exec controlled-sim-sftp", calls)
        self.assertIn("/etc/ssh/ssh_host_*_key.pub", calls)
        self.assertNotIn("ssh-keyscan", calls)
        self.assert_no_partial_files()

    def test_hostname_and_default_port_are_supported(self):
        result = self.run_writer("sftp", "22")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.output.read_text(), f"sftp,[sftp]:22 {PUBLIC_KEY}\n")

    def test_read_failure_preserves_existing_configuration_and_cleans_temporary_file(self):
        self.output.write_text("previous pinned configuration\n")
        result = self.run_writer(docker_exit=9)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.output.read_text(), "previous pinned configuration\n")
        self.assert_no_partial_files()

    def test_invalid_or_missing_keys_do_not_replace_existing_configuration(self):
        for keys in ("", "not a public key\n", "ssh-ed25519 invalid!base64\n"):
            with self.subTest(keys=keys):
                self.output.write_text("previous pinned configuration\n")
                self.keys.write_text(keys)
                result = self.run_writer()
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(self.output.read_text(), "previous pinned configuration\n")
                self.assert_no_partial_files()

    def test_unsafe_host_or_port_is_rejected_before_reading_container(self):
        for host, port in (("*", "22"), ("sftp,other", "22"), ("sftp\nother", "22"),
                           ("sftp", "0"), ("sftp", "65536"), ("sftp", "$(false)")):
            with self.subTest(host=host, port=port):
                result = self.run_writer(host, port)
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(self.calls.exists())
                self.assertFalse(self.output.exists())

    def test_stage_fixture_uses_strict_mode_and_provided_pinned_key_path(self):
        sql = (ROOT / "test-data/sim/sim-stage5c-dispatch-channels-platform.sql").read_text()
        script = (ROOT / "scripts/sim/20-dispatch-stage5c.sh").read_text()
        self.assertRegex(sql, r"'sftp_strict_host_key_checking',\s*'yes'")
        self.assertIn("'sftp_known_hosts_path', :'sftp_known_hosts_path'", sql)
        self.assertIn("sim_write_sftp_known_hosts", script)
        self.assertIn('SFTP_KNOWN_HOSTS_PATH="$(sim_sftp_known_hosts_path)" || exit 1', script)
        self.assertIn('-v sftp_known_hosts_path="$SFTP_KNOWN_HOSTS_PATH"', script)

# ───── test_sim_tenant_fixture.py ─────

SUITE = ROOT / 'test-data/tenant-config-packages'


HELPER = ROOT / 'scripts/sim/prepare-tenant-fixture.py'


IMPORT = ROOT / 'scripts/sim/03-import-tenants.sh'


def channels(path):
    workbook = load_workbook(path, read_only=True)
    try:
        rows = workbook['file_channel_config'].iter_rows(values_only=True)
        header = next(rows)
        return {row[1]: dict(zip(header, row)) for row in rows}
    finally:
        workbook.close()


class SimTenantFixtureTest(unittest.TestCase):
    def prepare(self, source, output, base):
        return subprocess.run([sys.executable, str(HELPER), '--source', str(source),
                               '--output', str(output), '--mockserver-base-url', base],
                              capture_output=True, text=True)

    def test_source_api_channels_use_only_runtime_keys(self):
        for tenant, names in [('tb', ['tb_api_push', 'tb_api_ingest']), ('tc', ['tc_api_risk_push'])]:
            source = SUITE / f'{tenant}-tenant-config-package-test.xlsx'
            for name in names:
                row = channels(source)[name]
                config = json.loads(row['config_json'])
                self.assertFalse({'url', 'method', 'tokenHeader'} & config.keys(), name)
                self.assertEqual(row['target_endpoint'], config['target_endpoint'])

    def test_native_updates_only_target_cells_and_preserves_source(self):
        source = SUITE / 'tb-tenant-config-package-test.xlsx'
        before = source.read_bytes()
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'native.xlsx'
            result = self.prepare(source, output, 'http://localhost:49327')
            self.assertEqual(0, result.returncode, result.stderr)
            prepared = channels(output)
            for name, path in [('tb_api_push', '/tb/callback'), ('tb_api_ingest', '/tb/ingest')]:
                self.assertEqual('http://localhost:49327' + path, prepared[name]['target_endpoint'])
                config = json.loads(prepared[name]['config_json'])
                self.assertEqual(prepared[name]['target_endpoint'], config['target_endpoint'])
                self.assertFalse({'url', 'method', 'tokenHeader'} & config.keys())
            with ZipFile(source) as original, ZipFile(output) as prepared_zip:
                self.assertEqual(original.namelist(), prepared_zip.namelist())
                self.assertEqual(original.comment, prepared_zip.comment)
                changed = [name for name in original.namelist() if original.read(name) != prepared_zip.read(name)]
                self.assertEqual(['xl/worksheets/sheet6.xml'], changed)
                for left, right in zip(original.infolist(), prepared_zip.infolist()):
                    self.assertEqual((left.filename, left.date_time, left.compress_type),
                                     (right.filename, right.date_time, right.compress_type))
            self.assertEqual(0o600, output.stat().st_mode & 0o777)
        self.assertEqual(before, source.read_bytes())

    def test_compose_keeps_template_bytes_and_repeat_hash_is_stable(self):
        for tenant in ('ta', 'tb', 'tc'):
            source = SUITE / f'{tenant}-tenant-config-package-test.xlsx'
            with tempfile.TemporaryDirectory() as directory:
                outputs = [Path(directory) / f'{index}.xlsx' for index in range(2)]
                for output in outputs:
                    result = self.prepare(source, output, 'http://mockserver:1080')
                    self.assertEqual(0, result.returncode, result.stderr)
                self.assertEqual(source.read_bytes(), outputs[0].read_bytes())
                self.assertEqual(outputs[0].read_bytes(), outputs[1].read_bytes())

    def test_native_repeat_hash_and_unknown_channel_are_stable(self):
        source = SUITE / 'tc-tenant-config-package-test.xlsx'
        with tempfile.TemporaryDirectory() as directory:
            first, second = [Path(directory) / f'{name}.xlsx' for name in ('first', 'second')]
            for output in (first, second):
                result = self.prepare(source, output, 'http://127.0.0.1:49328')
                self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(first.read_bytes(), second.read_bytes())
            before, after = channels(source), channels(first)
            for name in before.keys() - {'tc_api_risk_push'}:
                self.assertEqual(before[name], after[name], name)

    def test_malformed_known_channel_stops_before_creating_output(self):
        with tempfile.TemporaryDirectory() as directory:
            source, output = [Path(directory) / f'{name}.xlsx' for name in ('source', 'output')]
            workbook = load_workbook(SUITE / 'tc-tenant-config-package-test.xlsx')
            workbook['file_channel_config']['G2'] = '{bad-json'
            workbook.save(source)
            workbook.close()
            result = self.prepare(source, output, 'http://localhost:49327')
            self.assertNotEqual(0, result.returncode)
            self.assertFalse(output.exists())

    def run_import(self, recorded=''):
        text = IMPORT.read_text()
        names = ['cleanup_import_artifacts', 'import_one']
        functions = []
        for name in names:
            match = re.search(rf'^{name}\(\) \{{\n.*?^\}}', text, re.M | re.S)
            self.assertIsNotNone(match, name)
            functions.append(match.group())
        with tempfile.TemporaryDirectory() as directory:
            temp = Path(directory)
            work = temp / 'private'
            work.mkdir(mode=0o700)
            capture = temp / 'upload.json'
            mock = temp / 'curl'
            mock.write_text(f'#!{sys.executable}\n' + r'''import hashlib,json,os,sys
from pathlib import Path
from openpyxl import load_workbook
args=sys.argv[1:]; output=Path(args[args.index('-o')+1])
if '-F' in args:
 path=Path(args[args.index('-F')+1].removeprefix('file=@'))
 workbook=load_workbook(path,read_only=True)
 row=next(row for row in workbook['file_channel_config'].iter_rows(values_only=True) if row[1]=='tb_api_push')
 Path(os.environ['CAPTURE']).write_text(json.dumps({'path':str(path),'sha':hashlib.sha256(path.read_bytes()).hexdigest(),'endpoint':row[4],'config':json.loads(row[6])}))
 workbook.close()
 output.write_text('{"code":"SUCCESS","data":{"uploadToken":"fixture-upload"}}')
else: output.write_text('{"code":"SUCCESS"}')
print('200',end='')
''')
            mock.chmod(0o755)
            docker = temp / 'docker'
            docker.write_text(f'#!{sys.executable}\n' + r'''import os,sys
from pathlib import Path
sql=sys.stdin.read(); folder=Path(os.environ['ROOT'])/'scripts/sim/sql'
if sql==(folder/'select-sim-tenant-fixture-import.sql').read_text(): print(os.environ['RECORDED'],end='')
elif sql==(folder/'has-sim-tenant-package-data.sql').read_text(): print('f')
elif sql==(folder/'record-sim-tenant-fixture-import.sql').read_text(): Path(os.environ['RECORD_CAPTURE']).write_text(' '.join(sys.argv[1:]))
else: raise SystemExit('unexpected SQL fixture in transport test')
''')
            docker.chmod(0o755)
            env = dict(os.environ, PATH=str(temp) + os.pathsep + os.environ['PATH'],
                       ROOT=str(ROOT), FIXTURE_DIR=str(SUITE), FIXTURE_WORK_DIR=str(work),
                       PYTHON_BIN=sys.executable, CAPTURE=str(capture), RECORDED=recorded,
                       RECORD_CAPTURE=str(temp / 'record.txt'), PG_CONTAINER='unused',
                       POSTGRES_USER='unused', PLATFORM_DB='unused', CONSOLE_BASE='http://console.invalid')
            script = 'set -euo pipefail\nCURL_AUTH_ARGS=()\nsim_mockserver_base_url() { echo http://localhost:49327; }\n'
            script += '\n'.join(functions) + '\ntrap "cleanup_import_artifacts || exit 1" EXIT\nimport_one tb\n'
            result = subprocess.run(['bash', '-c', script], env=env, capture_output=True, text=True)
            info = json.loads(capture.read_text()) if capture.exists() else None
            record = (temp / 'record.txt').read_text() if (temp / 'record.txt').exists() else ''
            self.assertFalse(work.exists(), '本轮私有副本目录必须清理')
            return result, info, record

    def test_import_upload_and_ledger_use_prepared_copy(self):
        result, info, record = self.run_import()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIsNotNone(info)
        self.assertNotEqual(str(SUITE / 'tb-tenant-config-package-test.xlsx'), info['path'])
        self.assertNotEqual(hashlib.sha256((SUITE / 'tb-tenant-config-package-test.xlsx').read_bytes()).hexdigest(), info['sha'])
        self.assertIn('fixture_sha256=' + info['sha'], record)
        self.assertEqual('http://localhost:49327/tb/callback', info['endpoint'])
        self.assertEqual(info['endpoint'], info['config']['target_endpoint'])
        self.assertFalse({'url', 'method', 'tokenHeader'} & info['config'].keys())

    def test_mismatched_ledger_fails_without_upload_and_cleans_copy(self):
        result, info, record = self.run_import('old-fixture-sha')
        self.assertNotEqual(0, result.returncode)
        self.assertIsNone(info)
        self.assertEqual('', record)

    def test_cleanup_on_success_failure_and_signal_is_limited_to_owned_files(self):
        text = IMPORT.read_text()
        cleanup = re.search(r'^cleanup_import_artifacts\(\) \{\n.*?^\}', text, re.M | re.S).group()
        for ending, expected in [('true', 0), ('false', 1), ('kill -TERM $$', 143)]:
            with self.subTest(ending=ending), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                work = root / 'private'
                work.mkdir(mode=0o700)
                for tenant in ('ta', 'tb', 'tc'):
                    (work / f'{tenant}-tenant-config-package-test.xlsx').write_text('owned')
                neighbor = root / 'keep.xlsx'
                neighbor.write_text('unrelated')
                script = 'set -euo pipefail\n' + cleanup
                script += '\ntrap "cleanup_import_artifacts || exit 1" EXIT\ntrap "exit 143" TERM\n' + ending
                result = subprocess.run(['bash', '-c', script], env=dict(os.environ, FIXTURE_WORK_DIR=str(work)), capture_output=True, text=True)
                self.assertEqual(expected, result.returncode, result.stderr)
                self.assertFalse(work.exists())
                self.assertEqual('unrelated', neighbor.read_text())


if __name__ == "__main__":
    unittest.main()
