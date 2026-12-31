#!/usr/bin/env python3
# 用途：验证控制面压测清理、混合负载参数/Kafka 采样与灾备演练 RLS 重建脚本契约。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_ops_capacity_and_dr_scripts.py。
"""验证控制面压测清理、混合负载参数/Kafka 采样与灾备演练 RLS 重建脚本契约。"""

from __future__ import annotations

import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[3]
# ───── test_control_plane_benchmark_cleanup.py ─────

class LoadTestRunIdentityTest(unittest.TestCase):
    def validate(self, run_id):
        source = (ROOT / 'load-tests/scripts/env.sh').read_text()
        function = re.search(r'(?ms)^validate_load_test_run_id\(\) \{.*?^\}', source).group()
        return subprocess.run(['bash', '-c', 'set -eu\n' + function +
                               '\nvalidate_load_test_run_id "$TEST_RUN_ID"\n'],
                              env={'PATH': os.environ['PATH'], 'TEST_RUN_ID': run_id,
                                   'LOAD_TEST_RUN_ID_MAX_LENGTH': '53'},
                              text=True, capture_output=True)

    def test_documented_run_names_are_accepted(self):
        for run_id in ('ctlw-20261018', 'run.180', 'A-1'):
            with self.subTest(run_id=run_id):
                result = self.validate(run_id)
                self.assertEqual(result.returncode, 0, result.stderr)

    def test_sql_wildcards_and_file_path_characters_are_rejected(self):
        for run_id in ('run_id', 'run%id', 'run/id', 'run\\id', '.hidden', 'run\nid', "run'id"):
            with self.subTest(run_id=run_id):
                self.assertNotEqual(self.validate(run_id).returncode, 0)

    def test_length_limit_is_still_enforced(self):
        self.assertEqual(self.validate('a' * 53).returncode, 0)
        self.assertNotEqual(self.validate('a' * 54).returncode, 0)

    def test_benchmark_validates_identity_before_installing_cleanup(self):
        source = (ROOT / 'load-tests/scripts/run-control-plane-worker-benchmark.sh').read_text()
        self.assertLess(source.index('validate_load_test_run_id "$RUN_ID"'),
                        source.index('trap on_exit_cleanup EXIT'))

    def test_direct_cleanup_validates_identity_before_database_access(self):
        source = (ROOT / 'load-tests/scripts/cleanup-worker-load-data.sh').read_text()
        self.assertLess(source.index('validate_load_test_run_id "$RUN_ID"'),
                        source.index('\nwait_for_stable_platform_rows\n'))


class ControlPlaneBenchmarkCleanupTest(unittest.TestCase):
    def run_cleanup(self, *, primary=0, atomic=0, worker=0, skip=False, inventory=None):
        source = (ROOT / 'load-tests/scripts/run-control-plane-worker-benchmark.sh').read_text()
        function = re.search(r'(?ms)^on_exit_cleanup\(\) \{.*?^\}', source).group()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'scripts').mkdir()
            cleanup = root / 'scripts/cleanup-worker-load-data.sh'
            cleanup.write_text('#!/usr/bin/env bash\nprintf "worker:%s\\n" "$RUN_ID" >> "$CALLS"\nexit "$TEST_WORKER_EXIT"\n')
            cleanup.chmod(0o700)
            calls = root / 'calls.txt'
            shell = r'''
set -euo pipefail
stop_pg_pressure_sampler() { printf 'sampler\n' >> "$CALLS"; }
cleanup_atomic_trigger() {
  printf 'atomic:%s\n' "$RUN_ID" >> "$CALLS"
  return "$TEST_ATOMIC_EXIT"
}
psql_platform() {
  printf 'inventory\n' >> "$CALLS"
  printf '100\n'
  return "$TEST_INVENTORY_EXIT"
}
'''
            environment = {
                'PATH': os.environ['PATH'], 'LOAD_DIR': temporary, 'RUN_ID': 'owned-run',
                'SKIP_AUTO_CLEANUP': str(int(skip)), 'CALLS': str(calls),
                'TEST_PRIMARY_EXIT': str(primary), 'TEST_ATOMIC_EXIT': str(atomic),
                'TEST_WORKER_EXIT': str(worker),
                'TEST_INVENTORY_EXIT': str(inventory or 0),
            }
            if inventory is not None:
                environment['LOG_DIR'] = temporary
            result = subprocess.run(['bash', '-c', shell + function +
                                     '\ntrap on_exit_cleanup EXIT\nexit "$TEST_PRIMARY_EXIT"\n'],
                                    text=True, capture_output=True, env=environment)
            return result, calls.read_text().splitlines() if calls.exists() else []

    def test_success_requires_both_cleanup_steps(self):
        result, calls = self.run_cleanup()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, ['sampler', 'atomic:owned-run', 'worker:owned-run'])

    def test_atomic_cleanup_failure_fails_successful_benchmark_and_continues_cleanup(self):
        result, calls = self.run_cleanup(atomic=2)
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertEqual(calls, ['sampler', 'atomic:owned-run', 'worker:owned-run'])
        self.assertIn('atomic/trigger cleanup failed', result.stderr)

    def test_worker_cleanup_failure_fails_successful_benchmark(self):
        result, calls = self.run_cleanup(worker=3)
        self.assertEqual(result.returncode, 3, result.stderr)
        self.assertIn('worker:owned-run', calls)
        self.assertIn('cleanup-worker-load-data failed', result.stderr)

    def test_primary_failure_keeps_its_exit_code_and_reports_both_cleanup_failures(self):
        result, calls = self.run_cleanup(primary=7, atomic=2, worker=3)
        self.assertEqual(result.returncode, 7, result.stderr)
        self.assertIn('worker:owned-run', calls)
        self.assertIn('atomic/trigger cleanup failed', result.stderr)
        self.assertIn('cleanup-worker-load-data failed', result.stderr)

    def test_first_cleanup_failure_is_preserved_when_both_fail(self):
        result, _ = self.run_cleanup(atomic=2, worker=3)
        self.assertEqual(result.returncode, 2, result.stderr)

    def test_explicit_skip_preserves_primary_result_and_stops_only_sampler(self):
        for primary in (0, 7):
            with self.subTest(primary=primary):
                result, calls = self.run_cleanup(primary=primary, skip=True)
                self.assertEqual(result.returncode, primary, result.stderr)
                self.assertEqual(calls, ['sampler'])
                self.assertIn('leaving RUN_ID=owned-run data in place', result.stdout)

    def test_root_inventory_is_recorded_before_cleanup(self):
        result, calls = self.run_cleanup(inventory=0)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, ['sampler', 'inventory', 'atomic:owned-run', 'worker:owned-run'])

    def test_inventory_failure_blocks_mutations_and_preserves_primary_failure(self):
        for primary, expected in ((0, 4), (7, 7)):
            with self.subTest(primary=primary):
                result, calls = self.run_cleanup(primary=primary, inventory=4)
                self.assertEqual(result.returncode, expected, result.stderr)
                self.assertEqual(calls, ['sampler', 'inventory'])
                self.assertIn('cleanup identity inventory failed', result.stderr)

