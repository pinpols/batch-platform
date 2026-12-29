#!/usr/bin/env python3
# 用途：基于 Surefire/Failsafe 历史耗时分析测试分片均衡度与 P95 预算，并生成 LPT 动态重分配建议。
# 用法：在仓库根目录执行 python3 scripts/ci/balance-test-shards.py --reports-dir <目录> [--shards 4] [--budget-profile pr-normal|pr-high|full]。
"""基于 JUnit XML 历史耗时计算测试分片均衡度、最长分片瓶颈与 LPT 动态重分配方案。

对照后端 P95 目标预算：
- pr-normal：<= 480s (8 分钟)
- pr-high：<= 900s (15 分钟)
- full：<= 1500s (25 分钟)
"""

from __future__ import annotations

import argparse
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

P95_BUDGETS_SECONDS = {
    "pr-normal": 480.0,
    "pr-high": 900.0,
    "full": 1500.0,
}


def collect_suite_timings(reports_dir: Path) -> list[dict[str, object]]:
    """递归解析 Surefire/Failsafe TEST-*.xml 获取测试类耗时清单。"""
    timings: list[dict[str, object]] = []
    if not reports_dir.exists():
        return timings
    for xml_path in sorted(reports_dir.rglob("TEST-*.xml")):
        try:
            root = ET.parse(xml_path).getroot()
        except ET.ParseError:
            continue
        name = root.attrib.get("name") or xml_path.stem.removeprefix("TEST-")
        try:
            elapsed = float(root.attrib.get("time", "0") or 0.0)
        except ValueError:
            elapsed = 0.0
        tests = int(root.attrib.get("tests", "0") or 0)
        timings.append(
            {
                "name": name,
                "seconds": round(max(0.0, elapsed), 3),
                "tests": tests,
                "source": xml_path.name,
            }
        )
    return timings


def compute_lpt_shards(
    timings: list[dict[str, object]],
    shard_count: int,
) -> list[dict[str, object]]:
    """使用最长处理时间优先（LPT）贪心算法将测试类均衡分配到指定数量分片。"""
    count = max(1, shard_count)
    buckets: list[dict[str, object]] = [
        {"shard": idx + 1, "total_seconds": 0.0, "classes": []}
        for idx in range(count)
    ]
    ordered = sorted(timings, key=lambda item: (-float(item["seconds"]), str(item["name"])))
    for item in ordered:
        lightest = min(buckets, key=lambda b: float(b["total_seconds"]))
        lightest["total_seconds"] = round(float(lightest["total_seconds"]) + float(item["seconds"]), 3)
        lightest["classes"].append(item["name"])
    return buckets


def evaluate_balance(
    timings: list[dict[str, object]],
    *,
    shard_count: int = 4,
    budget_profile: str = "full",
) -> dict[str, object]:
    """生成分片均衡评估报告、慢测试 Top 10 与 P95 预算检查结论。"""
    buckets = compute_lpt_shards(timings, shard_count)
    totals = [float(b["total_seconds"]) for b in buckets]
    total_all = round(sum(totals), 3)
    max_shard = max(totals) if totals else 0.0
    avg_shard = (total_all / len(totals)) if totals else 0.0
    imbalance_ratio = round(max_shard / avg_shard, 3) if avg_shard > 0 else 1.0
    budget = P95_BUDGETS_SECONDS.get(budget_profile, P95_BUDGETS_SECONDS["full"])
    slowest = sorted(timings, key=lambda item: -float(item["seconds"]))[:10]

    return {
        "budget_profile": budget_profile,
        "budget_seconds": budget,
        "within_budget": max_shard <= budget,
        "total_classes": len(timings),
        "total_seconds": total_all,
        "max_shard_seconds": round(max_shard, 3),
        "avg_shard_seconds": round(avg_shard, 3),
        "imbalance_ratio": imbalance_ratio,
        "shards": buckets,
        "top_slowest": slowest,
    }


def render_markdown(report: dict[str, object]) -> str:
    """渲染用于 GITHUB_STEP_SUMMARY 的分片耗时均衡 Markdown 摘要。"""
    status = "✅ 达标" if report["within_budget"] else "⚠️ 超出预算"
    lines = [
        f"### 后端测试分片耗时均衡评估（{report['budget_profile']}）",
        f"- 预算状态：{status}（最长分片 `{report['max_shard_seconds']}s` / 目标 `<= {report['budget_seconds']}s`）",
        f"- 测试类总数：`{report['total_classes']}`，累计耗时：`{report['total_seconds']}s`，均衡比（max/avg）：`{report['imbalance_ratio']}`",
        "",
        "| 分片 | 建议分配类数 | 预计耗时(s) |",
        "|---|---:|---:|",
    ]
    for shard in report["shards"]:
        lines.append(
            f"| shard-{shard['shard']} | {len(shard['classes'])} | {shard['total_seconds']} |"
        )
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    """命令行入口。"""
    parser = argparse.ArgumentParser(description="后端 JUnit 测试耗时分片均衡工具")
    parser.add_argument("--reports-dir", required=True, help="Surefire/Failsafe 报告目录")
    parser.add_argument("--shards", type=int, default=4, help="目标分片数量")
    parser.add_argument(
        "--budget-profile",
        choices=tuple(P95_BUDGETS_SECONDS.keys()),
        default="full",
    )
    parser.add_argument("--out-json", default="")
    parser.add_argument("--summary", default="")
    parser.add_argument("--fail-on-budget", action="store_true")
    args = parser.parse_args(argv)

    timings = collect_suite_timings(Path(args.reports_dir))
    report = evaluate_balance(
        timings,
        shard_count=args.shards,
        budget_profile=args.budget_profile,
    )
    if args.out_json:
        out = Path(args.out_json)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    if args.summary:
        with open(args.summary, "a", encoding="utf-8") as fh:
            fh.write(render_markdown(report))

    print(json.dumps(report, ensure_ascii=False, sort_keys=True))
    if args.fail_on_budget and not report["within_budget"]:
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
