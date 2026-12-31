#!/usr/bin/env python3
# 用途：在未启用原生 Merge Queue 时，结合主干 Full CI 健康态筛选唯一应同步最新 main 的队头 PR（防并发惊群与主干红灯连带污染）。
# 用法：在仓库根目录执行 python3 scripts/ci/select-serial-pr-to-update.py --runs-json <runs.json> --prs-json <prs.json> --owner <owner> --repo <owner/repo> [--main-sha <sha>] [--api-status ok|error] [--github-output <path>]。
"""串行队头 PR 分支同步决策器。

规则：
1. 复用 check-main-full-gate-health.py 的四态健康分类（healthy/pending/red/unknown）与恢复标签集合；
2. unknown（API 异常或无记录）一律 fail-closed 跳过；
3. red / pending 时暂停普通 PR 同步（避免主干尚未确认绿灯或已红时把坏基线同步给普通 PR 造成连带红灯），
   仅允许携带恢复标签（fix-main/hotfix/revert）的紧急恢复 PR 继续推进；
4. 仅处理同仓、非草稿、作者为仓库所有者，且已启用 auto-merge（或带恢复标签）的开放 PR；
5. 若当前队列中已有任意 1 张候选 PR 处于最新基线（非 BEHIND、非 CONFLICTING），说明队头已在运行门禁或等待合并，
   直接跳过，确保严格 1-at-a-time 串行同步，不触发多 PR 并发重跑惊群；
6. 否则在所有 mergeStateStatus=BEHIND 且 mergeable=MERGEABLE 的候选 PR 中，优先恢复 PR，同优先级按 PR 编号升序返回唯一队头。
"""

from __future__ import annotations

import argparse
import importlib.util
import json
import sys
from pathlib import Path
from typing import Any


ROOT = Path(__file__).resolve().parents[2]
HEALTH_MODULE_PATH = Path(__file__).resolve().with_name("check-main-full-gate-health.py")

IN_FLIGHT_MERGE_STATES = frozenset({"BLOCKED", "CLEAN", "HAS_HOOKS", "UNSTABLE"})


def _load_health_module():
    spec = importlib.util.spec_from_file_location("check_main_full_gate_health", HEALTH_MODULE_PATH)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _extract_labels(pr: dict[str, Any]) -> set[str]:
    raw = pr.get("labels")
    if isinstance(raw, dict):
        nodes = raw.get("nodes") or []
    elif isinstance(raw, list):
        nodes = raw
    else:
        nodes = []
    labels: set[str] = set()
    for item in nodes:
        if isinstance(item, dict) and isinstance(item.get("name"), str):
            labels.add(item["name"].strip().lower())
        elif isinstance(item, str):
            labels.add(item.strip().lower())
    return labels


def _is_eligible_queue_pr(
    pr: dict[str, Any],
    *,
    owner: str,
    repo: str,
    recovery_labels: frozenset[str],
) -> tuple[bool, bool]:
    """返回 (是否属于受控队列候选, 是否为恢复 PR)。"""
    if pr.get("isDraft") is True:
        return (False, False)
    author = (pr.get("author") or {}).get("login") if isinstance(pr.get("author"), dict) else None
    if author != owner:
        return (False, False)
    head_repo = (
        (pr.get("headRepository") or {}).get("nameWithOwner")
        if isinstance(pr.get("headRepository"), dict)
        else None
    )
    if head_repo != repo:
        return (False, False)
    base_ref = pr.get("baseRefName")
    if base_ref is not None and base_ref != "main":
        return (False, False)

    labels = _extract_labels(pr)
    is_recovery = bool(labels & recovery_labels)
    has_automerge = pr.get("autoMergeRequest") is not None
    if not (has_automerge or is_recovery):
        return (False, False)
    return (True, is_recovery)


