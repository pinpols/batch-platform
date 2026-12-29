# 用途：验证配对前端解析脚本的显式固定 SHA、严格模式禁回退与默认 PRxmain 回退逻辑。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_resolve_paired_frontend.py。
from __future__ import annotations

import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "scripts/ci/resolve-paired-frontend.sh"


class ResolvePairedFrontendTest(unittest.TestCase):
    """使用本地临时裸仓验证显式配对阻断与自动回退行为。"""

    def _create_bare_frontend(self, tmp: Path) -> tuple[Path, str, str]:
        work = tmp / "work"
        bare = tmp / "bare.git"
        subprocess.run(["git", "init", "--bare", str(bare)], check=True, stdout=subprocess.DEVNULL)
        subprocess.run(["git", "init", "-b", "main", str(work)], check=True, stdout=subprocess.DEVNULL)
        env = {
            **os.environ,
            "GIT_AUTHOR_NAME": "test",
            "GIT_AUTHOR_EMAIL": "test@example.com",
            "GIT_COMMITTER_NAME": "test",
            "GIT_COMMITTER_EMAIL": "test@example.com",
        }
        (work / "README.md").write_text("main\n", encoding="utf-8")
        subprocess.run(["git", "-C", str(work), "add", "."], check=True)
        subprocess.run(["git", "-C", str(work), "commit", "-m", "init"], check=True, env=env, stdout=subprocess.DEVNULL)
        main_sha = subprocess.check_output(["git", "-C", str(work), "rev-parse", "HEAD"], text=True).strip()
        subprocess.run(["git", "-C", str(work), "push", str(bare), "main"], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

        subprocess.run(["git", "-C", str(work), "checkout", "-b", "feature/paired"], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        (work / "README.md").write_text("paired\n", encoding="utf-8")
        subprocess.run(["git", "-C", str(work), "commit", "-am", "paired"], check=True, env=env, stdout=subprocess.DEVNULL)
        paired_sha = subprocess.check_output(["git", "-C", str(work), "rev-parse", "HEAD"], text=True).strip()
        subprocess.run(["git", "-C", str(work), "push", str(bare), "feature/paired"], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        return bare, main_sha, paired_sha

    def test_explicit_missing_branch_fails_closed_without_fallback(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bare, _, _ = self._create_bare_frontend(Path(tmp))
            out_file = Path(tmp) / "out.txt"
            proc = subprocess.run(
                ["bash", str(SCRIPT)],
                env={
                    **os.environ,
                    "FRONTEND_REPO_URL": str(bare),
                    "PR_BODY": "Paired-Frontend-Ref: feature/does-not-exist",
                    "GITHUB_OUTPUT": str(out_file),
                },
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(0, proc.returncode)
            self.assertIn("禁止静默回退", proc.stderr)

    def test_malformed_explicit_sha_and_ref_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bare, _, _ = self._create_bare_frontend(Path(tmp))
            for body in (
                "Paired-Frontend-SHA: 123bad",
                "Paired-Frontend-SHA:   ",
                "Paired-Frontend-Ref: bad ref with space",
            ):
                with self.subTest(body=body):
                    proc = subprocess.run(
                        ["bash", str(SCRIPT)],
                        env={
                            **os.environ,
                            "FRONTEND_REPO_URL": str(bare),
                            "PR_BODY": body,
                        },
                        capture_output=True,
                        text=True,
                    )
                    self.assertNotEqual(0, proc.returncode)
                    self.assertIn("禁止静默回退", proc.stderr)

    def test_explicit_paired_ref_and_default_fallback(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bare, main_sha, paired_sha = self._create_bare_frontend(Path(tmp))
            out_paired = Path(tmp) / "out_paired.txt"
            subprocess.run(
                ["bash", str(SCRIPT)],
                env={
                    **os.environ,
                    "FRONTEND_REPO_URL": str(bare),
                    "PR_BODY": "Paired-Frontend-Ref: feature/paired",
                    "GITHUB_OUTPUT": str(out_paired),
                },
                check=True,
                capture_output=True,
                text=True,
            )
            text_paired = out_paired.read_text(encoding="utf-8")
            self.assertIn(f"sha={paired_sha}", text_paired)
            self.assertIn("matrix_mode=PRxPR", text_paired)

            out_fallback = Path(tmp) / "out_fallback.txt"
            subprocess.run(
                ["bash", str(SCRIPT)],
                env={
                    **os.environ,
                    "FRONTEND_REPO_URL": str(bare),
                    "FRONTEND_BRANCH": "feature/no-frontend-branch",
                    "GITHUB_OUTPUT": str(out_fallback),
                },
                check=True,
                capture_output=True,
                text=True,
            )
            text_fb = out_fallback.read_text(encoding="utf-8")
            self.assertIn(f"sha={main_sha}", text_fb)
            self.assertIn("matrix_mode=PRxmain", text_fb)


if __name__ == "__main__":
    unittest.main()
