# 用途：验证后端 PR 分片输入指纹计算的确定性、隔离性与 fail-closed 行为。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_compute_pr_shard_hash.py。
from __future__ import annotations

import importlib.util
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "compute-pr-shard-hash.py"
SPEC = importlib.util.spec_from_file_location("compute_pr_shard_hash", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def git(cwd: Path, *args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=cwd, text=True).strip()


class ComputePrShardHashTest(unittest.TestCase):
    def _init_repo(self, root: Path) -> None:
        git(root, "init", "-q")
        (root / "pom.xml").write_text("<project/>\n", encoding="utf-8")
        (root / "batch-common").mkdir()
        (root / "batch-common" / "Common.java").write_text("class Common {}\n", encoding="utf-8")
        (root / "batch-orchestrator").mkdir()
        (root / "batch-orchestrator" / "Orch.java").write_text("class Orch {}\n", encoding="utf-8")
        (root / "batch-console-api").mkdir()
        (root / "batch-console-api" / "Api.java").write_text("class Api {}\n", encoding="utf-8")
        git(root, "add", ".")
        git(root, "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-qm", "init")

    def test_fail_closed_on_non_pr_events(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self._init_repo(root)
            for event in ("push", "merge_group", "workflow_dispatch"):
                eligible, key, _ = MODULE.compute_shard_fingerprint(
                    root, "a-main", event, "100", "abcdef123456"
                )
                self.assertFalse(eligible)
                self.assertEqual("", key)

    def test_console_change_invalidates_console_but_preserves_orchestrator_hash(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self._init_repo(root)
            _, orch_before, _ = MODULE.compute_shard_fingerprint(
                root, "a-main", "pull_request", "42", "11111111aaaa"
            )
            _, console_before, _ = MODULE.compute_shard_fingerprint(
                root, "b2-console", "pull_request", "42", "11111111aaaa"
            )

            (root / "batch-console-api" / "Api.java").write_text("class Api { int x; }\n", encoding="utf-8")
            git(root, "add", ".")
            git(root, "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-qm", "edit console")

            _, orch_after, _ = MODULE.compute_shard_fingerprint(
                root, "a-main", "pull_request", "42", "11111111aaaa"
            )
            _, console_after, _ = MODULE.compute_shard_fingerprint(
                root, "b2-console", "pull_request", "42", "11111111aaaa"
            )
            self.assertEqual(orch_before, orch_after)
            self.assertNotEqual(console_before, console_after)

    def test_upstream_common_or_base_sha_change_invalidates_all_shards(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self._init_repo(root)
            _, key_base1, _ = MODULE.compute_shard_fingerprint(
                root, "a-main", "pull_request", "42", "11111111aaaa"
            )
            _, key_base2, _ = MODULE.compute_shard_fingerprint(
                root, "a-main", "pull_request", "42", "22222222bbbb"
            )
            self.assertNotEqual(key_base1, key_base2)

            (root / "batch-common" / "Common.java").write_text("class Common { int v; }\n", encoding="utf-8")
            git(root, "add", ".")
            git(root, "-c", "user.name=Test", "-c", "user.email=test@example.com", "commit", "-qm", "edit common")
            _, key_after_common, _ = MODULE.compute_shard_fingerprint(
                root, "a-main", "pull_request", "42", "11111111aaaa"
            )
            self.assertNotEqual(key_base1, key_after_common)


if __name__ == "__main__":
    unittest.main()
