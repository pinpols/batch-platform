#!/usr/bin/env python3
# 用途：检查 main 分支 Full CI 漏触发与四态健康（healthy/red/pending/unknown），支持红灯撤销已登记自动合并。
# 用法：在仓库根目录执行 python3 scripts/ci/check-main-full-gate-health.py --mode watchdog|automerge|revoke-candidates [参数]。
# 扫描域：主干 Full CI 漏触发检测、Java SDK 路径对齐与自动合并红灯止损撤销
# 独立规则：从 full-ci-gate.yml 单一事实源读取 paths-ignore，区分四态健康并在 API 异常/红灯时 fail-closed 暂停与撤销自动合并
"""检查 main 分支 Full CI 漏触发与主干四态健康状态。

提供三种模式：
1. `watchdog`：直接从 `.github/workflows/full-ci-gate.yml` 读取 `on.push.paths-ignore`（单一事实源，
   绝不错误忽略 `sdk/java/**`），检查 main 最新提交是否超过宽限期仍无 run，并输出四态健康与红灯升级；
2. `automerge`：区分 `healthy` / `red` / `pending` / `unknown` 四态，API 查询失败或状态未知一律
   fail-closed 暂停普通 PR 自动合并；仅恢复标签（fix-main/hotfix/revert）在红灯时放行；
3. `revoke-candidates`：筛选当前已开启 auto-merge 且不带恢复标签的 open PR，供红灯时立即撤销自动合并。
"""

from __future__ import annotations

import argparse
import datetime as dt
import fnmatch
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
FALLBACK_PATHS_IGNORE = (
    "docs/runbook/**",
    "docs/plans/**",
    "docs/architecture/**",
    "docs/design/**",
    "docs/review/**",
    "docs/changelog.md",
    "*.md",
    "LICENSE",
    "NOTICE",
    ".gitignore",
    ".editorconfig",
    ".agents/**",
    "sdk/go/**",
    "sdk/python/**",
    "sdk/rust/**",
    "sdk/typescript/**",
)
RECOVERY_LABELS = frozenset({"fix-main", "hotfix", "revert"})
RED_CONCLUSIONS = frozenset({"failure", "timed_out", "action_required", "cancelled"})
ACTIVE_STATUSES = frozenset({"queued", "in_progress", "waiting", "pending"})


def load_full_gate_paths_ignore(root: Path = ROOT) -> tuple[str, ...]:
    """从 .github/workflows/full-ci-gate.yml 直接读取 on.push.paths-ignore 作为单一事实源。"""
    wf = root / ".github/workflows/full-ci-gate.yml"
    if not wf.is_file():
        return FALLBACK_PATHS_IGNORE
    patterns: list[str] = []
    in_paths_ignore = False
    base_indent = 0
    for raw_line in wf.read_text(encoding="utf-8").splitlines():
        stripped = raw_line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        indent = len(raw_line) - len(raw_line.lstrip(" "))
        if not in_paths_ignore:
            if stripped == "paths-ignore:":
                in_paths_ignore = True
                base_indent = indent
            continue
        if indent <= base_indent:
            break
        match = re.match(r"^-\s*['\"]?([^'\"#]+?)['\"]?\s*$", stripped)
        if match:
            patterns.append(match.group(1).strip())
    return tuple(patterns) if patterns else FALLBACK_PATHS_IGNORE


def _matches_ignore(path: str, patterns: tuple[str, ...]) -> bool:
    """判断路径是否命中 full-ci-gate 的 paths-ignore 规则。"""
    normalized = path.removeprefix("./")
    for pattern in patterns:
        if pattern.endswith("/**"):
            prefix = pattern[:-3]
            if normalized == prefix or normalized.startswith(f"{prefix}/"):
                return True
        elif fnmatch.fnmatchcase(normalized, pattern):
            return True
    return False


def commit_requires_full_gate(
    changed_files: list[str],
    ignore_patterns: tuple[str, ...] | None = None,
    root: Path = ROOT,
) -> bool:
    """若提交包含任意非忽略路径（或变更列表为空时按保守策略），则要求触发 Full CI。"""
    if not changed_files:
        return True
    patterns = ignore_patterns if ignore_patterns is not None else load_full_gate_paths_ignore(root)
    return any(not _matches_ignore(path, patterns) for path in changed_files)


def parse_iso_utc(raw: str) -> dt.datetime:
    """解析 ISO-8601 UTC 时间字符串。"""
    return dt.datetime.fromisoformat(raw.replace("Z", "+00:00")).astimezone(dt.timezone.utc)