# ───── test_control_plane_mixed_pressure.py ─────

BENCHMARK = ROOT / 'load-tests/scripts/run-control-plane-worker-benchmark.sh'


SIMULATION = ROOT / 'load-tests/src/test/java/io/github/pinpols/batch/loadtest/simulations/ControlPlaneMixedPressureSimulation.java'


class MixedPressureWorkflowArgumentsTest(unittest.TestCase):
    def run_mixed(self, *, failed_job='', modules='process,dispatch,atomic,trigger', gatling_exit=0, abort_on_failure='0', sampler_exit=0):
        function = re.search(r'(?ms)^run_mixed_pressure\(\) \{.*?^\}', BENCHMARK.read_text()).group()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'scripts').mkdir()
            sampler = root / 'scripts/sample-scheduler-backlog.sh'
            sampler.write_text('#!/usr/bin/env bash\nprintf "sampler\\n" >> "$CALLS"\nexit "$SAMPLER_EXIT"\n')
            sampler.chmod(0o700)
            (root / 'process.json').write_text('{"bizDate":"2026-10-18"}')
            shell = r'''
set -euo pipefail
trap 'printf "cleanup-skip:%s\nsampler-status:%s\n" "${SKIP_AUTO_CLEANUP:-0}" "${SCHEDULER_SAMPLER_STATUS:-not-run}" >> "$CALLS"' EXIT
csv_contains() { [[ ",$2," == *",$1,"* ]]; }
resolve_single_job_workflow_id() {
  printf 'resolve:%s:%s\n' "$1" "$2" >> "$CALLS"
  [[ "$2" != "$FAILED_JOB" ]] || return 2
  case "$2" in
    lt_process_sql_job) echo 101 ;;
    lt_dispatch_local_job) echo 102 ;;
    atomic_sql_demo) echo 103 ;;
    trigger_job) echo 104 ;;
    *) return 2 ;;
  esac
}
mvn() {
  printf '%s\n' "$@" > "$MVN_ARGS"
  for argument in "$@"; do
    if [[ "$argument" == -Dcontrol.process.paramsJsonFile=* ]]; then
      printf 'process-date:%s\n' "$(jq -r .bizDate "${argument#*=}")" >> "$CALLS"
    fi
  done
  return "$GATLING_EXIT"
}
wait_run_terminal() { printf 'terminal:%s\n' "$1" >> "$CALLS"; }
assert_run_success() { printf 'success:%s\n' "$1" >> "$CALLS"; }
'''
            environment = {
                'PATH': os.environ['PATH'], 'LOAD_DIR': temporary, 'LOG_DIR': temporary,
                'PARAM_DIR': temporary, 'RUN_ID': 'owned-mixed-run', 'BIZ_DATE': '2026-10-18',
                'LOAD_TEST_TENANT_ID': 'tenant-a', 'MODULES_CSV': modules,
                'TRIGGER_JOB_CODE': 'trigger_job', 'TRIGGER_DURATION_SECONDS': '30',
                'PROCESS_LAUNCH_RPS': '1', 'DISPATCH_LAUNCH_RPS': '1', 'ATOMIC_LAUNCH_RPS': '1',
                'TRIGGER_LAUNCH_RPS': '3', 'TRIGGER_READ_RPS': '1', 'BIZ_DATE_CARDINALITY': '180',
                'TRIGGER_BASE_URL': 'http://localhost:28081', 'CONSOLE_BASE_URL': 'http://localhost:28080',
                'ORCHESTRATOR_BASE_URL': 'http://localhost:28082', 'INTERNAL_SECRET': 'test-secret',
                'PROCESS_PARAMS': str(root / 'process.json'), 'DISPATCH_PARAMS': str(root / 'dispatch.json'),
                'DISPATCH_FILE_IDS_CSV': '1,2', 'WRITE_P95_MS': '500', 'MAX_ERROR_PCT': '0',
                'CALLS': str(root / 'calls.txt'), 'MVN_ARGS': str(root / 'mvn-args.txt'),
                'FAILED_JOB': failed_job, 'GATLING_EXIT': str(gatling_exit),
                'SAMPLER_EXIT': str(sampler_exit),
                'WAIT_TERMINAL_ABORT_ON_STABLE_SHORTFALL': abort_on_failure,
            }
            result = subprocess.run(['bash', '-c', shell + function + '\nrun_mixed_pressure\n'],
                                    text=True, capture_output=True, env=environment)
            args = (root / 'mvn-args.txt').read_text().splitlines() if (root / 'mvn-args.txt').exists() else []
            calls = (root / 'calls.txt').read_text().splitlines() if (root / 'calls.txt').exists() else []
            return result, args, calls

    def test_all_selected_workflow_ids_and_run_id_reach_gatling(self):
        result, args, calls = self.run_mixed()
        self.assertEqual(result.returncode, 0, result.stderr)
        for module, identity in [('process', 101), ('dispatch', 102), ('atomic', 103), ('trigger', 104)]:
            self.assertIn(f'-Dcontrol.{module}.workflowDefinitionId={identity}', args)
        self.assertIn('-Dload.runId=owned-mixed-run', args)
        self.assertIn('resolve:tenant-a:trigger_job', calls)

    def test_missing_managed_workflow_rejects_before_sampler_or_load(self):
        result, args, calls = self.run_mixed(failed_job='lt_dispatch_local_job')
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(args, [])
        self.assertNotIn('sampler', calls)

    def test_disabled_modules_are_not_resolved(self):
        result, args, calls = self.run_mixed(modules='process')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('-Dcontrol.process.workflowDefinitionId=101', args)
        self.assertEqual([c for c in calls if c.startswith('resolve:')], ['resolve:tenant-a:lt_process_sql_job'])

    def test_gatling_failure_returns_without_waiting_for_impossible_target(self):
        result, _, calls = self.run_mixed(gatling_exit=9, abort_on_failure='1')
        self.assertEqual(result.returncode, 9, result.stderr)
        self.assertNotIn('terminal:mixed', calls)
        self.assertNotIn('success:mixed', calls)
        self.assertIn('cleanup-skip:1', calls)

    def test_generic_gatling_failure_still_collects_business_results(self):
        result, _, calls = self.run_mixed(gatling_exit=9)
        self.assertEqual(result.returncode, 9, result.stderr)
        self.assertIn('terminal:mixed', calls)
        self.assertIn('success:mixed', calls)

    def test_failed_backlog_sampler_fails_result_after_business_collection(self):
        result, _, calls = self.run_mixed(sampler_exit=7)
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('terminal:mixed', calls)
        self.assertIn('success:mixed', calls)
        self.assertIn('cleanup-skip:1', calls)
        self.assertIn('sampler-status:failed:7', calls)
        self.assertIn('scheduler backlog sampler failed', result.stderr)

    def test_gatling_failure_remains_primary_when_sampler_also_fails(self):
        result, _, calls = self.run_mixed(gatling_exit=9, sampler_exit=7)
        self.assertEqual(result.returncode, 9, result.stdout + result.stderr)
        self.assertIn('cleanup-skip:1', calls)

    def test_successful_backlog_sampler_is_recorded(self):
        result, _, calls = self.run_mixed()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('sampler-status:complete', calls)

    def test_process_payload_uses_the_selected_workflow_business_date(self):
        result, _, calls = self.run_mixed()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('process-date:#{bizDate}', calls)


