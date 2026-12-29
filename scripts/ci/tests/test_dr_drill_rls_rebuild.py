# 用途：Sim/容量/恢复脚本契约。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_dr_drill_rls_rebuild.py。
"""验证 DR 脚本的 RLS 重建结果传播；Docker 全部替身，不执行任何备份/恢复。"""

import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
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
