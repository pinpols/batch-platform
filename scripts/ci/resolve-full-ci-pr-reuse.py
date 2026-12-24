#!/usr/bin/env python3
# 用途：判定 Full CI push 是否可安全复用关联 PR Gate 已严格通过的等价分片。
# 用法：在 GitHub Actions 中执行 python3 scripts/ci/resolve-full-ci-pr-reuse.py --event ... --sha ... --before ... --repo ...。
"""严格按提交等价性与时间窗口判定 Full CI 是否可跳过与 PR Gate 完全等价的 job。

任何异常、非单 PR 合并、并发基线漂移（pr.base.sha != before_sha）、或 PR Gate 中为 skipped/非 success，
均 fail-closed 返回 false（不跳过，照常执行）。
"""

from __future__ import annotations

import argparse
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import subprocess
import sys
from typing import Any


PR_GATE_WORKFLOW = "pr-gate.yml"
MAX_AGE_HOURS = 6
JAVA_GOVERNANCE_JOB_NAME = "Unit & IT / 08 Java Arch & Conventions"


def gh_api_json(endpoint: str) -> Any:
    result = subprocess.run(
        ["gh", "api", endpoint, "-H", "Accept: application/vnd.github+json"],
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        raise RuntimeError(f"gh api {endpoint} failed: {result.stderr.strip()}")
    return json.loads(result.stdout)


def parse_iso_utc(raw: str | None) -> datetime | None:
    if not raw:
        return None
    try:
        return datetime.fromisoformat(raw.replace("Z", "+00:00")).astimezone(timezone.utc)
    except ValueError:
        return None


def evaluate_pr_reuse(
    *,
    event_name: str,
    head_sha: str,
    before_sha: str,
    repo: str,
    allow_dispatch_reuse: bool = False,
    now_utc: datetime | None = None,
    api_fetcher=gh_api_json,
) -> dict[str, str]:
    default_out = {
        "skip-java-governance": "false",
        "reason": "default-run-all",
    }
    if event_name == "schedule":
        return {**default_out, "reason": "schedule-always-full"}
    if event_name == "workflow_dispatch" and not allow_dispatch_reuse:
        return {**default_out, "reason": "manual-dispatch-full"}
    if event_name not in ("push", "workflow_dispatch"):
        return {**default_out, "reason": f"unsupported-event:{event_name}"}
    if not head_sha or not before_sha or set(before_sha) == {"0"}:
        return {**default_out, "reason": "missing-sha-or-before"}

    try:
        pulls = api_fetcher(f"repos/{repo}/commits/{head_sha}/pulls")
    except Exception as exc:  # noqa: BLE001 - fail-closed on any API/network error
        return {**default_out, "reason": f"pulls-api-error:{type(exc).__name__}"}

    matched = [
        pr
        for pr in (pulls if isinstance(pulls, list) else [])
        if pr.get("base", {}).get("ref") == "main"
        and pr.get("merged_at")
        and pr.get("merge_commit_sha") == head_sha
    ]
    if len(matched) != 1:
        return {**default_out, "reason": f"expected-single-merged-pr:found={len(matched)}"}

    pr = matched[0]
    pr_base_sha = pr.get("base", {}).get("sha")
    pr_head_sha = pr.get("head", {}).get("sha")
    if pr_base_sha != before_sha:
        return {**default_out, "reason": "base-sha-drifted-since-pr"}
    if not pr_head_sha:
        return {**default_out, "reason": "missing-pr-head-sha"}

    try:
        runs_payload = api_fetcher(
            f"repos/{repo}/actions/workflows/{PR_GATE_WORKFLOW}/runs?head_sha={pr_head_sha}&event=pull_request&per_page=10"
        )
    except Exception as exc:  # noqa: BLE001 - fail-closed on any API/network error
        return {**default_out, "reason": f"runs-api-error:{type(exc).__name__}"}

    runs = runs_payload.get("workflow_runs", []) if isinstance(runs_payload, dict) else []
    successful_runs = [
        run
        for run in runs
        if run.get("status") == "completed" and run.get("conclusion") == "success"
    ]
    if not successful_runs:
        return {**default_out, "reason": "no-successful-pr-gate-run"}

    latest_run = successful_runs[0]
    completed_at = parse_iso_utc(latest_run.get("updated_at"))
    now = now_utc or datetime.now(timezone.utc)
    if completed_at is None or (now - completed_at) > timedelta(hours=MAX_AGE_HOURS):
        return {**default_out, "reason": "pr-gate-run-too-old"}

    run_id = latest_run.get("id")
    try:
        jobs_payload = api_fetcher(f"repos/{repo}/actions/runs/{run_id}/jobs?per_page=100")
    except Exception as exc:  # noqa: BLE001 - fail-closed on any API/network error
        return {**default_out, "reason": f"jobs-api-error:{type(exc).__name__}"}

    jobs = jobs_payload.get("jobs", []) if isinstance(jobs_payload, dict) else []
    conclusions = {job.get("name"): job.get("conclusion") for job in jobs}
    skip_gov = conclusions.get(JAVA_GOVERNANCE_JOB_NAME) == "success"
    return {
        "skip-java-governance": "true" if skip_gov else "false",
        "reason": f"pr#{pr.get('number')}-run#{run_id}-gov={'reuse' if skip_gov else 'run'}",
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--event", required=True)
    parser.add_argument("--sha", required=True)
    parser.add_argument("--before", default="")
    parser.add_argument("--repo", required=True)
    parser.add_argument("--allow-dispatch-reuse", default="false")
    parser.add_argument("--github-output", type=Path, default=None)
    args = parser.parse_args()

    outputs = evaluate_pr_reuse(
        event_name=args.event,
        head_sha=args.sha,
        before_sha=args.before,
        repo=args.repo,
        allow_dispatch_reuse=args.allow_dispatch_reuse.lower() == "true",
    )
    for key, value in outputs.items():
        print(f"{key}={value}")
    if args.github_output is not None:
        with args.github_output.open("a", encoding="utf-8") as handle:
            for key, value in outputs.items():
                handle.write(f"{key}={value}\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
