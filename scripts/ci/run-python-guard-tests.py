#!/usr/bin/env python3
# 用途：并行执行自动发现的 Python CI 质量治理门禁单测，支持排除同 Job 已单独执行过的测试文件以消除重复耗时。
# 用法：python3 scripts/ci/run-python-guard-tests.py [--jobs 4] [--exclude scripts/ci/tests/test_x.py ...] [--include scripts/local/tests/test_y.py ...] [--skip-oasdiff-if-missing]

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time


OASDIFF_TESTS = frozenset({
    "test_openapi_approved_request_constraints.py",
    "test_openapi_skip_reason_cutover.py",
})

# LPT（最长耗时优先）启动顺序：让已知长尾测试在 t=0 立刻启动，避免排到尾部拉长总墙钟时间。
HEAVY_FIRST_ORDER = (
    "test_compose_release.py",
    "test_forensic_replay_failures.py",
    "test_sim_stage_contracts.py",
    "test_validate_flyway_schema.py",
    "test_git_hooks.py",
)


def _priority_key(rel_path: str) -> tuple[int, str]:
    name = Path(rel_path).name
    try:
        return HEAVY_FIRST_ORDER.index(name), rel_path
    except ValueError:
        return len(HEAVY_FIRST_ORDER), rel_path


def discover_test_files(
    root: Path,
    extra_includes: list[str],
    excludes: set[str],
    skip_oasdiff_if_missing: bool,
    always_skip_oasdiff: bool,
) -> list[str]:
    has_oasdiff = shutil.which("oasdiff") is not None
    files: list[str] = []
    seen: set[str] = set()

    for path in sorted((root / "scripts/ci/tests").glob("test_*.py")):
        rel = path.relative_to(root).as_posix()
        name = path.name
        if name in OASDIFF_TESTS and (always_skip_oasdiff or (skip_oasdiff_if_missing and not has_oasdiff)):
            continue
        if rel in excludes or name in excludes:
            continue
        if rel not in seen:
            files.append(rel)
            seen.add(rel)

    for inc in extra_includes:
        rel = Path(inc).as_posix()
        if rel in excludes or Path(rel).name in excludes:
            continue
        if rel not in seen:
            files.append(rel)
            seen.add(rel)

    return files


def _run_one(args: tuple[str, str]) -> tuple[str, int, float, str]:
    root_str, rel_path = args
    started = time.monotonic()
    proc = subprocess.run(
        [sys.executable, "-m", "unittest", rel_path],
        cwd=root_str,
        capture_output=True,
        text=True,
    )
    elapsed = time.monotonic() - started
    output = (proc.stdout or "") + (proc.stderr or "")
    return rel_path, proc.returncode, elapsed, output


def run_parallel(root: Path, test_files: list[str], jobs: int) -> tuple[int, list[tuple[str, int, float, str]]]:
    if not test_files:
        return 1, []
    worker_count = max(1, min(jobs, len(test_files)))
    ordered = sorted(test_files, key=_priority_key)
    results: list[tuple[str, int, float, str]] = []
    with ThreadPoolExecutor(max_workers=worker_count) as pool:
        futures = [pool.submit(_run_one, (str(root), rel)) for rel in ordered]
        for fut in as_completed(futures):
            results.append(fut.result())
    results.sort(key=lambda item: item[0])
    failed = sum(1 for _, rc, _, _ in results if rc != 0)
    return (1 if failed else 0), results


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="并行运行 Python CI 质量治理门禁单测")
    parser.add_argument("--root", default=".", help="仓库根目录")
    parser.add_argument("--jobs", type=int, default=min(4, os.cpu_count() or 2), help="并发 worker 数量")
    parser.add_argument("--exclude", action="append", default=[], help="排除的测试文件路径或文件名（可多次指定）")
    parser.add_argument("--include", action="append", default=[], help="额外纳入的测试文件路径（可多次指定）")
    parser.add_argument("--skip-oasdiff-if-missing", action="store_true", help="缺少 oasdiff 命令时跳过 oasdiff 专项测试")
    parser.add_argument("--always-skip-oasdiff", action="store_true", help="始终跳过依赖 oasdiff 的 2 项测试")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv if argv is not None else sys.argv[1:])
    root = Path(args.root).resolve()
    excludes = {Path(item).as_posix() for item in args.exclude}
    test_files = discover_test_files(
        root=root,
        extra_includes=args.include,
        excludes=excludes,
        skip_oasdiff_if_missing=args.skip_oasdiff_if_missing,
        always_skip_oasdiff=args.always_skip_oasdiff,
    )
    if not test_files:
        print("❌ 未发现任何可执行的 Python 守卫单测，拒绝空跑通过", file=sys.stderr)
        return 1

    started = time.monotonic()
    exit_code, results = run_parallel(root, test_files, args.jobs)
    wall = time.monotonic() - started
    failed_items = [item for item in results if item[1] != 0]

    for rel, rc, elapsed, output in failed_items:
        print(f"\n=== FAIL {rel} (exit={rc}, {elapsed:.2f}s) ===", file=sys.stderr)
        print(output.rstrip(), file=sys.stderr)

    slowest = sorted(results, key=lambda item: item[2], reverse=True)[:5]
    slowest_summary = ", ".join(f"{Path(rel).name}:{elapsed:.1f}s" for rel, _, elapsed, _ in slowest)
    print(
        f"[python-guard-tests] files={len(results)} failed={len(failed_items)} "
        f"jobs={max(1, min(args.jobs, len(results)))} wall={wall:.2f}s slowest=[{slowest_summary}]"
    )
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
