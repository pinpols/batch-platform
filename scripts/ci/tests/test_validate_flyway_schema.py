# 用途：验证 Flyway 迁移版本连续性和重复版本的门禁结果。
# 用法：在仓库根目录执行 python3 -m unittest scripts.ci.tests.test_validate_flyway_schema。
import hashlib
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).resolve().parents[1] / "validate-flyway-schema.sh"
SQL_DIFF_SCRIPT = Path(__file__).resolve().parents[1] / "flyway_sql_diff.py"
REPO_ROOT = Path(__file__).resolve().parents[3]
REAL_MIGRATION_DIR = REPO_ROOT / "db" / "migration"


class ValidateFlywaySchemaTest(unittest.TestCase):
    def run_guard(self, filenames: list[str]) -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory(prefix="flyway-schema-test-") as workdir:
            migrations = Path(workdir) / "db" / "migration"
            migrations.mkdir(parents=True)
            for name in filenames:
                (migrations / name).write_text("SELECT 1;\n", encoding="utf-8")
            return subprocess.run(
                ["bash", str(SCRIPT), "db/migration"],
                cwd=workdir,
                text=True,
                capture_output=True,
                check=False,
            )

    def test_consecutive_versions_pass(self) -> None:
        result = self.run_guard(["V1__first.sql", "V2__second.sql", "V3__third.sql"])
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_gap_is_rejected(self) -> None:
        result = self.run_guard(["V1__first.sql", "V3__third.sql"])
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("expected V2", result.stdout)

    def test_missing_first_version_is_rejected(self) -> None:
        result = self.run_guard(["V2__second.sql"])
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("expected V1", result.stdout)

    def test_duplicate_version_is_rejected(self) -> None:
        result = self.run_guard(["V1__first.sql", "V1__another.sql"])
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("duplicate migration version V1", result.stdout)

    def run_existing_ddl_guard(
        self, allow_existing: bool, add_gap: bool = False
    ) -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory(prefix="flyway-ddl-test-") as workdir:
            root = Path(workdir)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            original = migrations / "V1__first.sql"
            original.write_text("CREATE TABLE sample (id int);\n", encoding="utf-8")
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            subprocess.run(["git", "add", "db/migration"], cwd=root, check=True)
            subprocess.run(
                ["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                 "commit", "-q", "-m", "fixture"],
                cwd=root, check=True,
            )
            original.write_text("CREATE TABLE sample (id bigint);\n", encoding="utf-8")
            if add_gap:
                (migrations / "V3__third.sql").write_text("SELECT 1;\n", encoding="utf-8")
            env = os.environ.copy()
            env["BASE_REF"] = "HEAD"
            env["FLYWAY_ALLOW_EXISTING_DDL_CHANGES"] = str(allow_existing).lower()
            return subprocess.run(
                ["bash", str(SCRIPT), "db/migration"], cwd=root, env=env,
                text=True, capture_output=True, check=False,
            )

    def test_existing_ddl_changes_are_blocked_by_default(self) -> None:
        result = self.run_existing_ddl_guard(False)
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("existing migration file(s) modified", result.stdout)

    def test_removed_exception_cannot_allow_existing_ddl_changes(self) -> None:
        result = self.run_existing_ddl_guard(True)
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("existing migration file(s) modified", result.stdout)

    def test_old_exception_setting_does_not_allow_version_gap(self) -> None:
        result = self.run_existing_ddl_guard(True, add_gap=True)
        self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("expected V2", result.stdout)

    def test_missing_base_ref_in_git_repo_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory(prefix="flyway-base-ref-test-") as workdir:
            root = Path(workdir)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            (migrations / "V1__first.sql").write_text("SELECT 1;\n", encoding="utf-8")
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            env = os.environ.copy()
            env["BASE_REF"] = "refs/heads/nonexistent-base"
            result = subprocess.run(
                ["bash", str(SCRIPT), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("is not a valid commit", result.stdout)

    def _init_git_commit(self, root: Path, message: str) -> None:
        """在临时 Git 仓库中提交当前 db/migration 快照。"""
        subprocess.run(["git", "add", "-A", "db/migration"], cwd=root, check=True)
        subprocess.run(
            [
                "git",
                "-c",
                "user.name=Test",
                "-c",
                "user.email=test@example.invalid",
                "commit",
                "-q",
                "-m",
                message,
            ],
            cwd=root,
            check=True,
        )

    def _copy_real_baseline_migrations(self, target_dir: Path) -> None:
        """复制仓库当前 V1..V12 锁定基线迁移文件到目标目录。"""
        target_dir.mkdir(parents=True, exist_ok=True)
        for version in range(1, 13):
            matches = sorted(REAL_MIGRATION_DIR.glob(f"V{version}__*.sql"))
            self.assertEqual(len(matches), 1, f"expected single V{version} migration in {REAL_MIGRATION_DIR}")
            shutil.copy2(matches[0], target_dir / matches[0].name)

    def _write_manifest(self, root: Path, manifest_path: Path) -> None:
        """按 validate-flyway-schema.sh 相同规则生成 db/migration/V*.sql 的 SHA-256 清单。"""
        migrations = root / "db" / "migration"
        lines: list[str] = []
        for sql_file in sorted(migrations.glob("V*.sql"), key=lambda p: f"db/migration/{p.name}"):
            digest = hashlib.sha256(sql_file.read_bytes()).hexdigest()
            lines.append(f"{digest}  db/migration/{sql_file.name}")
        manifest_path.parent.mkdir(parents=True, exist_ok=True)
        manifest_path.write_text("\n".join(lines) + "\n", encoding="utf-8")

    def _setup_isolated_guard_repo(self, root: Path) -> Path:
        """在临时仓库中复制守卫脚本副本，便于用独立合成清单验证 PR-1 -> PR-2 切换与失活语义。"""
        ci_dir = root / "scripts" / "ci"
        ci_dir.mkdir(parents=True, exist_ok=True)
        guard_copy = ci_dir / "validate-flyway-schema.sh"
        shutil.copy2(SCRIPT, guard_copy)
        shutil.copy2(SQL_DIFF_SCRIPT, ci_dir / "flyway_sql_diff.py")
        return guard_copy

    def test_pinned_prelaunch_rebaseline_passes(self) -> None:
        """上线前旧链（含 V406）切换至与 PR-2b 锁定清单逐字节一致的 V1..V12 应放行。"""
        with tempfile.TemporaryDirectory(prefix="flyway-rebaseline-pass-") as workdir:
            root = Path(workdir)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            shutil.copy2(
                REAL_MIGRATION_DIR / "V1__create_schema.sql",
                migrations / "V1__create_schema.sql",
            )
            (migrations / "V406__create_job_definition_version.sql").write_text(
                "CREATE TABLE batch.legacy_v406 (id bigint);\n", encoding="utf-8"
            )
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "prelaunch-base")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            (migrations / "V406__create_job_definition_version.sql").unlink()
            self._copy_real_baseline_migrations(migrations)
            self._init_git_commit(root, "rebaseline-v1-v12-pr2b")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(SCRIPT), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn(
                "Verified pinned pre-launch Flyway PR-2b capacity-hardening manifest (V1..V12)",
                result.stdout,
            )

    def test_pinned_prelaunch_pr2_slimming_from_pr1_base_passes(self) -> None:
        """BASE_REF 精确匹配 PR-1 清单且当前迁移精确匹配 PR-2 清单时应放行。"""
        with tempfile.TemporaryDirectory(prefix="flyway-pr2-from-pr1-pass-") as workdir:
            root = Path(workdir)
            guard = self._setup_isolated_guard_repo(root)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            (migrations / "V1__create_schema.sql").write_text("CREATE SCHEMA batch;\n", encoding="utf-8")
            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint, legacy boolean);\n", encoding="utf-8"
            )
            self._write_manifest(root, root / "scripts" / "ci" / "baselines" / "flyway-rebaseline-2026-12-31.txt")
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "pr1-base")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint);\n", encoding="utf-8"
            )
            self._write_manifest(root, root / "scripts" / "ci" / "baselines" / "flyway-pr2-slimming-2026-12-31.txt")
            self._init_git_commit(root, "pr2-slimming")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(guard), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("Verified pinned pre-launch Flyway PR-2 slimming manifest (V1..V12)", result.stdout)

    def test_pinned_prelaunch_pr2_slimming_from_pr1_base_tamper_fails_closed(self) -> None:
        """PR-1 -> PR-2 切换中任一字节偏离 PR-2 锁定清单必须 fail-closed 阻断。"""
        with tempfile.TemporaryDirectory(prefix="flyway-pr2-from-pr1-tamper-") as workdir:
            root = Path(workdir)
            guard = self._setup_isolated_guard_repo(root)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            (migrations / "V1__create_schema.sql").write_text("CREATE SCHEMA batch;\n", encoding="utf-8")
            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint, legacy boolean);\n", encoding="utf-8"
            )
            self._write_manifest(root, root / "scripts" / "ci" / "baselines" / "flyway-rebaseline-2026-12-31.txt")
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "pr1-base")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint);\n", encoding="utf-8"
            )
            self._write_manifest(root, root / "scripts" / "ci" / "baselines" / "flyway-pr2-slimming-2026-12-31.txt")
            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint, extra text);\n", encoding="utf-8"
            )
            self._init_git_commit(root, "pr2-tampered")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(guard), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertNotIn("Verified pinned pre-launch Flyway", result.stdout)
            self.assertIn("existing migration file(s) modified", result.stdout)

    def test_pinned_prelaunch_pr2_slimming_from_unmatched_base_fails_closed(self) -> None:
        """BASE_REF 既非旧 V406 链也不匹配 PR-1 清单时，即使当前文件匹配 PR-2 清单也必须阻断。"""
        with tempfile.TemporaryDirectory(prefix="flyway-pr2-unmatched-base-") as workdir:
            root = Path(workdir)
            guard = self._setup_isolated_guard_repo(root)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            (migrations / "V1__create_schema.sql").write_text("CREATE SCHEMA batch;\n", encoding="utf-8")
            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint, legacy boolean);\n", encoding="utf-8"
            )
            self._write_manifest(root, root / "scripts" / "ci" / "baselines" / "flyway-rebaseline-2026-12-31.txt")
            # 提交与 PR-1 清单不同的其他基线
            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint, other text);\n", encoding="utf-8"
            )
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "unmatched-base")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint);\n", encoding="utf-8"
            )
            self._write_manifest(root, root / "scripts" / "ci" / "baselines" / "flyway-pr2-slimming-2026-12-31.txt")
            self._init_git_commit(root, "switch-to-pr2-from-unmatched")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(guard), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertNotIn("Verified pinned pre-launch Flyway", result.stdout)
            self.assertIn("existing migration file(s) modified", result.stdout)

    def test_pinned_prelaunch_pr2b_hardening_from_pr2_base_passes(self) -> None:
        """BASE_REF 精确匹配 PR-2a 清单且当前迁移精确匹配 PR-2b 清单时应放行。"""
        with tempfile.TemporaryDirectory(prefix="flyway-pr2b-from-pr2-pass-") as workdir:
            root = Path(workdir)
            guard = self._setup_isolated_guard_repo(root)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            (migrations / "V1__create_schema.sql").write_text("CREATE SCHEMA batch;\n", encoding="utf-8")
            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint);\n", encoding="utf-8"
            )
            self._write_manifest(root, root / "scripts" / "ci" / "baselines" / "flyway-pr2-slimming-2026-12-31.txt")
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "pr2a-base")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint) WITH (fillfactor = 80);\n", encoding="utf-8"
            )
            self._write_manifest(
                root, root / "scripts" / "ci" / "baselines" / "flyway-pr2b-capacity-hardening-2026-12-31.txt"
            )
            self._init_git_commit(root, "pr2b-hardening")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(guard), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn(
                "Verified pinned pre-launch Flyway PR-2b capacity-hardening manifest (V1..V12)",
                result.stdout,
            )

    def test_pinned_prelaunch_pr2b_hardening_from_pr2_base_tamper_fails_closed(self) -> None:
        """PR-2a -> PR-2b 切换中任一字节偏离 PR-2b 锁定清单必须 fail-closed 阻断。"""
        with tempfile.TemporaryDirectory(prefix="flyway-pr2b-from-pr2-tamper-") as workdir:
            root = Path(workdir)
            guard = self._setup_isolated_guard_repo(root)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            (migrations / "V1__create_schema.sql").write_text("CREATE SCHEMA batch;\n", encoding="utf-8")
            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint);\n", encoding="utf-8"
            )
            self._write_manifest(root, root / "scripts" / "ci" / "baselines" / "flyway-pr2-slimming-2026-12-31.txt")
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "pr2a-base")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint) WITH (fillfactor = 80);\n", encoding="utf-8"
            )
            self._write_manifest(
                root, root / "scripts" / "ci" / "baselines" / "flyway-pr2b-capacity-hardening-2026-12-31.txt"
            )
            (migrations / "V2__platform_schemas_extensions_and_quartz.sql").write_text(
                "CREATE TABLE batch.sample (id bigint, tampered text) WITH (fillfactor = 80);\n", encoding="utf-8"
            )
            self._init_git_commit(root, "pr2b-tampered")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(guard), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertNotIn("Verified pinned pre-launch Flyway", result.stdout)
            self.assertIn("existing migration file(s) modified", result.stdout)

    def test_pinned_prelaunch_rebaseline_tamper_fails_closed(self) -> None:
        """上线前重整若任一基线文件相对锁定 SHA-256 清单被篡改，必须 fail-closed 阻断。"""
        with tempfile.TemporaryDirectory(prefix="flyway-rebaseline-tamper-") as workdir:
            root = Path(workdir)
            migrations = root / "db" / "migration"
            migrations.mkdir(parents=True)
            shutil.copy2(
                REAL_MIGRATION_DIR / "V1__create_schema.sql",
                migrations / "V1__create_schema.sql",
            )
            (migrations / "V406__create_job_definition_version.sql").write_text(
                "CREATE TABLE batch.legacy_v406 (id bigint);\n", encoding="utf-8"
            )
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "prelaunch-base")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            (migrations / "V406__create_job_definition_version.sql").unlink()
            self._copy_real_baseline_migrations(migrations)
            v2_file = migrations / "V2__platform_schemas_extensions_and_quartz.sql"
            v2_file.write_text(v2_file.read_text(encoding="utf-8") + "-- 篡改测试\n", encoding="utf-8")
            self._init_git_commit(root, "tampered-rebaseline")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(SCRIPT), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertNotIn("Verified pinned pre-launch Flyway", result.stdout)
            self.assertIn("existing migration file(s) modified", result.stdout)

    def test_pinned_prelaunch_rebaseline_is_inert_after_merge(self) -> None:
        """PR-2 合入 main 后 BASE_REF 不再含 V406 且不再匹配 PR-1 清单，放行分支永久失效，改写任意 V1..V12 均阻断。"""
        with tempfile.TemporaryDirectory(prefix="flyway-rebaseline-postmerge-") as workdir:
            root = Path(workdir)
            migrations = root / "db" / "migration"
            self._copy_real_baseline_migrations(migrations)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "post-merge-main")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            v2_file = migrations / "V2__platform_schemas_extensions_and_quartz.sql"
            v2_file.write_text(
                v2_file.read_text(encoding="utf-8") + "\nCREATE TABLE batch.unapproved_drift (id bigint);\n",
                encoding="utf-8",
            )
            self._init_git_commit(root, "modify-baseline-after-merge")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(SCRIPT), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertNotIn("Verified pinned pre-launch Flyway", result.stdout)
            self.assertIn("existing migration file(s) modified", result.stdout)

    def test_post_merge_incremental_v13_passes_without_rebaseline(self) -> None:
        """PR-2 合入 main 后新增 V13 增量迁移应正常通过且不触发一次性重整放行分支。"""
        with tempfile.TemporaryDirectory(prefix="flyway-postmerge-v13-") as workdir:
            root = Path(workdir)
            migrations = root / "db" / "migration"
            self._copy_real_baseline_migrations(migrations)
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)
            self._init_git_commit(root, "post-merge-main")
            subprocess.run(["git", "tag", "base-ref"], cwd=root, check=True)

            (migrations / "V13__incremental_example.sql").write_text("SELECT 1;\n", encoding="utf-8")
            self._init_git_commit(root, "add-v13")

            env = os.environ.copy()
            env["BASE_REF"] = "base-ref"
            result = subprocess.run(
                ["bash", str(SCRIPT), "db/migration"],
                cwd=root,
                env=env,
                text=True,
                capture_output=True,
                check=False,
            )
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertNotIn("Verified pinned pre-launch Flyway", result.stdout)


if __name__ == "__main__":
    unittest.main()
