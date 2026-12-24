#!/usr/bin/env python3
# 用途：将 docs/changelog.d/*.md 无冲突变更片段汇总并归档至 CHANGELOG.md。
# 用法：python3 scripts/ci/assemble-changelog-fragments.py [--version X.Y.Z] [--keep-fragments]。
"""在发版或整理变更日志时，把每 PR 独立片段文件聚合到 CHANGELOG.md 并清理已归档片段。"""

from __future__ import annotations

import argparse
import re
from pathlib import Path

SECTION_ORDER = ("Added", "Changed", "Fixed", "Removed", "Notes")
SECTION_ALIASES = {name.lower(): name for name in SECTION_ORDER}
HEADING_RE = re.compile(r"^###\s+([A-Za-z]+)\s*$")
VERSION_HEADING_RE_TEMPLATE = r"^##\s+\[?{version}\]?.*$"


def discover_fragments(fragments_dir: Path) -> list[Path]:
    if not fragments_dir.is_dir():
        return []
    return sorted(
        path
        for path in fragments_dir.glob("*.md")
        if path.is_file() and path.name.lower() != "readme.md"
    )


def parse_fragment(content: str) -> dict[str, list[str]]:
    grouped: dict[str, list[str]] = {section: [] for section in SECTION_ORDER}
    current_section = "Changed"
    for raw_line in content.splitlines():
        line = raw_line.rstrip()
        stripped = line.strip()
        if not stripped or stripped.startswith("<!--"):
            continue
        heading_match = HEADING_RE.fullmatch(stripped)
        if heading_match:
            alias = SECTION_ALIASES.get(heading_match.group(1).lower())
            if alias:
                current_section = alias
            continue
        if stripped.startswith(("- ", "* ")):
            grouped[current_section].append(f"- {stripped[2:].strip()}")
        else:
            grouped[current_section].append(f"- {stripped}")
    return {k: v for k, v in grouped.items() if v}


def render_grouped_entries(grouped: dict[str, list[str]]) -> str:
    blocks: list[str] = []
    for section in SECTION_ORDER:
        items = grouped.get(section)
        if not items:
            continue
        blocks.append(f"### {section}\n" + "\n".join(items))
    return "\n\n".join(blocks)


def insert_into_changelog(changelog_text: str, rendered_block: str, version: str | None) -> str:
    if version:
        pattern = re.compile(
            VERSION_HEADING_RE_TEMPLATE.format(version=re.escape(version)),
            re.M,
        )
    else:
        pattern = re.compile(r"^##\s+\[Unreleased\]\s*$", re.M)

    match = pattern.search(changelog_text)
    if not match:
        target_label = f"[{version}]" if version else "[Unreleased]"
        raise ValueError(f"CHANGELOG.md 中未找到目标版本段：{target_label}")

    insert_pos = match.end()
    tail = changelog_text[insert_pos:].lstrip("\n")
    return f"{changelog_text[:insert_pos]}\n\n{rendered_block}\n\n{tail}"


def assemble_fragments(
    repo_root: Path,
    version: str | None = None,
    manifest_out: Path | None = None,
) -> list[Path]:
    fragments_dir = repo_root / "docs" / "changelog.d"
    fragments = discover_fragments(fragments_dir)
    if not fragments:
        return []

    merged: dict[str, list[str]] = {section: [] for section in SECTION_ORDER}
    for fragment in fragments:
        parsed = parse_fragment(fragment.read_text(encoding="utf-8"))
        for section, items in parsed.items():
            merged[section].extend(items)

    rendered = render_grouped_entries(merged)
    if rendered:
        changelog_path = repo_root / "CHANGELOG.md"
        updated = insert_into_changelog(
            changelog_path.read_text(encoding="utf-8"),
            rendered,
            version,
        )
        changelog_path.write_text(updated, encoding="utf-8")

    if manifest_out is not None:
        rel_paths = [fragment.relative_to(repo_root).as_posix() for fragment in fragments]
        manifest_out.write_text("\n".join(rel_paths) + "\n", encoding="utf-8")
    return fragments


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", help="目标版本号（如 1.0.1）；省略时合入 [Unreleased]")
    parser.add_argument(
        "--manifest-out",
        type=Path,
        help="将已汇总的碎片相对路径写入清单文件，供发版流程归档移动至已发布子目录",
    )
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parents[2]
    assembled = assemble_fragments(
        repo_root=repo_root,
        version=args.version,
        manifest_out=args.manifest_out,
    )
    print(f"已汇总 {len(assembled)} 个 changelog 碎片文件。")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