def select_pr_to_update(
    *,
    runs: list[dict[str, Any]],
    prs: list[dict[str, Any]],
    owner: str,
    repo: str,
    main_sha: str | None = None,
    api_ok: bool = True,
) -> dict[str, str]:
    """计算本次串行同步动作，返回 action/pr_number/head_sha/main_health/reason。"""
    health_mod = _load_health_module()
    recovery_labels: frozenset[str] = health_mod.RECOVERY_LABELS
    normalized_main_sha = (main_sha or "").strip()
    scoped_runs = (
        [run for run in runs if str(run.get("head_sha") or "").strip() == normalized_main_sha]
        if normalized_main_sha
        else runs
    )
    main_health, _ = health_mod.classify_main_health(scoped_runs, api_ok=api_ok)

    if main_health == "unknown":
        return {
            "action": "skip",
            "pr_number": "",
            "head_sha": "",
            "main_health": main_health,
            "reason": "main_health_unknown_fail_closed",
        }

    recovery_only = main_health in {"red", "pending"}

    candidates: list[tuple[int, int, dict[str, Any]]] = []
    in_flight_numbers: list[int] = []

    for pr in prs:
        number = pr.get("number")
        if not isinstance(number, int):
            continue
        eligible, is_recovery = _is_eligible_queue_pr(
            pr, owner=owner, repo=repo, recovery_labels=recovery_labels
        )
        if not eligible:
            continue
        if recovery_only and not is_recovery:
            continue

        mergeable = str(pr.get("mergeable") or "").upper()
        merge_state = str(pr.get("mergeStateStatus") or "").upper()

        if mergeable == "CONFLICTING":
            continue
        if merge_state in IN_FLIGHT_MERGE_STATES:
            in_flight_numbers.append(number)
            continue
        if merge_state == "BEHIND" and mergeable == "MERGEABLE":
            head_sha = str(pr.get("headRefOid") or "")
            if len(head_sha) == 40:
                priority = 0 if is_recovery else 1
                candidates.append((priority, number, pr))

    if in_flight_numbers:
        in_flight_numbers.sort()
        return {
            "action": "skip",
            "pr_number": "",
            "head_sha": "",
            "main_health": main_health,
            "reason": f"head_pr_already_in_flight:#{in_flight_numbers[0]}",
        }

    if not candidates:
        suffix = f"main_health_{main_health}_no_recovery_pr" if recovery_only else "no_behind_queue_pr"
        return {
            "action": "skip",
            "pr_number": "",
            "head_sha": "",
            "main_health": main_health,
            "reason": suffix,
        }

    candidates.sort(key=lambda item: (item[0], item[1]))
    priority, chosen_number, chosen_pr = candidates[0]
    role = "recovery" if priority == 0 else "normal"
    return {
        "action": "update",
        "pr_number": str(chosen_number),
        "head_sha": str(chosen_pr["headRefOid"]),
        "main_health": main_health,
        "reason": f"selected_head_{role}_pr:#{chosen_number}",
    }


def _read_runs(path: Path) -> list[dict[str, Any]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    if isinstance(data, dict) and isinstance(data.get("workflow_runs"), list):
        return data["workflow_runs"]
    if isinstance(data, list):
        return data
    raise ValueError(f"无法识别 runs JSON 结构: {path}")


def _read_prs(path: Path) -> list[dict[str, Any]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    if isinstance(data, list):
        return data
    if isinstance(data, dict):
        nodes = (
            data.get("data", {})
            .get("repository", {})
            .get("pullRequests", {})
            .get("nodes")
        )
        if isinstance(nodes, list):
            return nodes
    raise ValueError(f"无法识别 PRs JSON 结构: {path}")


def _write_github_output(path: Path, result: dict[str, str]) -> None:
    lines = [f"{key}={value}" for key, value in result.items()]
    with path.open("a", encoding="utf-8") as handle:
        handle.write("\n".join(lines) + "\n")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runs-json", type=Path)
    parser.add_argument("--prs-json", type=Path)
    parser.add_argument("--owner", required=True)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--main-sha", default="")
    parser.add_argument("--api-status", choices=("ok", "error"), default="ok")
    parser.add_argument("--github-output", type=Path)
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    if args.api_status != "ok" or args.runs_json is None or args.prs_json is None:
        result = select_pr_to_update(
            runs=[], prs=[], owner=args.owner, repo=args.repo, api_ok=False
        )
    else:
        try:
            runs = _read_runs(args.runs_json)
            prs = _read_prs(args.prs_json)
        except (OSError, json.JSONDecodeError, ValueError) as exc:
            print(f"WARN: 解析输入 JSON 失败，按 fail-closed 跳过: {exc}", file=sys.stderr)
            result = select_pr_to_update(
                runs=[], prs=[], owner=args.owner, repo=args.repo, api_ok=False
            )
        else:
            result = select_pr_to_update(
                runs=runs,
                prs=prs,
                owner=args.owner,
                repo=args.repo,
                main_sha=args.main_sha,
                api_ok=True,
            )

    if args.github_output:
        _write_github_output(args.github_output, result)
    print(json.dumps(result, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