class DatabasePressureSamplerTest(unittest.TestCase):
    def test_failed_query_is_recorded_and_later_samples_continue(self):
        function = re.search(r'(?ms)^pg_pressure_sampler\(\) \{.*?^\}', BENCHMARK.read_text()).group()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            shell = r'''
set -euo pipefail
psql_platform() {
  if [[ ! -e "$COUNTER" ]]; then touch "$COUNTER"; return 7; fi
  printf '2026-11-10 00:00:00+00|100|1|0|0|1|0|0|0|0|0|0|0|0|0|0\n'
}
sleep() {
  if [[ ! -e "$SLEEP_COUNTER" ]]; then touch "$SLEEP_COUNTER"; return 0; fi
  return 23
}
'''
            environment = {'PATH': os.environ['PATH'], 'LOAD_DIR': temporary,
                           'PG_SAMPLE_INTERVAL_SECONDS': '1', 'COUNTER': str(root / 'query'),
                           'SLEEP_COUNTER': str(root / 'sleep')}
            result = subprocess.run(
                ['bash', '-c', shell + function + '\npg_pressure_sampler "$1" "$2"\n',
                 'sampler-test', str(root / 'samples.csv'), str(root / 'errors.log')],
                text=True, capture_output=True, env=environment)
            self.assertEqual(result.returncode, 23, result.stdout + result.stderr)
            self.assertTrue((root / 'errors.log').exists())
            self.assertIn('query failed', (root / 'errors.log').read_text())
            self.assertIn('|100|1|0|', (root / 'samples.csv').read_text())

    def run_stop(self, *, samples, errors, terminate_early=False):
        function = re.search(r'(?ms)^stop_pg_pressure_sampler\(\) \{.*?^\}', BENCHMARK.read_text()).group()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'pg-pressure-samples.csv').write_text(samples)
            (root / 'pg-pressure-sample-errors.log').write_text(errors)
            shell = r'''
set -u
sleep 60 &
PG_SAMPLER_PID=$!
if [[ "$TERMINATE_EARLY" == 1 ]]; then kill "$PG_SAMPLER_PID"; wait "$PG_SAMPLER_PID" 2>/dev/null || true; fi
'''
            shell += function + r'''
rc=0
stop_pg_pressure_sampler || rc=$?
printf 'status:%s cleanup-skip:%s\n' "$PG_SAMPLER_STATUS" "${SKIP_AUTO_CLEANUP:-0}"
exit "$rc"
'''
            return subprocess.run(['bash', '-c', shell], text=True, capture_output=True,
                                  env={'PATH': os.environ['PATH'], 'LOG_DIR': temporary,
                                       'TERMINATE_EARLY': str(int(terminate_early))})

    def test_sampler_outcome_distinguishes_complete_and_invalid_evidence(self):
        complete = self.run_stop(samples='header\nsample\n', errors='')
        self.assertEqual(complete.returncode, 0, complete.stdout + complete.stderr)
        self.assertIn('status:complete cleanup-skip:0', complete.stdout)
        incomplete = self.run_stop(samples='header\nsample\n', errors='query failed\n')
        self.assertNotEqual(incomplete.returncode, 0)
        self.assertIn('status:incomplete cleanup-skip:1', incomplete.stdout)
        missing = self.run_stop(samples='header\n', errors='')
        self.assertNotEqual(missing.returncode, 0)
        self.assertIn('status:no-samples cleanup-skip:1', missing.stdout)
        stopped = self.run_stop(samples='header\nsample\n', errors='', terminate_early=True)
        self.assertNotEqual(stopped.returncode, 0)
        self.assertIn('status:stopped-unexpectedly cleanup-skip:1', stopped.stdout)


