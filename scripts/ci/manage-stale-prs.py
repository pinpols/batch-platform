#!/usr/bin/env python3
# 用途：自动识别并温和提醒或关闭长期无活动的陈旧 PR。
# 用法：python3 scripts/ci/manage-stale-prs.py --repo <owner/repo> [--stale-days 14] [--close-days 14] [--dry-run]。
"""定期巡检开放 PR，对长期无活动 PR 打 stale 标签提醒并在宽限期后自动关闭。"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import subprocess

DEFAULT_EXEMPT_LABELS = frozenset({"keep-open", "pinned", "release", "automerge"})
STALE_LABEL = "stale"


def parse_iso_utc(value: str) -> dt.datetime:
    return dt.datetime.fromisoformat(value.replace("Z", "+00:00")).astimezone(dt.timezone.utc)


def decide_stale_action(
    pr: dict[str, object],
    now: dt.datetime,
    stale_days: int = 14,
    close_days: int = 14,
    exempt_labels: frozenset[str] = DEFAULT_EXEMPT_LABELS,
) -> str:
    """返回 'exempt' | 'unmark' | 'mark_stale' | 'close' | 'noop'。"""
    labels = {
        str(item.get("name", ""))
        for item in (pr.get("labels", []) if isinstance(pr.get("labels"), list) else [])
        if isinstance(item, dict)
    }
    if labels & exempt_labels:
        return "exempt"

    updated_at = parse_iso_utc(str(pr["updated_at"]))
    idle_days = (now - updated_at).total_seconds() / 86400.0
    is_stale = STALE_LABEL in labels

    if is_stale:
        if idle_days < stale_days:
            return "unmark"
        if idle_days >= stale_days + close_days:
            return "close"
        return "noop"

    if idle_days >= stale_days:
        return "mark_stale"
    return "noop"


def gh_json(args: list[str]) -> object:
    output = subprocess.check_output(["gh", *args], text=True)
    return json.loads(output) if output.strip() else []


def ensure_stale_label(repo: str) -> None:
    subprocess.run(
        [
            "gh",
            "api",
            "-X",
            "POST",
            f"repos/{repo}/labels",
            "-f",
            f"name={STALE_LABEL}",
            "-f",
            "color=ededed",
            "-f",
            "description=长期无活动的陈旧 PR",
        ],
        check=False,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", required=True)
    parser.add_argument("--stale-days", type=int, default=14)
    parser.add_argument("--close-days", type=int, default=14)
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    now = dt.datetime.now(dt.timezone.utc)
    prs = gh_json(["api", "--paginate", f"repos/{args.repo}/pulls?state=open&per_page=100"])
    if not isinstance(prs, list):
        return 0

    if not args.dry_run:
        ensure_stale_label(args.repo)

    counts = {"mark_stale": 0, "close": 0, "unmark": 0, "exempt": 0, "noop": 0}
    for pr in prs:
        if not isinstance(pr, dict) or "number" not in pr:
            continue
        number = int(pr["number"])
        action = decide_stale_action(pr, now, args.stale_days, args.close_days)
        counts[action] += 1
        if action in {"exempt", "noop"}:
            continue
        print(f"PR #{number}: {action}{' (dry-run)' if args.dry_run else ''}")
        if args.dry_run:
            continue
        if action == "mark_stale":
            subprocess.run(
                ["gh", "pr", "edit", str(number), "--repo", args.repo, "--add-label", STALE_LABEL],
                check=True,
            )
            subprocess.run(
                [
                    "gh",
                    "pr",
                    "comment",
                    str(number),
                    "--repo",
                    args.repo,
                    "--body",
                    f"该 PR 已超过 {args.stale_days} 天无新活动，已自动标记为 `stale`。若仍需保留，请推送更新、评论或添加 `keep-open` 标签；否则将在再过 {args.close_days} 天后自动关闭。",
                ],
                check=True,
            )
        elif action == "unmark":
            subprocess.run(
                ["gh", "pr", "edit", str(number), "--repo", args.repo, "--remove-label", STALE_LABEL],
                check=True,
            )
        elif action == "close":
            subprocess.run(
                [
                    "gh",
                    "pr",
                    "close",
                    str(number),
                    "--repo",
                    args.repo,
                    "--comment",
                    f"该 PR 标记 `stale` 后已超过 {args.close_days} 天无新活动，现自动关闭以保持主干队列整洁；随时可重新打开。",
                ],
                check=True,
            )

    print(f"陈旧 PR 巡检完成：{counts}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
