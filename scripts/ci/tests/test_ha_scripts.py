#!/usr/bin/env python3
# 用途：验证 HA 部署与故障演练脚本的失败退出码、副本与 Ready 校验及 S3 读写闭环。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_ha_scripts.py。
from __future__ import annotations

import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
APPLY_SCRIPT = ROOT / "scripts/ha/apply-stage123.sh"
DRILL_SCRIPT = ROOT / "scripts/ha/failover-drill.sh"


def _write_executable(path: Path, content: str) -> None:
    path.write_text(content, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


class HaScriptsTest(unittest.TestCase):
    """覆盖 apply-stage123.sh 与 failover-drill.sh 的失败传播、副本/Ready 检查与 S3 读写校验。"""

    def _prepare_apply_dir(self, root: Path) -> Path:
        ha_dir = root / "ha"
        ha_dir.mkdir(parents=True)
        for name in (
            "00-namespaces.yaml",
            "10-postgres-zalando.yaml",
            "20-kafka-strimzi.yaml",
            "30-redis-failover.yaml",
            "40-oss-rustfs.yaml",
        ):
            (ha_dir / name).write_text("apiVersion: v1\nkind: List\nitems: []\n", encoding="utf-8")
        return ha_dir

    def _run_apply_with_mock_kubectl(self, fail_match: str | None) -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            ha_dir = self._prepare_apply_dir(tmp_path)
            bin_dir = tmp_path / "bin"
            bin_dir.mkdir()
            _write_executable(
                bin_dir / "kubectl",
                "#!/usr/bin/env bash\n"
                "args=\"$*\"\n"
                "if [[ -n \"${MOCK_FAIL_MATCH:-}\" && \"$args\" == *\"$MOCK_FAIL_MATCH\"* ]]; then\n"
                "  echo \"mock kubectl failed: $args\" >&2\n"
                "  exit 1\n"
                "fi\n"
                "if [[ \"$args\" == *\"wait --for=condition=Ready\"*\"postgresql/batch-pg\"* ]]; then\n"
                "  # 模拟 Zalando PG CR 不暴露 Ready condition，触发 rollout status 回退路径。\n"
                "  exit 1\n"
                "fi\n"
                "exit 0\n",
            )
            env = {
                **os.environ,
                "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}",
                "HA_DIR": str(ha_dir),
                "WAIT_TIMEOUT": "10s",
                "MOCK_FAIL_MATCH": fail_match or "",
            }
            return subprocess.run(
                ["bash", str(APPLY_SCRIPT)],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )

    def test_apply_stage123_fails_fast_when_pg_kafka_or_rustfs_not_ready(self) -> None:
        for component, needle in (
            ("postgres", "rollout status statefulset/batch-pg"),
            ("kafka", "wait --for=condition=Ready --timeout=10s kafka/batch-kafka"),
            ("rustfs", "rollout status statefulset/batch-oss"),
        ):
            with self.subTest(component=component):
                proc = self._run_apply_with_mock_kubectl(needle)
                self.assertNotEqual(0, proc.returncode, proc.stdout + proc.stderr)
                self.assertNotIn("全部 apply 完成", proc.stdout)

    def test_apply_stage123_succeeds_when_all_readiness_checks_pass(self) -> None:
        proc = self._run_apply_with_mock_kubectl(None)
        self.assertEqual(0, proc.returncode, proc.stdout + proc.stderr)
        self.assertIn("全部 apply 完成", proc.stdout)

    def _run_drill(
        self,
        target: str,
        *,
        sts_replicas: str = "4\t4",
        oss_pods: str = (
            "batch-oss-0\tRunning\tTrue\n"
            "batch-oss-1\tRunning\tTrue\n"
            "batch-oss-2\tRunning\tTrue\n"
            "batch-oss-3\tRunning\tTrue\n"
        ),
        kafka_pods: str = "batch-kafka-0\tRunning\tTrue\nbatch-kafka-1\tRunning\tTrue\n",
        s3_mode: str = "ok",
    ) -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            bin_dir = tmp_path / "bin"
            s3_store = tmp_path / "s3"
            bin_dir.mkdir()
            s3_store.mkdir()

            _write_executable(
                bin_dir / "kubectl",
                "#!/usr/bin/env bash\n"
                "args=\"$*\"\n"
                "if [[ \"$args\" == \"config current-context\" ]]; then\n"
                "  echo \"drill-staging\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"delete pod\"* ]]; then\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"get secret batch-oss-creds\"*\"RUSTFS_ACCESS_KEY\"* ]]; then\n"
                "  printf '%s' \"bW9jay1hay0x\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"get secret batch-oss-creds\"*\"RUSTFS_SECRET_KEY\"* ]]; then\n"
                "  printf '%s' \"bW9jay1zay0x\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"get statefulset batch-oss\"*\"readyReplicas\"* ]]; then\n"
                "  printf '%b\\n' \"$MOCK_STS_REPLICAS\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"get statefulset batch-oss\"*\".spec.replicas\"* ]]; then\n"
                "  printf '%s\\n' \"${MOCK_STS_REPLICAS%%$'\t'*}\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"-n oss get pods -l app.kubernetes.io/name=batch-oss\"*\".items[0].metadata.name\"* ]]; then\n"
                "  echo \"batch-oss-0\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"-n oss get pods -l app.kubernetes.io/name=batch-oss\"* ]]; then\n"
                "  printf '%b' \"$MOCK_OSS_PODS\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"-n kafka get pods -l strimzi.io/cluster=batch-kafka\"*\".items[0].metadata.name\"* ]]; then\n"
                "  echo \"batch-kafka-0\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$args\" == *\"-n kafka get pods -l strimzi.io/cluster=batch-kafka\"* ]]; then\n"
                "  printf '%b' \"$MOCK_KAFKA_PODS\"\n"
                "  exit 0\n"
                "fi\n"
                "echo \"unexpected kubectl call: $args\" >&2\n"
                "exit 1\n",
            )

            _write_executable(
                bin_dir / "aws",
                "#!/usr/bin/env bash\n"
                "set -euo pipefail\n"
                "src=\"\"\n"
                "dst=\"\"\n"
                "while [[ $# -gt 0 ]]; do\n"
                "  case \"$1\" in\n"
                "    --endpoint-url) shift ;;\n"
                "    s3|cp) ;;\n"
                "    *)\n"
                "      if [[ -z \"$src\" ]]; then src=\"$1\"; else dst=\"$1\"; fi\n"
                "      ;;\n"
                "  esac\n"
                "  shift\n"
                "done\n"
                "if [[ \"$src\" == \"-\" && \"$dst\" == s3://* ]]; then\n"
                "  [[ \"$MOCK_S3_MODE\" != \"fail-put\" ]] || exit 1\n"
                "  safe_key=\"${dst#s3://}\"\n"
                "  safe_key=\"${safe_key//\\//_}\"\n"
                "  cat > \"$MOCK_S3_STORE/$safe_key\"\n"
                "  exit 0\n"
                "fi\n"
                "if [[ \"$src\" == s3://* && \"$dst\" == \"-\" ]]; then\n"
                "  [[ \"$MOCK_S3_MODE\" != \"fail-get\" ]] || exit 1\n"
                "  safe_key=\"${src#s3://}\"\n"
                "  safe_key=\"${safe_key//\\//_}\"\n"
                "  if [[ \"$MOCK_S3_MODE\" == \"corrupt-get\" ]]; then\n"
                "    printf 'corrupted'\n"
                "  else\n"
                "    cat \"$MOCK_S3_STORE/$safe_key\"\n"
                "  fi\n"
                "  exit 0\n"
                "fi\n"
                "exit 1\n",
            )

            env = {
                **os.environ,
                "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}",
                "DRILL_POLL_INTERVAL": "0",
                "DRILL_TIMEOUT_OSS": "1",
                "DRILL_TIMEOUT_KAFKA": "1",
                "MOCK_STS_REPLICAS": sts_replicas,
                "MOCK_OSS_PODS": oss_pods,
                "MOCK_KAFKA_PODS": kafka_pods,
                "MOCK_S3_STORE": str(s3_store),
                "MOCK_S3_MODE": s3_mode,
            }
            return subprocess.run(
                [
                    "bash",
                    str(DRILL_SCRIPT),
                    target,
                    "--confirm-context",
                    "drill-staging",
                    "--confirm-namespaces",
                    "batch-data,kafka,redis,oss",
                ],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )

    def test_failover_drill_oss_passes_only_when_replicas_ready_and_s3_rw_succeed(self) -> None:
        ok_proc = self._run_drill("oss")
        self.assertEqual(0, ok_proc.returncode, ok_proc.stdout + ok_proc.stderr)
        self.assertIn("S3 读写探测通过", ok_proc.stdout)

    def test_failover_drill_oss_fails_when_ready_replicas_short(self) -> None:
        proc = self._run_drill("oss", sts_replicas="4\t3")
        self.assertNotEqual(0, proc.returncode, proc.stdout + proc.stderr)
        self.assertIn("StatefulSet 副本或 Pod Ready 未恢复", proc.stdout)

    def test_failover_drill_oss_fails_when_pod_running_but_not_ready(self) -> None:
        pods = (
            "batch-oss-0\tRunning\tTrue\n"
            "batch-oss-1\tRunning\tFalse\n"
            "batch-oss-2\tRunning\tTrue\n"
            "batch-oss-3\tRunning\tTrue\n"
        )
        proc = self._run_drill("oss", oss_pods=pods)
        self.assertNotEqual(0, proc.returncode, proc.stdout + proc.stderr)
        self.assertIn("StatefulSet 副本或 Pod Ready 未恢复", proc.stdout)

    def test_failover_drill_oss_fails_when_s3_read_write_fails_or_corrupts(self) -> None:
        for mode in ("fail-put", "fail-get", "corrupt-get"):
            with self.subTest(s3_mode=mode):
                proc = self._run_drill("oss", s3_mode=mode)
                self.assertNotEqual(0, proc.returncode, proc.stdout + proc.stderr)
                self.assertIn("S3 读写探测失败", proc.stdout)

    def test_failover_drill_kafka_requires_running_and_ready(self) -> None:
        ok_proc = self._run_drill("kafka")
        self.assertEqual(0, ok_proc.returncode, ok_proc.stdout + ok_proc.stderr)

        not_ready = self._run_drill(
            "kafka",
            kafka_pods="batch-kafka-0\tRunning\tTrue\nbatch-kafka-1\tRunning\tFalse\n",
        )
        self.assertNotEqual(0, not_ready.returncode, not_ready.stdout + not_ready.stderr)


if __name__ == "__main__":
    unittest.main()
