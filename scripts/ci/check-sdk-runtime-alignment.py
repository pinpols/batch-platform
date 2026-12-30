#!/usr/bin/env python3
# 用途：SDK 与前端运行时版本对齐。
# 用法：在仓库根目录执行 python3 scripts/ci/check-sdk-runtime-alignment.py；参数与前置环境见下方说明及所属 README。
"""核对 SDK 与配对前端的运行时声明是否与 CI 覆盖一致。"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_FRONTEND = ROOT.parent / "batch-console"
errors: list[str] = []


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--frontend-root",
        type=Path,
        default=DEFAULT_FRONTEND,
        help="paired batch-console checkout path (default: sibling ../batch-console)",
    )
    parser.add_argument(
        "--require-frontend",
        action="store_true",
        help="fail when the paired frontend checkout is missing",
    )
    return parser.parse_args()


ARGS = parse_args()
FRONTEND: Path = ARGS.frontend_root


def require(condition: bool, message: str) -> None:
    if not condition:
        errors.append(message)


def read(path: Path) -> str:
    try:
        return path.read_text(encoding="utf-8")
    except OSError as exc:
        errors.append(f"cannot read {path}: {exc}")
        return ""


SUPPORTED_SDK_NODE = "^22 || ^24 || ^26"

def root_engines(document: dict) -> str | None:
    packages = document.get("packages") if isinstance(document, dict) else None
    root = packages.get("") if isinstance(packages, dict) else None
    engines = root.get("engines") if isinstance(root, dict) else None
    return engines.get("node") if isinstance(engines, dict) else None


typescript_package = json.loads(read(ROOT / "sdk/typescript/package.json"))
require(
    typescript_package.get("engines", {}).get("node") == SUPPORTED_SDK_NODE,
    "TypeScript SDK engines.node must support Node 22, 24 and 26 only",
)
typescript_lock = ROOT / "sdk/typescript/package-lock.json"
require(typescript_lock.is_file(), "TypeScript SDK development dependencies must be lockfile-backed")
require(
    root_engines(json.loads(read(typescript_lock))) == SUPPORTED_SDK_NODE,
    "TypeScript SDK lockfile root engines.node must match package.json",
)
typescript_sample_package = json.loads(
    read(ROOT / "examples/self-hosted-sdk/sample-tenant-worker-typescript/package.json")
)
require(
    typescript_sample_package.get("engines", {}).get("node") == SUPPORTED_SDK_NODE,
    "TypeScript self-hosted sample engines.node must match the SDK Node 22/24/26 support matrix",
)
typescript_sample_lock = ROOT / "examples/self-hosted-sdk/sample-tenant-worker-typescript/package-lock.json"
require(typescript_sample_lock.is_file(), "TypeScript self-hosted sample dependencies must be lockfile-backed")
require(
    root_engines(json.loads(read(typescript_sample_lock))) == SUPPORTED_SDK_NODE,
    "TypeScript self-hosted sample lockfile root engines.node must match package.json",
)

node_baseline = read(ROOT / ".node-version").strip()
require(bool(re.fullmatch(r"26\.\d+\.\d+", node_baseline)), "repository .node-version must pin an exact Node 26 release")
require(read(ROOT / ".nvmrc").strip() == node_baseline, "repository .nvmrc must match .node-version exactly")

# CI 中的前端仓库单独检出到 batch-console-frontend；本地默认使用相邻的
# ../batch-console。CI 显式传入 --frontend-root 与 --require-frontend，
# 缺检出时 fail-closed，禁止静默跳过配对版本校验。
if ARGS.require_frontend:
    require(FRONTEND.is_dir(), f"paired frontend checkout is required but missing: {FRONTEND}")
if FRONTEND.is_dir():
    frontend_package = json.loads(read(FRONTEND / "package.json"))
    require(frontend_package.get("engines", {}).get("node") == "^26", "frontend engines.node must require Node 26")
    require("engine-strict=true" in read(FRONTEND / ".npmrc"), "frontend npm must enforce the declared Node engine")
    frontend_node_baseline = read(FRONTEND / ".node-version").strip()
    require(
        bool(re.fullmatch(r"26\.\d+\.\d+", frontend_node_baseline)),
        "frontend .node-version must pin an exact Node 26 release",
    )
    require(
        read(FRONTEND / ".nvmrc").strip() == frontend_node_baseline,
        "frontend .nvmrc must match .node-version exactly",
    )
    require(frontend_node_baseline == node_baseline, "frontend and backend Node execution baselines must match")
    frontend_docker_node = re.search(
        r"^FROM[ \t]+(?:--platform=\S+[ \t]+)?node:(26\.\d+\.\d+)-alpine\d+\.\d+@sha256:[0-9a-f]{64} AS build$",
        read(FRONTEND / "Dockerfile"),
        re.M,
    )
    require(frontend_docker_node is not None, "frontend Docker build image must pin Node 26 tag and digest")
    if frontend_docker_node is not None:
        require(
            frontend_docker_node.group(1) == frontend_node_baseline,
            "frontend Docker Node release must match .node-version",
        )

go_files = (ROOT / "sdk/go/go.mod", ROOT / "sdk/go/kafka/go.mod")
for path in go_files:
    require(bool(re.search(r"^go 1\.26\.0$", read(path), re.M)), f"{path.relative_to(ROOT)} must declare Go 1.26.0")

python_manifest = read(ROOT / "sdk/python/pyproject.toml")
require('requires-python = ">=3.12"' in python_manifest, "Python SDK minimum must remain Python 3.12")
require('"Programming Language :: Python :: 3.14"' in python_manifest, "Python SDK must advertise Python 3.14")
require((ROOT / "sdk/python/uv.lock").is_file(), "Python SDK development dependencies must be lockfile-backed")

contract_workflow = read(ROOT / ".github/workflows/sdk-contract-parity.yml")
e2e_workflow = read(ROOT / ".github/workflows/sdk-orchestrator-e2e.yml")
release_workflow = read(ROOT / ".github/workflows/sdk-release-validation.yml")
pr_gate_workflow = read(ROOT / ".github/workflows/pr-gate.yml")
require("python-version: ['3.12', '3.14']" in contract_workflow, "SDK contract CI must test Python 3.12 and 3.14")
require("uv sync --locked --extra dev" in contract_workflow, "SDK contract CI must install the Python SDK from uv.lock")
require("node-version: ['22', '24', '26']" in contract_workflow, "SDK contract CI must test Node 22, 24 and 26")
require("node-version: '26'" in contract_workflow, "SDK contract live transport must use current Node 26")
require("npm ci --ignore-scripts" in contract_workflow, "TypeScript SDK CI must install from package-lock.json")
require("go-version: ['1.26.x', '1.27.x']" in contract_workflow, "SDK contract CI must test Go 1.26 and 1.27")
require("go-version: '1.27.x'" in e2e_workflow, "SDK orchestrator E2E must use current Go 1.27")
require("python-version: '3.14'" in e2e_workflow, "SDK orchestrator E2E must use current Python 3.14")
require("node-version: '26'" in e2e_workflow, "SDK orchestrator E2E must use current Node 26")
require("node-version: '22'" in release_workflow, "SDK release validation must keep Node 22 minimum-runtime package smoke")
require(
    release_workflow.count("node-version-file: '.node-version'") >= 2,
    "SDK release validation conformance and npm publish must use repository Node baseline",
)
require(
    "node-version-file: '.node-version'" in pr_gate_workflow,
    "PR gate CI tools must install under the repository Node baseline",
)
rust_manifest = read(ROOT / "sdk/rust/Cargo.toml")
rust_policy = read(ROOT / "docs/architecture/runtime-compatibility-contract.md")
rust_workflow = read(ROOT / ".github/workflows/sdk-contract-parity.yml")
rust_toolchain = read(ROOT / "rust-toolchain.toml")
require('rust-version = "1.85"' in rust_manifest, "Rust core MSRV must remain explicit in Cargo.toml")
require("Rust 1.88+" in rust_policy, "Rust adapter toolchain floor must be documented from the locked dependency tree")
require("cargo +1.85.0 test --locked" in rust_workflow, "Rust core MSRV must be exercised in SDK contract CI")
rust_channel = re.search(r'^channel = "(\d+\.\d+\.\d+)"$', rust_toolchain, re.M)
require(rust_channel is not None, "repository Rust baseline must pin an exact release")
if rust_channel is not None:
    require(rust_channel.group(1) == "1.101.0", "repository Rust baseline must pin 1.101.0")
require("toolchain: '1.101.0'" in e2e_workflow, "SDK orchestrator E2E Rust toolchain must match repository baseline 1.101.0")

if errors:
    for error in errors:
        print(f"ERROR: {error}", file=sys.stderr)
    print(f"FAIL: {len(errors)} SDK runtime alignment issue(s)", file=sys.stderr)
    raise SystemExit(1)

print("PASS: SDK and frontend runtime declarations match the documented support matrix")