class TriggerPressureSamplerTest(unittest.TestCase):
    def run_trigger(self, *, sampler_exit, gatling_exit=0):
        function = re.search(r'(?ms)^run_trigger_pressure\(\) \{.*?^\}', BENCHMARK.read_text()).group()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'scripts').mkdir()
            sampler = root / 'scripts/sample-scheduler-backlog.sh'
            sampler.write_text('#!/usr/bin/env bash\nexit "$SAMPLER_EXIT"\n')
            shell = r'''
set -euo pipefail
trap 'printf "cleanup-skip:%s\nsampler-status:%s\n" "${SKIP_AUTO_CLEANUP:-0}" "${SCHEDULER_SAMPLER_STATUS:-not-run}"' EXIT
resolve_single_job_workflow_id() { echo 104; }
mvn() { return "$GATLING_EXIT"; }
'''
            environment = {
                'PATH': os.environ['PATH'], 'LOAD_DIR': temporary, 'LOG_DIR': temporary,
                'TRIGGER_JOB_CODE': 'trigger_job', 'TRIGGER_DURATION_SECONDS': '1',
                'LOAD_TEST_TENANT_ID': 'tenant-a', 'TRIGGER_LAUNCH_RPS': '1',
                'TRIGGER_READ_RPS': '1', 'TRIGGER_BASE_URL': 'http://localhost:28081',
                'CONSOLE_BASE_URL': 'http://localhost:28080',
                'ORCHESTRATOR_BASE_URL': 'http://localhost:28082', 'INTERNAL_SECRET': 'test-secret',
                'RUN_ID': 'test', 'BIZ_DATE': '2026-10-18', 'SCHEDULING_CONSOLE_READS': 'false',
                'MAX_ERROR_PCT': '0', 'TOKEN': 'test-token', 'SAMPLER_EXIT': str(sampler_exit),
                'GATLING_EXIT': str(gatling_exit),
            }
            return subprocess.run(['bash', '-c', shell + function + '\nrun_trigger_pressure params.json\n'],
                                  text=True, capture_output=True, env=environment)

    def test_failed_sampler_fails_and_preserves_data(self):
        result = self.run_trigger(sampler_exit=7)
        self.assertEqual(result.returncode, 7, result.stdout + result.stderr)
        self.assertIn('cleanup-skip:1', result.stdout)
        self.assertIn('sampler-status:failed:7', result.stdout)

    def test_success_and_competing_failure(self):
        success = self.run_trigger(sampler_exit=0)
        self.assertEqual(success.returncode, 0, success.stdout + success.stderr)
        self.assertIn('sampler-status:complete', success.stdout)
        failed = self.run_trigger(sampler_exit=7, gatling_exit=9)
        self.assertEqual(failed.returncode, 9, failed.stdout + failed.stderr)
        self.assertIn('cleanup-skip:1', failed.stdout)


class MixedPressureCompletionCountTest(unittest.TestCase):
    def run_success_check(self, counts, expected):
        function = re.search(r'(?ms)^assert_run_success\(\) \{.*?^\}', BENCHMARK.read_text()).group()
        shell = 'set -eu\npsql_platform() { printf "%s\\n" "$TEST_COUNTS"; }\n'
        return subprocess.run(['bash', '-c', shell + function + '\nassert_run_success mixed\n'],
                              text=True, capture_output=True,
                              env={'PATH': os.environ['PATH'], 'LOAD_TEST_TENANT_ID': 'tenant-a',
                                   'RUN_ID': 'owned-run', 'LOAD_DIR': str(ROOT / 'load-tests'),
                                   'TEST_COUNTS': counts,
                                   'WAIT_TERMINAL_EXPECTED_TRIGGER_REQUESTS': str(expected)})

    def test_subset_of_successful_children_does_not_satisfy_capacity_target(self):
        result = self.run_success_check('1|1|1', 2)
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_all_expected_children_must_finish_successfully(self):
        self.assertEqual(self.run_success_check('2|2|2', 2).returncode, 0)
        self.assertNotEqual(self.run_success_check('2|1|1', 2).returncode, 0)

    def test_unbounded_exploration_keeps_its_minimum_instance_semantics(self):
        self.assertEqual(self.run_success_check('1|1|1', 0).returncode, 0)