def classify_main_health(
    runs: list[dict[str, object]],
    *,
    api_ok: bool = True,
) -> tuple[str, dict[str, object] | None]:
    """区分主干 Full CI 四态健康：healthy / red / pending / unknown。

    严格串行健康保护语义：
    - 最近一次已完成 run 为失败态 -> red；
    - 存在进行中/排队中的 main Full CI run -> pending（尚未完成当前主干验证）；
    - 无进行中 run 且最近一次已完成 run 为 success -> healthy；
    - API 异常或无有效运行记录 -> unknown。
    """
    if not api_ok:
        return ("unknown", None)
    completed_runs = [r for r in runs if str(r.get("status") or "") == "completed"]
    active_runs = [r for r in runs if str(r.get("status") or "") in ACTIVE_STATUSES]
    latest_completed = completed_runs[0] if completed_runs else None

    if latest_completed is not None:
        conclusion = str(latest_completed.get("conclusion") or "").strip().lower()
        if conclusion in RED_CONCLUSIONS:
            return ("red", latest_completed)
        if active_runs:
            return ("pending", latest_completed)
        if conclusion == "success":
            return ("healthy", latest_completed)
        return ("unknown", latest_completed)

    if active_runs:
        return ("pending", None)
    return ("unknown", None)


def evaluate_watchdog(
    *,
    head_sha: str,
    head_committed_at: str,
    changed_files: list[str],
    runs: list[dict[str, object]],
    now: dt.datetime,
    grace_minutes: int = 5,
    escalation_minutes: int = 30,
    ignore_patterns: tuple[str, ...] | None = None,
    root: Path = ROOT,
    api_ok: bool = True,
) -> dict[str, object]:
    """根据 main 最新提交与 Full CI 运行记录判定漏触发与红灯升级。"""
    requires_full = commit_requires_full_gate(
        changed_files, ignore_patterns=ignore_patterns, root=root
    )
    committed_dt = parse_iso_utc(head_committed_at)
    age_minutes = max(0.0, (now - committed_dt).total_seconds() / 60.0)

    head_runs = [r for r in runs if str(r.get("head_sha") or "") == head_sha]
    active_runs = [r for r in runs if str(r.get("status") or "") in ACTIVE_STATUSES]

    needs_dispatch = False
    dispatch_reason = "full-ci already exists or not required"
    if not api_ok:
        dispatch_reason = "GitHub API unavailable"
    elif not requires_full:
        dispatch_reason = "HEAD commit only touches paths-ignore files"
    elif head_runs:
        dispatch_reason = f"HEAD already has {len(head_runs)} full-ci run(s)"
    elif active_runs:
        dispatch_reason = "another full-ci run is already queued/in_progress on main"
    elif age_minutes < grace_minutes:
        dispatch_reason = f"within grace window ({age_minutes:.1f}m < {grace_minutes}m)"
    else:
        needs_dispatch = True
        dispatch_reason = f"missed full-ci trigger detected for {head_sha[:8]} (age {age_minutes:.1f}m)"

    main_health, latest_completed = classify_main_health(runs, api_ok=api_ok)
    escalate = False
    red_minutes = 0.0
    if main_health == "red" and latest_completed:
        updated_at = str(latest_completed.get("updated_at") or latest_completed.get("created_at") or "")
        if updated_at:
            red_minutes = max(0.0, (now - parse_iso_utc(updated_at)).total_seconds() / 60.0)
            escalate = red_minutes >= escalation_minutes

    return {
        "head_sha": head_sha,
        "requires_full": requires_full,
        "age_minutes": round(age_minutes, 1),
        "needs_dispatch": needs_dispatch,
        "dispatch_reason": dispatch_reason,
        "main_health": main_health,
        "red_minutes": round(red_minutes, 1),
        "escalate": escalate,
        "latest_completed_run_id": latest_completed.get("id") if latest_completed else None,
        "latest_completed_conclusion": latest_completed.get("conclusion") if latest_completed else None,
    }


def evaluate_automerge(
    *,
    main_health: str = "",
    latest_conclusion: str = "",
    api_status: str = "ok",
    pr_labels: list[str] | None = None,
) -> dict[str, object]:
    """按四态健康（healthy/red/pending/unknown）判定是否允许自动合并；异常或未知态一律 fail-closed 暂停。"""
    normalized_labels = {label.strip().lower() for label in (pr_labels or []) if label.strip()}
    is_recovery = bool(normalized_labels & RECOVERY_LABELS)

    state = main_health.strip().lower()
    if api_status.strip().lower() != "ok":
        state = "unknown"
    elif not state:
        conclusion = latest_conclusion.strip().lower()
        if conclusion == "success":
            state = "healthy"
        elif conclusion in RED_CONCLUSIONS:
            state = "red"
        else:
            state = "unknown"

    if state == "healthy":
        return {
            "allow_automerge": True,
            "main_health": "healthy",
            "is_recovery": is_recovery,
            "reason": "main full-ci-gate is healthy (success)",
        }
    if state == "pending":
        return {
            "allow_automerge": False,
            "main_health": "pending",
            "is_recovery": is_recovery,
            "reason": "main full-ci-gate is still pending/in_progress; pausing normal auto-merge until main verification completes",
        }
    if state == "red":
        if is_recovery:
            return {
                "allow_automerge": True,
                "main_health": "red",
                "is_recovery": True,
                "reason": "main full-ci-gate is red, allowing PR with recovery label",
            }
        return {
            "allow_automerge": False,
            "main_health": "red",
            "is_recovery": False,
            "reason": "main full-ci-gate is red; pausing normal auto-merge",
        }
    # unknown（含 API 查询失败、空响应或未识别结论）：fail-closed 暂停普通 PR 自动合并
    return {
        "allow_automerge": False,
        "main_health": "unknown",
        "is_recovery": is_recovery,
        "reason": "main full-ci-gate health is unknown or API query failed; fail-closed pausing auto-merge",
    }


