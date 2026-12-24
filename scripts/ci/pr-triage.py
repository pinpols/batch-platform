#!/usr/bin/env python3
# 用途：PR 标题 Conventional Commits 校验、自动路径/体积打标与单条汇总评论维护。
# 用法：python3 scripts/ci/pr-triage.py lint-title --title "<标题>" | apply --repo <owner/repo> --pr <编号> --base <基线> --head <提交>。
"""为 PR 提供标题规范检查、自动 size/area 打标以及可原地更新的汇总评论。"""

from __future__ import annotations

import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

CONVENTIONAL_TITLE_RE = re.compile(
    r"^(feat|fix|perf|refactor|docs|test|build|ci|chore|revert|style|release)"
    r"(\([a-z0-9][a-z0-9_./-]*\))?"
    r"!?: "
    r".+\S$"
)
REVERT_TITLE_RE = re.compile(r'^Revert ".*"$')
SUMMARY_MARKER = "<!-- pr-triage-summary -->"

SIZE_THRESHOLDS = (
    (50, "size/XS"),
    (200, "size/S"),
    (500, "size/M"),
    (1000, "size/L"),
)
SIZE_LABEL_XL = "size/XL"

AREA_RULES: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("area/orchestrator", ("batch-orchestrator/",)),
    ("area/console", ("batch-console-api/", "docs/api/console-api.openapi.yaml")),
    ("area/workers", ("batch-worker/", "batch-trigger/")),
    ("area/sdk", ("sdk/", "batch-worker-sdk", "docs/api/sdk-")),
    ("area/db", ("db/migration/", "scripts/db/")),
    ("area/ci", (".github/", "scripts/ci/", "scripts/local/")),
    ("area/deploy", ("helm/", "deploy/", "docker-compose", "Dockerfile")),
    ("area/common", ("batch-common/", "batch-test-support/", "pom.xml")),
    ("area/docs", ("docs/", "README.md", "CHANGELOG.md")),
)

LABEL_COLORS = {
    "size/XS": "0e8a16",
    "size/S": "53c41a",
    "size/M": "fbca04",
    "size/L": "e99695",
    "size/XL": "d93f0b",
    "area/orchestrator": "1d76db",
    "area/console": "0052cc",
    "area/workers": "5319e7",
    "area/sdk": "006b75",
    "area/db": "b60205",
    "area/ci": "0e8a16",
    "area/deploy": "fbca04",
    "area/common": "c5def5",
    "area/docs": "0075ca",
}


def validate_pr_title(title: str) -> tuple[bool, str]:
    normalized = title.strip()
    if not normalized:
        return False, "PR 标题不能为空。"
    if CONVENTIONAL_TITLE_RE.fullmatch(normalized) or REVERT_TITLE_RE.fullmatch(normalized):
        return True, "PR 标题符合 Conventional Commits 规范。"
    return (
        False,
        "PR 标题需符合 Conventional Commits，例如：`feat(console): 支持批量导出`、"
        "`fix(ci): 修复缓存键` 或 `chore(deps): upgrade ...`。",
    )


def classify_size_label(total_changed_lines: int) -> str:
    for limit, label in SIZE_THRESHOLDS:
        if total_changed_lines <= limit:
            return label
    return SIZE_LABEL_XL


def classify_area_labels(paths: list[str]) -> list[str]:
    matched: list[str] = []
    for label, prefixes in AREA_RULES:
        if any(path.startswith(prefixes) for path in paths):
            matched.append(label)
    return matched


def render_summary_comment(
    files_count: int,
    additions: int,
    deletions: int,
    size_label: str,
    area_labels: list[str],
    precheck_markdown: str,
) -> str:
    total = additions + deletions
    areas_text = ", ".join(f"`{label}`" for label in area_labels) if area_labels else "`unclassified`"
    lines = [
        SUMMARY_MARKER,
        "### PR 变更速览",
        "",
        f"- **变更规模**：`{size_label}`（`{files_count}` 个文件，`+{additions} / -{deletions}`，共 `{total}` 行）",
        f"- **影响区域**：{areas_text}",
    ]
    if size_label == SIZE_LABEL_XL:
        lines.append(
            "- **拆分建议**：本次改动超过 1000 行，建议确认是否可按独立职责拆分为更小的 PR，以降低审查与合并冲突成本。"
        )
    if precheck_markdown.strip():
        lines.extend(
            [
                "",
                "<details>",
                "<summary>变更预检计划（受影响模块与预计门禁）</summary>",
                "",
                "```text",
                precheck_markdown.strip(),
                "```",
                "",
                "</details>",
            ]
        )
    return "\n".join(lines) + "\n"


def gh_json(args: list[str]) -> object:
    output = subprocess.check_output(["gh", *args], text=True)
    return json.loads(output) if output.strip() else {}


