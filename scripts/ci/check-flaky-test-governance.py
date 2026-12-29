#!/usr/bin/env python3
# 用途：flaky 测试隔离治理。
# 用法：在仓库根目录执行 python3 scripts/ci/check-flaky-test-governance.py；参数与前置环境见下方说明及所属 README。
"""校验 flaky 测试隔离项的责任人、Issue 和到期日。"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import re
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
ANNOTATION = re.compile(r"@FlakyTest\s*\((.*?)\)", re.DOTALL)
FIELD = re.compile(r'\b(issue|owner|expiresOn)\s*=\s*"([^"]+)"')


def find_violations(root: Path, today: dt.date) -> list[str]:
    violations: list[str] = []
    for path in root.glob("**/src/test/**/*.java"):
        text = path.read_text(encoding="utf-8")
        for match in ANNOTATION.finditer(text):
            fields = dict(FIELD.findall(match.group(1)))
            location = path.relative_to(root)
            missing = {"issue", "owner", "expiresOn"} - fields.keys()
            if missing:
                violations.append(f"{location}: 缺少 {', '.join(sorted(missing))}")
                continue
            if not (fields["issue"].startswith("http") or fields["issue"].startswith("#")):
                violations.append(f"{location}: issue 必须是 URL 或 #编号")
            if not fields["owner"].startswith("@"):
                violations.append(f"{location}: owner 必须使用 @账号或 @团队")
            try:
                expires_on = dt.date.fromisoformat(fields["expiresOn"])
            except ValueError:
                violations.append(f"{location}: expiresOn 必须是 YYYY-MM-DD")
                continue
            if expires_on < today:
                violations.append(f"{location}: flaky 隔离已于 {expires_on} 到期")
    return violations


def check_flaky_report(report_path: Path, max_failure_rate: float) -> list[str]:
    """校验历史 flaky 统计报告中的失败率阈值与整改登记完整性。"""
    if not report_path.is_file():
        return [f"flaky 报告文件不存在: {report_path}"]
    data = json.loads(report_path.read_text(encoding="utf-8"))
    entries = data if isinstance(data, list) else data.get("tests", [])
    violations: list[str] = []
    for item in entries:
        if not isinstance(item, dict):
            continue
        name = str(item.get("name") or item.get("class") or "unknown")
        rate = float(item.get("failure_rate", 0.0))
        if rate > max_failure_rate:
            owner = str(item.get("owner") or "")
            deadline = str(item.get("expiresOn") or item.get("deadline") or "")
            if not owner.startswith("@") or not deadline:
                violations.append(
                    f"{name}: flaky 失败率 {rate:.2%} 超阈值 {max_failure_rate:.2%} 且缺少 @owner 或整改期限"
                )
    return violations


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--today", type=dt.date.fromisoformat, default=dt.date.today())
    parser.add_argument("--flaky-report", default="", help="可选：JSON 格式 flaky 失败率统计报告路径")
    parser.add_argument("--max-failure-rate", type=float, default=0.05, help="允许无整改登记的最大失败率")
    args = parser.parse_args()
    violations = find_violations(ROOT, args.today)
    if args.flaky_report:
        violations.extend(check_flaky_report(Path(args.flaky_report), args.max_failure_rate))
    if violations:
        print("flaky 测试隔离治理检查失败：", file=sys.stderr)
        for violation in violations:
            print(f"  - {violation}", file=sys.stderr)
        return 1
    count = sum(
        len(ANNOTATION.findall(path.read_text(encoding="utf-8")))
        for path in ROOT.glob("**/src/test/**/*.java")
    )
    print(f"flaky 测试隔离治理检查通过：{count} 个隔离项")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
