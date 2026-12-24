#!/usr/bin/env python3
# 用途：计算后端 PR Gate 各分片的完整依赖闭包输入指纹，支持同 PR 跨 commit 安全复用已通过分片。
# 用法：python3 scripts/ci/compute-pr-shard-hash.py --shard <分片名> --event-name <事件> --pr-number <PR号> --base-sha <基线SHA> [--github-output <路径>]。
"""基于 git ls-tree 精确计算分片完整依赖闭包的 SHA-256 指纹（fail-closed，仅限 pull_request 事件）。"""

from __future__ import annotations

import argparse
import hashlib
import subprocess
import sys
from pathlib import Path

CACHE_SCHEMA_VERSION = "v1"

SHARED_UPSTREAM_PATHS: tuple[str, ...] = (
    "pom.xml",
    ".mvn",
    "mvnw",
    "batch-common",
    "batch-test-support",
    "db/migration",
    ".github/workflows/pr-gate.yml",
    ".github/actions/setup-build-env",
    "scripts/ci/run-maven-with-resolution-retry.sh",
    "scripts/ci/run-pr-coverage-integration.sh",
    "scripts/ci/check-diff-coverage.py",
    "scripts/ci/compute-pr-shard-hash.py",
)

SHARD_CLOSURES: dict[str, tuple[str, ...]] = {
    "a-main": SHARED_UPSTREAM_PATHS
    + (
        "batch-orchestrator",
        "batch-worker/core",
        "sdk/java/core",
        "sdk/java/spring",
        "sdk/java/testkit",
    ),
    "a-extra": SHARED_UPSTREAM_PATHS
    + (
        "batch-orchestrator",
        "batch-worker/core",
    ),
    "b1-main": SHARED_UPSTREAM_PATHS
    + (
        "batch-trigger",
        "batch-worker/core",
        "batch-worker/process",
        "batch-worker/dispatch",
    ),
    "b1-extra": SHARED_UPSTREAM_PATHS
    + (
        "batch-trigger",
        "batch-worker/core",
        "batch-worker/process",
        "batch-worker/dispatch",
    ),
    "b2-workers": SHARED_UPSTREAM_PATHS
    + (
        "batch-worker/core",
        "batch-worker/import",
        "batch-worker/export",
        "batch-worker/atomic",
        ".github/ci-maven-settings.xml",
    ),
    "b2-console": SHARED_UPSTREAM_PATHS
    + (
        "batch-orchestrator",
        "batch-console-api",
        "docs/api/console-api.openapi.yaml",
    ),
    "b2-console-delivery": SHARED_UPSTREAM_PATHS
    + (
        "batch-orchestrator",
        "batch-console-api",
        "docs/api/console-api.openapi.yaml",
    ),
    "b2-console-extra": SHARED_UPSTREAM_PATHS
    + (
        "batch-orchestrator",
        "batch-console-api",
        "docs/api/console-api.openapi.yaml",
    ),
    "java-governance": SHARED_UPSTREAM_PATHS
    + (
        "batch-orchestrator",
        "batch-trigger",
        "batch-console-api",
        "batch-worker",
        "sdk/java",
        "docs/api",
        "scripts/ci/run-java-governance-tests.sh",
        "scripts/ci/check-java-governance-test-coverage.py",
    ),
}


def list_tree_entries(repo_root: Path, paths: tuple[str, ...]) -> list[str]:
    existing = [p for p in paths if (repo_root / p).exists()]
    if not existing:
        return []
    output = subprocess.check_output(
        ["git", "ls-tree", "-r", "--full-tree", "HEAD", "--", *existing],
        cwd=repo_root,
        text=True,
    )
    return sorted(line for line in output.splitlines() if line)


def compute_shard_fingerprint(
    repo_root: Path,
    shard: str,
    event_name: str,
    pr_number: str,
    base_sha: str,
) -> tuple[bool, str, str]:
    """返回 (eligible, cache_key, input_hash)。非 PR 或缺少基线时 fail-closed 返回 eligible=False。"""
    if shard not in SHARD_CLOSURES:
        raise ValueError(f"未知分片名：{shard}")
    if event_name != "pull_request" or not pr_number.strip() or not base_sha.strip():
        return False, "", ""

    entries = list_tree_entries(repo_root, SHARD_CLOSURES[shard])
    digest = hashlib.sha256()
    digest.update(f"schema={CACHE_SCHEMA_VERSION}\n".encode())
    digest.update(f"shard={shard}\n".encode())
    digest.update(f"base_sha={base_sha.strip()}\n".encode())
    for entry in entries:
        digest.update(entry.encode("utf-8"))
        digest.update(b"\n")
    input_hash = digest.hexdigest()[:20]
    cache_key = (
        f"pr-shard-reuse-{CACHE_SCHEMA_VERSION}-{shard}"
        f"-pr{pr_number.strip()}-{base_sha.strip()[:8]}-{input_hash}"
    )
    return True, cache_key, input_hash


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--shard", required=True, choices=sorted(SHARD_CLOSURES))
    parser.add_argument("--event-name", required=True)
    parser.add_argument("--pr-number", default="")
    parser.add_argument("--base-sha", default="")
    parser.add_argument("--github-output", type=Path)
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parents[2]
    eligible, cache_key, input_hash = compute_shard_fingerprint(
        repo_root=repo_root,
        shard=args.shard,
        event_name=args.event_name,
        pr_number=args.pr_number,
        base_sha=args.base_sha,
    )
    lines = [
        f"eligible={'true' if eligible else 'false'}",
        f"key={cache_key}",
        f"hash={input_hash}",
    ]
    if args.github_output:
        with args.github_output.open("a", encoding="utf-8") as handle:
            for line in lines:
                handle.write(line + "\n")
    for line in lines:
        print(line)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