class BenchmarkReportRequestCountTest(unittest.TestCase):
    def render_report(self, *, mode, modules, users='1', atomic_jobs='atomic_sql_demo', expected='0'):
        source = BENCHMARK.read_text()
        report_function = re.search(r'(?ms)^write_report\(\) \{.*?^\}', source).group()
        count_function = re.search(r'(?ms)^report_expected_end_to_end_requests\(\) \{.*?^\}', source)
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name in ('kafka-lag-before.txt', 'kafka-lag-after.txt', 'pg-pressure-before.txt',
                         'pg-pressure-after.txt', 'pg-pressure-samples.csv'):
                (root / name).write_text('')
            shell = '''set -eu
csv_contains() { [[ ",$2," == *",$1,"* ]]; }
psql_platform() { :; }
psql_business() { :; }
append_pg_pressure_delta() { :; }
'''
            if count_function:
                shell += count_function.group() + '\n'
            shell += report_function + '\nwrite_report\n'
            environment = {
                'PATH': os.environ['PATH'], 'REPORT': str(root / 'report.md'),
                'LOG_DIR': temporary, 'LOAD_DIR': str(ROOT / 'load-tests'),
                'RUN_ID': 'test-run', 'RUN_STARTED_AT': '2026-11-09T00:00:00Z',
                'CONTROL_PLANE_MODE': mode, 'MODULES_CSV': modules, 'USERS': users,
                'ATOMIC_JOBS_CSV': atomic_jobs, 'RAMP_SECONDS': '1',
                'PROCESS_LAUNCH_RPS': '1', 'DISPATCH_LAUNCH_RPS': '1',
                'ATOMIC_LAUNCH_RPS': '1', 'DISPATCH_FIXTURE_COUNT': '1',
                'TRIGGER_JOB_CODE': 'atomic_sql_demo', 'TRIGGER_LAUNCH_RPS': '1',
                'TRIGGER_READ_RPS': '1', 'TRIGGER_DURATION_SECONDS': '30',
                'WAIT_TERMINAL_EXPECTED_TRIGGER_REQUESTS': expected,
                'BIZ_DATE_CARDINALITY': '1', 'BIZ_DATE': '2026-11-09',
                'SCHEDULING_CONSOLE_READS': 'false', 'SKIP_AUTO_CLEANUP': '1',
                'LOAD_TEST_TENANT_ID': 'test-tenant', 'PG_SAMPLE_INTERVAL_SECONDS': '5',
            }
            result = subprocess.run(['bash', '-c', shell], text=True, capture_output=True, env=environment)
            self.assertEqual(result.returncode, 0, result.stderr)
            return (root / 'report.md').read_text()

    def test_sequential_single_process_reports_one_expected_request(self):
        report = self.render_report(mode='sequential', modules='process')
        self.assertIn('- Expected end-to-end launch requests: 1', report)

    def test_sequential_counts_selected_pipeline_jobs(self):
        report = self.render_report(mode='sequential', modules='process,dispatch,atomic,trigger',
                                    users='4', atomic_jobs='atomic_a,atomic_b')
        self.assertIn('- Expected end-to-end launch requests: 16', report)

    def test_parallel_preserves_existing_expected_count(self):
        report = self.render_report(mode='parallel', modules='process', expected='180')
        self.assertIn('- Expected end-to-end launch requests: 180', report)