def ensure_labels_exist(repo: str, labels: list[str]) -> None:
    existing_raw = gh_json(["api", "--paginate", f"repos/{repo}/labels?per_page=100"])
    existing = {item["name"] for item in existing_raw if isinstance(item, dict) and "name" in item}
    for label in labels:
        if label in existing:
            continue
        subprocess.run(
            [
                "gh",
                "api",
                "-X",
                "POST",
                f"repos/{repo}/labels",
                "-f",
                f"name={label}",
                "-f",
                f"color={LABEL_COLORS.get(label, 'ededed')}",
            ],
            check=False,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )


def compute_target_labels(
    current_labels: list[str],
    size_label: str,
    area_labels: list[str],
) -> list[str]:
    """移除过期的 size/* 与 area/* 自动标签，保留人工标签并追加最新分类。"""
    target_labels = [
        label for label in current_labels if not label.startswith(("size/", "area/"))
    ]
    for label in [size_label, *area_labels]:
        if label not in target_labels:
            target_labels.append(label)
    return target_labels


def sync_pr_labels(repo: str, pr_number: int, size_label: str, area_labels: list[str]) -> None:
    pr_info = gh_json(["api", f"repos/{repo}/issues/{pr_number}"])
    current_labels = [
        item["name"]
        for item in (pr_info.get("labels", []) if isinstance(pr_info, dict) else [])
        if isinstance(item, dict) and "name" in item
    ]
    target_labels = compute_target_labels(current_labels, size_label, area_labels)

    ensure_labels_exist(repo, [size_label, *area_labels])
    payload = json.dumps({"labels": target_labels})
    subprocess.run(
        ["gh", "api", "-X", "PUT", f"repos/{repo}/issues/{pr_number}/labels", "--input", "-"],
        input=payload,
        text=True,
        check=True,
        stdout=subprocess.DEVNULL,
    )


def upsert_sticky_comment(repo: str, pr_number: int, body: str) -> None:
    comments = gh_json(["api", "--paginate", f"repos/{repo}/issues/{pr_number}/comments?per_page=100"])
    existing_id = None
    if isinstance(comments, list):
        for item in comments:
            if isinstance(item, dict) and SUMMARY_MARKER in str(item.get("body", "")):
                existing_id = item.get("id")
                break
    payload = json.dumps({"body": body})
    if existing_id:
        subprocess.run(
            ["gh", "api", "-X", "PATCH", f"repos/{repo}/issues/comments/{existing_id}", "--input", "-"],
            input=payload,
            text=True,
            check=True,
            stdout=subprocess.DEVNULL,
        )
    else:
        subprocess.run(
            ["gh", "api", "-X", "POST", f"repos/{repo}/issues/{pr_number}/comments", "--input", "-"],
            input=payload,
            text=True,
            check=True,
            stdout=subprocess.DEVNULL,
        )


def run_apply(repo: str, pr_number: int, base_sha: str, head_sha: str) -> int:
    files = gh_json(["api", "--paginate", f"repos/{repo}/pulls/{pr_number}/files?per_page=100"])
    if not isinstance(files, list):
        files = []
    paths = [str(item.get("filename", "")) for item in files if isinstance(item, dict)]
    additions = sum(int(item.get("additions", 0)) for item in files if isinstance(item, dict))
    deletions = sum(int(item.get("deletions", 0)) for item in files if isinstance(item, dict))

    size_label = classify_size_label(additions + deletions)
    area_labels = classify_area_labels(paths)

    precheck_markdown = ""
    plan_script = Path(__file__).resolve().parent / "plan-change-precheck.py"
    if base_sha and head_sha and plan_script.is_file():
        proc = subprocess.run(
            [sys.executable, str(plan_script), "--base", base_sha, "--head", head_sha],
            capture_output=True,
            text=True,
            check=False,
        )
        if proc.returncode == 0:
            precheck_markdown = proc.stdout

    sync_pr_labels(repo, pr_number, size_label, area_labels)
    summary = render_summary_comment(
        files_count=len(paths),
        additions=additions,
        deletions=deletions,
        size_label=size_label,
        area_labels=area_labels,
        precheck_markdown=precheck_markdown,
    )
    upsert_sticky_comment(repo, pr_number, summary)
    print(f"已更新 PR #{pr_number} 标签（{size_label}, {area_labels}）与单条汇总评论。")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)

    lint_parser = subparsers.add_parser("lint-title", help="校验 PR 标题是否符合 Conventional Commits")
    lint_parser.add_argument("--title", required=True)

    apply_parser = subparsers.add_parser("apply", help="自动为 PR 打标并维护单条汇总评论")
    apply_parser.add_argument("--repo", required=True)
    apply_parser.add_argument("--pr", required=True, type=int)
    apply_parser.add_argument("--base", default="")
    apply_parser.add_argument("--head", default="")

    args = parser.parse_args()
    if args.command == "lint-title":
        ok, message = validate_pr_title(args.title)
        print(f"{'✅ 通过' if ok else '❌ 不通过'} | code=PR_TITLE_LINT | {message}")
        return 0 if ok else 1
    return run_apply(args.repo, args.pr, args.base, args.head)


if __name__ == "__main__":
    raise SystemExit(main())