def select_prs_to_revoke_automerge(open_prs: list[dict[str, object]]) -> list[int]:
    """筛选指向 main、已开启 auto_merge 且不含恢复标签的 PR 编号，用于红灯时撤销自动合并。"""
    revoke: list[int] = []
    for pr in open_prs:
        base = pr.get("base")
        base_ref = str(base.get("ref") or "") if isinstance(base, dict) else str(pr.get("base_ref") or "")
        if base_ref != "main":
            continue
        if not pr.get("auto_merge"):
            continue
        raw_labels = pr.get("labels", [])
        label_names: set[str] = set()
        if isinstance(raw_labels, list):
            for item in raw_labels:
                if isinstance(item, dict) and item.get("name"):
                    label_names.add(str(item["name"]).strip().lower())
                elif isinstance(item, str):
                    label_names.add(item.strip().lower())
        if label_names & RECOVERY_LABELS:
            continue
        number = pr.get("number")
        if isinstance(number, int):
            revoke.append(number)
    return sorted(revoke)


def main(argv: list[str] | None = None) -> int:
    """命令行入口：支持 watchdog / automerge / revoke-candidates 三种模式。"""
    parser = argparse.ArgumentParser(description="主干 Full CI 四态健康检查与自动合并止损撤销")
    parser.add_argument("--mode", choices=("watchdog", "automerge", "revoke-candidates"), required=True)
    parser.add_argument("--input-json", default="", help="包含检查输入的 JSON 文件路径")
    parser.add_argument("--main-health", default="", help="显式四态健康值（healthy/red/pending/unknown）")
    parser.add_argument("--latest-conclusion", default="", help="automerge 模式下的主干最新结论")
    parser.add_argument("--api-status", default="ok", help="GitHub API 查询状态（ok/error）")
    parser.add_argument("--pr-labels", default="", help="逗号分隔的 PR 标签列表")
    parser.add_argument("--grace-minutes", type=int, default=5)
    parser.add_argument("--escalation-minutes", type=int, default=30)
    parser.add_argument("--github-output", default="")
    args = parser.parse_args(argv)

    if args.mode == "revoke-candidates":
        if not args.input_json:
            print("revoke-candidates 模式需要提供 --input-json", file=sys.stderr)
            return 2
        prs = json.loads(Path(args.input_json).read_text(encoding="utf-8"))
        numbers = select_prs_to_revoke_automerge(prs if isinstance(prs, list) else [])
        for num in numbers:
            print(num)
        return 0

    if args.mode == "automerge":
        labels = [item.strip() for item in args.pr_labels.split(",") if item.strip()]
        health = args.main_health
        if args.input_json and args.api_status == "ok":
            runs_payload = json.loads(Path(args.input_json).read_text(encoding="utf-8"))
            runs = runs_payload.get("workflow_runs", []) if isinstance(runs_payload, dict) else runs_payload
            health, _ = classify_main_health(runs if isinstance(runs, list) else [], api_ok=True)
        result = evaluate_automerge(
            main_health=health,
            latest_conclusion=args.latest_conclusion,
            api_status=args.api_status,
            pr_labels=labels,
        )
    else:
        if not args.input_json:
            print("watchdog 模式需要提供 --input-json", file=sys.stderr)
            return 2
        payload = json.loads(Path(args.input_json).read_text(encoding="utf-8"))
        now_raw = payload.get("now")
        now = parse_iso_utc(str(now_raw)) if now_raw else dt.datetime.now(dt.timezone.utc)
        result = evaluate_watchdog(
            head_sha=str(payload["head_sha"]),
            head_committed_at=str(payload["head_committed_at"]),
            changed_files=[str(x) for x in payload.get("changed_files", [])],
            runs=list(payload.get("runs", [])),
            now=now,
            grace_minutes=args.grace_minutes,
            escalation_minutes=args.escalation_minutes,
            api_ok=bool(payload.get("api_ok", True)),
        )

    if args.github_output:
        with open(args.github_output, "a", encoding="utf-8") as fh:
            for key, value in result.items():
                rendered = str(value).lower() if isinstance(value, bool) else ("" if value is None else str(value))
                fh.write(f"{key}={rendered}\n")

    print(json.dumps(result, ensure_ascii=False, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