class KafkaLagContainerSelectionTest(unittest.TestCase):
    def run_snapshot(self, *, container=None, failing_container='', host_cli=False, host_fails=False,
                     script=BENCHMARK):
        function = re.search(r'(?ms)^kafka_lag_snapshot\(\) \{.*?^\}', script.read_text()).group()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            docker = root / 'docker'
            docker.write_text('''#!/usr/bin/env bash
printf 'docker:%s\\n' "$*" >> "$CALLS"
if [[ "$1" == ps ]]; then
  printf '%s\\n' batch-kafka isolated-kafka
elif [[ "$1" == exec ]]; then
  [[ "$3" != "$FAILING_CONTAINER" ]] || exit 1
  printf 'GROUP LAG\\nbatch-worker-process 2\\n'
else
  exit 1
fi
''')
            docker.chmod(0o700)
            cli = root / 'host-kafka-consumer-groups'
            if host_cli:
                cli.write_text('''#!/usr/bin/env bash
printf 'host:%s\\n' "$*" >> "$CALLS"
[[ "$HOST_FAILS" != 1 ]] || exit 1
printf 'GROUP LAG\\nbatch-worker-process 1\\n'
''')
                cli.chmod(0o700)
            environment = {
                'PATH': f'{root}:/usr/bin:/bin', 'CALLS': str(root / 'calls'),
                'KAFKA_HOST_BOOTSTRAP': '127.0.0.1:29092',
                'KAFKA_CONTAINER_BOOTSTRAP': 'kafka:9092',
                'KAFKA_CONTAINER_BIN_DIR': '/opt/kafka/bin',
                'KAFKA_LAG_GROUP_REGEX': 'batch-worker',
                'FAILING_CONTAINER': failing_container,
                'HOST_FAILS': '1' if host_fails else '0',
            }
            if container is not None:
                environment['KAFKA_CONTAINER'] = container
            if host_cli:
                environment['KAFKA_CONSUMER_GROUPS_BIN'] = str(cli)
            result = subprocess.run(['bash', '-c', 'set -eu\n' + function + '\nkafka_lag_snapshot\n'],
                                    text=True, capture_output=True, env=environment)
            calls = (root / 'calls').read_text().splitlines()
            return result, calls

    def test_explicit_container_wins_over_first_discovered_shared_container(self):
        result, calls = self.run_snapshot(container='isolated-kafka')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, ['docker:exec -i isolated-kafka /opt/kafka/bin/kafka-consumer-groups.sh '
                                 '--bootstrap-server kafka:9092 --describe --all-groups'])
        self.assertIn('batch-worker-process 2', result.stdout)

    def test_failed_explicit_container_does_not_fall_back_to_shared(self):
        result, calls = self.run_snapshot(container='isolated-kafka', failing_container='isolated-kafka')
        self.assertIn('kafka lag unavailable', result.stdout)
        self.assertEqual(len(calls), 1)
        self.assertIn('exec -i isolated-kafka ', calls[0])

    def test_unspecified_container_keeps_existing_discovery(self):
        result, calls = self.run_snapshot()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(calls[0].startswith('docker:ps '))
        self.assertIn('exec -i batch-kafka ', calls[1])

    def test_host_cli_takes_priority_and_uses_host_bootstrap(self):
        result, calls = self.run_snapshot(container='isolated-kafka', host_cli=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(calls, ['host:--bootstrap-server 127.0.0.1:29092 --describe --all-groups'])
        self.assertIn('batch-worker-process 1', result.stdout)

    def test_failed_host_cli_uses_only_explicit_container(self):
        result, calls = self.run_snapshot(container='isolated-kafka', host_cli=True, host_fails=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(calls), 2)
        self.assertIn('exec -i isolated-kafka ', calls[1])

    def test_process_benchmark_uses_explicit_container(self):
        script = ROOT / 'load-tests/scripts/run-process-worker-benchmark.sh'
        result, calls = self.run_snapshot(container='isolated-kafka', script=script)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertIn('exec -i isolated-kafka ', calls[0])

    def test_process_benchmark_does_not_fallback_after_explicit_failure(self):
        script = ROOT / 'load-tests/scripts/run-process-worker-benchmark.sh'
        result, calls = self.run_snapshot(
            container='isolated-kafka', failing_container='isolated-kafka', script=script)
        self.assertIn('kafka lag unavailable', result.stdout)
        self.assertEqual(len(calls), 1)
        self.assertIn('exec -i isolated-kafka ', calls[0])


class SoakKafkaLagTest(unittest.TestCase):
    def run_check(self, output, *, fail=False):
        script = ROOT / 'load-tests/scripts/monitor-soak.sh'
        function = re.search(r'(?ms)^check_kafka_lag\(\) \{.*?^\}', script.read_text()).group()
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            docker = root / 'docker'
            docker.write_text('''#!/usr/bin/env bash
printf '%s\\n' "$*" >> "$CALLS"
if [[ "$1" == ps ]]; then printf '%s\\n' batch-kafka isolated-kafka; exit; fi
if [[ "$1" == exec ]]; then
  [[ "$KAFKA_FAIL" != 1 ]] || exit 1
  printf '%s\\n' "$KAFKA_OUTPUT"; exit
fi
exit 1
''')
            docker.chmod(0o700)
            environment = {
                'PATH': f'{root}:/usr/bin:/bin', 'CALLS': str(root / 'calls'),
                'KAFKA_CONTAINER': 'isolated-kafka', 'KAFKA_OUTPUT': output,
                'KAFKA_FAIL': '1' if fail else '0',
                'KAFKA_HOST_BOOTSTRAP': '127.0.0.1:29092',
                'KAFKA_CONTAINER_BOOTSTRAP': 'kafka:9092',
                'KAFKA_CONTAINER_BIN_DIR': '/opt/kafka/bin',
                'KAFKA_LAG_THRESHOLD': '100', 'KAFKA_LAG_BREACH_SECONDS': '30',
            }
            shell = ('set -uo pipefail\n' + function
                     + '\nkafka_breach_since=1\ncheck_kafka_lag\nprintf "since=%s\\n" "$kafka_breach_since"\n')
            result = subprocess.run(['bash', '-c', shell], text=True, capture_output=True, env=environment)
            return result, (root / 'calls').read_text().splitlines()

    def test_unknown_lag_is_reported_and_uses_explicit_container(self):
        result, calls = self.run_check('GROUP TOPIC PART CURRENT END LAG\nworker topic 0 - 1 -')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('since=0', result.stdout)
        self.assertIn('kafka lag unavailable', result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertIn('exec -i isolated-kafka ', calls[0])

    def test_observed_zero_lag_resets_breach(self):
        result, calls = self.run_check('GROUP TOPIC PART CURRENT END LAG\nworker topic 0 1 1 0')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('since=0', result.stdout)
        self.assertIn('exec -i isolated-kafka ', calls[0])

    def test_partial_lag_is_reported(self):
        result, _ = self.run_check(
            'GROUP TOPIC PART CURRENT END LAG\nworker topic 0 1 1 0\nworker topic 1 - 1 -')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('since=0', result.stdout)
        self.assertIn('kafka lag incomplete', result.stderr)

    def test_failed_explicit_container_is_unavailable_without_discovery(self):
        result, calls = self.run_check('', fail=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('kafka lag unavailable', result.stderr)
        self.assertEqual(len(calls), 1)
        self.assertIn('exec -i isolated-kafka ', calls[0])


class MixedPressureBusinessDateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        source = SIMULATION.read_text()
        start = source.index('  private static Iterator<Map<String, Object>> feeder(String module) {')
        end = source.index('\n  private static ', start + 1)
        feeder = source[start:end]
        sequences = '\n'.join(re.findall(
            r'(?m)^  private static final AtomicLong [A-Z_]+ = new AtomicLong\(\);$', source))
        cls.temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory = Path(cls.temporary.name)
        harness = '''
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.*;
public class MixedDateHarness {
  static final int BIZ_DATE_CARDINALITY = Integer.parseInt(System.getProperty("cardinality", "180"));
  static final List<String> DISPATCH_FILE_IDS = IntStream.range(0, 200).mapToObj(Integer::toString).toList();
  static class GatlingConfig { static final String BIZ_DATE = "2026-10-18"; static final String RUN_ID = "owned-run"; }
''' + sequences + '\n' + feeder + '''
  public static void main(String[] args) throws Exception {
    Iterator<Map<String,Object>> atomic = feeder("atomic"), trigger = feeder("trigger");
    if (args[0].equals("independent")) {
      Set<Object> dates = new HashSet<>();
      for (int i=0; i<90; i++) {
        if (!dates.add(trigger.next().get("bizDate"))) throw new AssertionError("duplicate trigger date");
        if (i<30 && !dates.add(atomic.next().get("bizDate"))) throw new AssertionError("atomic/trigger Workflow date collision");
      }
      if (dates.size()!=120) throw new AssertionError("expected 120 independent launches");
    } else if (args[0].equals("dispatch")) {
      for (int i=0; i<5; i++) trigger.next();
      Iterator<Map<String,Object>> dispatch = feeder("dispatch");
      if (!dispatch.next().get("fileId").equals("0") || !dispatch.next().get("fileId").equals("1"))
        throw new AssertionError("global date allocation must not consume dispatch file indexes");
    } else if (args[0].equals("hotspot")) {
      for (int i=0; i<20; i++)
        if (!atomic.next().get("bizDate").equals("2026-10-18") || !trigger.next().get("bizDate").equals("2026-10-18"))
          throw new AssertionError("cardinality=1 must keep the deduplication workload");
    } else {
      Set<Object> dates = ConcurrentHashMap.newKeySet();
      ExecutorService pool = Executors.newFixedThreadPool(4);
      List<Future<?>> futures = new ArrayList<>();
      try {
        for (int worker=0; worker<4; worker++) {
          Iterator<Map<String,Object>> iterator = feeder(worker%2==0 ? "atomic" : "trigger");
          futures.add(pool.submit(() -> {
            for (int i=0; i<45; i++)
              if (!dates.add(iterator.next().get("bizDate"))) throw new AssertionError("concurrent date collision");
          }));
        }
        for (Future<?> future : futures) future.get();
        if (dates.size()!=180) throw new AssertionError("expected 180 unique dates");
      } finally { pool.shutdownNow(); }
    }
  }
}
'''
        path = cls.directory / 'MixedDateHarness.java'
        path.write_text(harness)
        result = subprocess.run(['javac', '-d', str(cls.directory), str(path)], text=True, capture_output=True)
        if result.returncode:
            raise AssertionError(result.stderr)

    def assert_case(self, case, cardinality=180):
        result = subprocess.run(['java', f'-Dcardinality={cardinality}', '-cp', str(self.directory),
                                 'MixedDateHarness', case], text=True, capture_output=True)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_shared_atomic_workflow_has_independent_business_dates(self):
        self.assert_case('independent')

    def test_concurrent_feeders_do_not_share_workflow_business_days(self):
        self.assert_case('concurrent')

    def test_dispatch_keeps_its_own_file_fixture_sequence(self):
        self.assert_case('dispatch')

    def test_cardinality_one_keeps_the_deduplication_workload(self):
        self.assert_case('hotspot', cardinality=1)

# ───── test_dr_drill_rls_rebuild.py ─────

SCRIPT = ROOT / "scripts/db/backup/dr-drill.sh"


class DrDrillRlsRebuildTest(unittest.TestCase):
    def run_rebuild(self, docker_status=0, script_exists=True):
        source = SCRIPT.read_text()
        start = source.index("  # §2.1 step4:")
        end = source.index("\nfi\nRTO=", start)
        section = source[start:end]
        function = re.search(r"(?ms)^restore_business_rls\(\) \{.*?^\}", source)
        with tempfile.TemporaryDirectory(prefix="dr-rls-unit-") as directory:
            sql = Path(directory) / "rls.sql"
            if script_exists:
                sql.write_text("SELECT 1;\n")
            env = os.environ.copy()
            env.update({"RLS_SQL": str(sql), "DOCKER_STATUS": str(docker_status)})
            code = """
set -uo pipefail
PG_PASSWORD=fixture-password
BIZ_WRITER_PASSWORD=fixture-password
BIZ_ADMIN_PASSWORD=fixture-password
PG_CONTAINER=fixture-postgres
PG_USER=fixture-user
TGT_BUSINESS=fixture_business_dr
YELLOW= RED= GREEN= RESET=
fails=0 KEEP=0
checks=()
docker() {
  if [[ "$DOCKER_STATUS" != "0" ]]; then
    echo 'fixture RLS rebuild failure' >&2
  fi
  return "$DOCKER_STATUS"
}
""" + (function.group() if function else "") + "\n" + section + """
printf 'FAILS=%s KEEP=%s\n' "$fails" "$KEEP"
exit "$((fails > 0))"
"""
            return subprocess.run(["bash", "-c", code], env=env, capture_output=True, text=True, timeout=10)

    def test_failed_rebuild_fails_drill_and_preserves_restored_database(self):
        result = self.run_rebuild(docker_status=3)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("FAILS=1 KEEP=1", result.stdout)
        self.assertNotIn("✓ 已重跑 rls-phase-a.sql", result.stdout)
        self.assertIn("fixture RLS rebuild failure", result.stderr)

    def test_missing_rls_script_is_failure_instead_of_skip(self):
        result = self.run_rebuild(script_exists=False)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("FAILS=1 KEEP=1", result.stdout)
        self.assertNotIn("✓ 已重跑 rls-phase-a.sql", result.stdout)

    def test_successful_rebuild_does_not_force_keep_or_fail(self):
        result = self.run_rebuild()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("FAILS=0 KEEP=0", result.stdout)
        self.assertIn("✓ 已重跑 rls-phase-a.sql", result.stdout)
        self.assertNotIn("fixture-password", result.stdout + result.stderr)

    def test_pg_dump_failure_aborts_before_in_place_drop(self):
        source = SCRIPT.read_text()
        start = source.index("# ---- 2. 备份")
        end = source.index("# ---- 4. 恢复", start)
        section = source[start:end]
        code = f"""
set -uo pipefail
PG_PASSWORD=fixture-password
PG_CONTAINER=fixture-postgres
PG_USER=fixture-user
PLATFORM_DB=batch_platform
BUSINESS_DB=batch_business
HAS_BUSINESS=1
MODE=in-place
CONFIRM=1
CONFIRM_DATABASES=batch_platform,batch_business
BACKUP_DIR=""
INDB_DIR=/tmp/dr-unit
TS=20261229T000000Z
BLUE= YELLOW= RED= GREEN= RESET=
DROP_CALLED=0
adm_file() {{
  DROP_CALLED=1
  echo "DROP_CALLED_UNEXPECTEDLY:$1" >&2
}}
docker() {{
  if [[ "$*" == *"pg_dump"* ]]; then
    echo "simulated pg_dump disk full" >&2
    return 1
  fi
  return 0
}}
{section}
echo "SHOULD_NOT_REACH_HERE DROP_CALLED=$DROP_CALLED"
"""
        result = subprocess.run(["bash", "-c", code], capture_output=True, text=True, timeout=10)
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("DROP_CALLED_UNEXPECTEDLY", result.stderr)
        self.assertNotIn("SHOULD_NOT_REACH_HERE", result.stdout)
        self.assertIn("未触动任何现有库", result.stderr)

    def test_pg_restore_failure_marks_drill_failed_and_keeps_db(self):
        source = SCRIPT.read_text()
        fn = re.search(r"(?ms)^restore_db\(\) \{.*?^\}", source)
        self.assertIsNotNone(fn)
        code = f"""
set -uo pipefail
PG_PASSWORD=fixture-password
PG_CONTAINER=fixture-postgres
PG_USER=fixture-user
RED= YELLOW= GREEN= RESET=
fails=0 KEEP=0
checks=()
docker() {{
  echo "pg_restore: error: input file appears to be truncated" >&2
  return 1
}}
{fn.group()}
restore_db batch_platform_dr /tmp/fake.dump || true
printf 'FAILS=%s KEEP=%s CHECKS=%s\\n' "$fails" "$KEEP" "${{#checks[@]}}"
"""
        result = subprocess.run(["bash", "-c", code], capture_output=True, text=True, timeout=10)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("FAILS=1 KEEP=1 CHECKS=1", result.stdout)

    def test_pg_restore_failure_preserves_container_backup_dir_during_cleanup(self):
        source = SCRIPT.read_text()
        fn = re.search(r"(?ms)^restore_db\(\) \{.*?^\}", source)
        self.assertIsNotNone(fn)
        cleanup_start = source.index("# ---- 清理 ----")
        cleanup_end = source.index("# ---- RTO SLO", cleanup_start)
        cleanup_section = source[cleanup_start:cleanup_end]
        code = f"""
set -uo pipefail
PG_PASSWORD=fixture-password
PG_CONTAINER=fixture-postgres
PG_USER=fixture-user
MODE=in-place
HAS_BUSINESS=1
TGT_PLATFORM=batch_platform
TGT_BUSINESS=batch_business
INDB_DIR=/tmp/dr-drill-20261229T000000Z
RED= YELLOW= GREEN= RESET=
fails=0 KEEP=0
checks=()
adm_file() {{ :; }}
docker() {{
  if [[ "$*" == *"pg_restore"* ]]; then
    echo "pg_restore: error: simulated failure" >&2
    return 1
  fi
  if [[ "$*" == *"rm -rf"* ]]; then
    echo "UNEXPECTED_BACKUP_DELETE:$*" >&2
    return 0
  fi
  return 0
}}
{fn.group()}
restore_db "$TGT_PLATFORM" "$INDB_DIR/batch_platform.dump" || true
{cleanup_section}
printf 'FAILS=%s KEEP=%s\\n' "$fails" "$KEEP"
"""
        result = subprocess.run(["bash", "-c", code], capture_output=True, text=True, timeout=10)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("FAILS=1 KEEP=1", result.stdout)
        self.assertNotIn("UNEXPECTED_BACKUP_DELETE", result.stderr)
        self.assertIn("fixture-postgres:/tmp/dr-drill-20261229T000000Z", result.stderr)

    def test_baseline_query_failure_aborts_before_disaster(self):
        source = SCRIPT.read_text()
        helpers_start = source.index("check() {")
        helpers_end = source.index('echo "${BOLD}== 本地灾备演练', helpers_start)
        helpers = source[helpers_start:helpers_end]
        snap_start = source.index("# ---- 1. 事故前快照")
        snap_end = source.index("# ---- 2. 备份", snap_start)
        snap_section = source[snap_start:snap_end]
        code = f"""
set -uo pipefail
PLATFORM_DB=batch_platform
BUSINESS_DB=batch_business
HAS_BUSINESS=1
BLUE= YELLOW= RED= GREEN= RESET=
fails=0 KEEP=0
checks=()
q_file() {{ return 1; }}
{helpers}
{snap_section}
echo "SHOULD_NOT_REACH_BACKUP"
"""
        result = subprocess.run(["bash", "-c", code], capture_output=True, text=True, timeout=10)
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("SHOULD_NOT_REACH_BACKUP", result.stdout)
        self.assertIn("基线快照查询失败", result.stderr)

    def test_post_restore_query_failure_marks_failed_and_preserves_backup(self):
        source = SCRIPT.read_text()
        helpers_start = source.index("check() {")
        helpers_end = source.index('echo "${BOLD}== 本地灾备演练', helpers_start)
        helpers = source[helpers_start:helpers_end]
        verify_start = source.index("# ---- 5. 校验")
        verify_end = source.index("# ---- RTO SLO", verify_start)
        verify_and_cleanup = source[verify_start:verify_end]
        code = f"""
set -uo pipefail
PG_CONTAINER=fixture-postgres
MODE=in-place
HAS_BUSINESS=1
TGT_PLATFORM=batch_platform
TGT_BUSINESS=batch_business
INDB_DIR=/tmp/dr-drill-20261229T000001Z
BLUE= YELLOW= RED= GREEN= RESET=
SNAP_JOB=""
SNAP_OUTBOX=""
SNAP_FLYWAY=""
SNAP_BIZ=""
SNAP_POLICIES=""
fails=0 KEEP=0
checks=()
q_file() {{ return 1; }}
adm_file() {{ :; }}
docker() {{
  if [[ "$*" == *"rm -rf"* ]]; then
    echo "UNEXPECTED_BACKUP_DELETE:$*" >&2
  fi
  return 0
}}
{helpers}
{verify_and_cleanup}
printf 'FAILS=%s KEEP=%s\\n' "$fails" "$KEEP"
"""
        result = subprocess.run(["bash", "-c", code], capture_output=True, text=True, timeout=10)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("FAILS=5 KEEP=1", result.stdout)
        self.assertNotIn("UNEXPECTED_BACKUP_DELETE", result.stderr)
        self.assertIn("fixture-postgres:/tmp/dr-drill-20261229T000001Z", result.stderr)


if __name__ == "__main__":
    unittest.main()
