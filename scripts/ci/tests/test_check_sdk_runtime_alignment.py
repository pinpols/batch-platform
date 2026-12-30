# 用途：验证前端 Docker 构建镜像与 SDK 运行时版本对齐守卫。
# 用法：python3 -m unittest scripts/ci/tests/test_check_sdk_runtime_alignment.py。
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
BACKEND_FILES = (
    "scripts/ci/check-sdk-runtime-alignment.py",
    "sdk/typescript/package.json",
    "sdk/typescript/package-lock.json",
    "examples/self-hosted-sdk/sample-tenant-worker-typescript/package.json",
    "examples/self-hosted-sdk/sample-tenant-worker-typescript/package-lock.json",
    ".node-version",
    ".nvmrc",
    "sdk/go/go.mod",
    "sdk/go/kafka/go.mod",
    "sdk/python/pyproject.toml",
    "sdk/python/uv.lock",
    ".github/workflows/sdk-contract-parity.yml",
    ".github/workflows/sdk-orchestrator-e2e.yml",
    ".github/workflows/sdk-release-validation.yml",
    ".github/workflows/pr-gate.yml",
    "sdk/rust/Cargo.toml",
    "docs/architecture/runtime-compatibility-contract.md",
    "rust-toolchain.toml",
)


class SdkRuntimeAlignmentTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        root = Path(self.temp.name)
        self.backend = root / "batch-platform"
        self.frontend = root / "batch-console"
        self.frontend.mkdir()
        for name in BACKEND_FILES:
            destination = self.backend / name
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(ROOT / name, destination)
        self.node_version = (self.backend / ".node-version").read_text(encoding="utf-8").strip()
        (self.frontend / "package.json").write_text(
            json.dumps({"engines": {"node": "^26"}}), encoding="utf-8"
        )
        (self.frontend / ".npmrc").write_text("engine-strict=true\n", encoding="utf-8")
        for name in (".node-version", ".nvmrc"):
            (self.frontend / name).write_text(self.node_version + "\n", encoding="utf-8")

    def run_checker(self, from_line, *extra_args, frontend=None):
        target = frontend or self.frontend
        target.mkdir(parents=True, exist_ok=True)
        (target / "Dockerfile").write_text(from_line + "\n", encoding="utf-8")
        return subprocess.run(
            [
                sys.executable,
                str(self.backend / "scripts/ci/check-sdk-runtime-alignment.py"),
                *extra_args,
            ],
            capture_output=True,
            text=True,
            check=False,
        )

    def write_frontend(self, target, version=None):
        target.mkdir(parents=True, exist_ok=True)
        (target / "package.json").write_text(
            json.dumps({"engines": {"node": "^26"}}), encoding="utf-8"
        )
        (target / ".npmrc").write_text("engine-strict=true\n", encoding="utf-8")
        pinned = version or self.node_version
        for name in (".node-version", ".nvmrc"):
            (target / name).write_text(pinned + "\n", encoding="utf-8")

    def test_accepts_pinned_node_image_with_and_without_platform(self):
        for flag in ("", "--platform=$BUILDPLATFORM "):
            with self.subTest(flag=flag):
                result = self.run_checker(
                    f"FROM {flag}node:{self.node_version}-alpine3.24@sha256:{'a' * 64} AS build"
                )
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_rejects_node_release_mismatch_even_with_platform(self):
        mismatch = "26.0.1" if self.node_version != "26.0.1" else "26.0.2"
        result = self.run_checker(
            f"FROM --platform=$BUILDPLATFORM node:{mismatch}-alpine3.24@sha256:{'a' * 64} AS build"
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("frontend Docker Node release must match .node-version", result.stderr)

    def test_rejects_wrong_image_or_missing_digest(self):
        for image in (
            f"custom-node:{self.node_version}-alpine3.24@sha256:{'a' * 64}",
            f"node:{self.node_version}-alpine3.24",
            f"node:{self.node_version}-alpine3.24@sha256:{'a' * 63}",
            f"node:24.21.0-alpine3.24@sha256:{'a' * 64}",
            f"node:22.0.0-alpine3.24@sha256:{'a' * 64}",
        ):
            with self.subTest(image=image):
                result = self.run_checker(f"FROM --platform=$BUILDPLATFORM {image} AS build")
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertIn("frontend Docker build image must pin Node 26 tag and digest", result.stderr)

    def test_rejects_old_node_baseline_on_both_repositories(self):
        old = "24.21.0"
        for name in (".node-version", ".nvmrc"):
            (self.backend / name).write_text(old + "\n", encoding="utf-8")
            (self.frontend / name).write_text(old + "\n", encoding="utf-8")
        (self.frontend / "package.json").write_text(
            json.dumps({"engines": {"node": "^24"}}), encoding="utf-8"
        )
        result = self.run_checker(f"FROM node:{old}-alpine3.24@sha256:{'a' * 64} AS build")
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("repository .node-version must pin an exact Node 26 release", result.stderr)
        self.assertIn("frontend engines.node must require Node 26", result.stderr)
        self.assertIn("frontend .node-version must pin an exact Node 26 release", result.stderr)
        self.assertIn("frontend Docker build image must pin Node 26 tag and digest", result.stderr)

    def test_rejects_frontend_patch_drift_even_when_formats_match(self):
        frontend_version = "26.0.1" if self.node_version != "26.0.1" else "26.0.2"
        for name in (".node-version", ".nvmrc"):
            (self.frontend / name).write_text(frontend_version + "\n", encoding="utf-8")
        result = self.run_checker(
            f"FROM node:{frontend_version}-alpine3.24@sha256:{'a' * 64} AS build"
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("frontend and backend Node execution baselines must match", result.stderr)

    def test_accepts_ci_checkout_directory_with_explicit_frontend_root(self):
        ci_frontend = self.backend.parent / "batch-console-frontend"
        self.write_frontend(ci_frontend)
        result = self.run_checker(
            f"FROM node:{self.node_version}-alpine3.24@sha256:{'a' * 64} AS build",
            "--frontend-root",
            str(ci_frontend),
            "--require-frontend",
            frontend=ci_frontend,
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_rejects_frontend_patch_drift_in_ci_checkout_directory(self):
        ci_frontend = self.backend.parent / "batch-console-frontend"
        frontend_version = "26.0.1" if self.node_version != "26.0.1" else "26.0.2"
        self.write_frontend(ci_frontend, frontend_version)
        result = self.run_checker(
            f"FROM node:{frontend_version}-alpine3.24@sha256:{'a' * 64} AS build",
            "--frontend-root",
            str(ci_frontend),
            "--require-frontend",
            frontend=ci_frontend,
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("frontend and backend Node execution baselines must match", result.stderr)

    def test_rejects_missing_frontend_checkout_when_required(self):
        missing = self.backend.parent / "batch-console-missing"
        result = subprocess.run(
            [
                sys.executable,
                str(self.backend / "scripts/ci/check-sdk-runtime-alignment.py"),
                "--frontend-root",
                str(missing),
                "--require-frontend",
            ],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("paired frontend checkout is required but missing", result.stderr)

    def test_rejects_missing_node26_support_in_sdk_and_sample(self):
        for path in (
            self.backend / "sdk/typescript/package.json",
            self.backend / "examples/self-hosted-sdk/sample-tenant-worker-typescript/package.json",
        ):
            document = json.loads(path.read_text(encoding="utf-8"))
            document["engines"]["node"] = "^22 || ^24"
            path.write_text(json.dumps(document), encoding="utf-8")
        for path in (
            self.backend / "sdk/typescript/package-lock.json",
            self.backend
            / "examples/self-hosted-sdk/sample-tenant-worker-typescript/package-lock.json",
        ):
            document = json.loads(path.read_text(encoding="utf-8"))
            document["packages"][""]["engines"]["node"] = "^22 || ^24"
            path.write_text(json.dumps(document), encoding="utf-8")
        result = self.run_checker(
            f"FROM node:{self.node_version}-alpine3.24@sha256:{'a' * 64} AS build"
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("TypeScript SDK engines.node must support Node 22, 24 and 26 only", result.stderr)
        self.assertIn(
            "TypeScript SDK lockfile root engines.node must match package.json", result.stderr
        )
        self.assertIn(
            "TypeScript self-hosted sample engines.node must match the SDK Node 22/24/26 support matrix",
            result.stderr,
        )
        self.assertIn(
            "TypeScript self-hosted sample lockfile root engines.node must match package.json",
            result.stderr,
        )

    def test_rejects_rust_baseline_or_e2e_toolchain_drift(self):
        (self.backend / "rust-toolchain.toml").write_text(
            '[toolchain]\nchannel = "1.96.0"\nprofile = "minimal"\ncomponents = ["rustfmt"]\n',
            encoding="utf-8",
        )
        workflow = self.backend / ".github/workflows/sdk-orchestrator-e2e.yml"
        workflow.write_text(
            workflow.read_text(encoding="utf-8").replace("toolchain: '1.101.0'", "toolchain: '1.96.0'"),
            encoding="utf-8",
        )
        result = self.run_checker(
            f"FROM node:{self.node_version}-alpine3.24@sha256:{'a' * 64} AS build"
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("repository Rust baseline must pin 1.101.0", result.stderr)
        self.assertIn(
            "SDK orchestrator E2E Rust toolchain must match repository baseline 1.101.0",
            result.stderr,
        )

    def test_rejects_ci_matrix_or_aggregation_matrix_drift(self):
        workflow = self.backend / ".github/workflows/sdk-contract-parity.yml"
        workflow.write_text(
            workflow.read_text(encoding="utf-8").replace("['22', '24', '26']", "['22', '24']"),
            encoding="utf-8",
        )
        result = self.run_checker(
            f"FROM node:{self.node_version}-alpine3.24@sha256:{'a' * 64} AS build"
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("SDK contract CI must test Node 22, 24 and 26", result.stderr)


if __name__ == "__main__":
    unittest.main()
