#!/usr/bin/env python3
# 用途：校验 PR Gate 与 Full CI Gate 覆盖差异矩阵、真实分片归属及历史漏检回归测试清单完整性。
# 用法：在仓库根目录执行 python3 scripts/ci/check-pr-full-gate-parity.py。
# 扫描域：PR Gate 与 Full CI Gate 作业覆盖映射与历史回归测试真实分片归属
# 独立规则：确保新增 Full Gate 作业必有 PR 覆盖策略、引用作业存在且历史漏检回归用例真实归属所登记分片
"""校验 docs/governance/ci-gate-coverage-matrix.json 与真实 workflow 定义同步。

防止出现以下覆盖缺口与假绿：
1. 新增 Full CI Gate 作业未在覆盖矩阵登记 PR 策略；
2. 覆盖矩阵引用已改名/删除的 PR Gate 或 Full Gate 作业 ID；
3. full-only 例外缺少有效理由；
4. 历史漏检回归测试文件被重命名、移动、删除，或登记的 shard_job 并未真实执行该模块/测试类。
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GATE_CODE = "CI_GATE_PARITY"
GATE_NAME = "PR 与 Full Gate 覆盖差异治理"
VALID_STRATEGIES = frozenset({"required", "risk-tiered", "full-only"})
JOB_KEY_RE = re.compile(r"^  ([A-Za-z0-9_-]+):\s*(?:#.*)?$")
VERIFY_PL_RE = re.compile(r"\./mvnw\s+verify\s+-pl\s+([A-Za-z0-9,_/-]+)(?P<tail>.*?)(?:\n|$)")
SHARD_LIST_FILE_RE = re.compile(r"(scripts/ci/test-shards/[A-Za-z0-9_.-]+\.txt)")


def extract_workflow_job_blocks(workflow_path: Path) -> dict[str, str]:
    """解析 GitHub Actions workflow 顶层 jobs 键及其完整块文本。"""
    blocks: dict[str, list[str]] = {}
    in_jobs = False
    current_job: str | None = None
    for raw_line in workflow_path.read_text(encoding="utf-8").splitlines():
        if re.match(r"^jobs:\s*(?:#.*)?$", raw_line):
            in_jobs = True
            continue
        if in_jobs and raw_line and not raw_line.startswith((" ", "\t", "#")):
            in_jobs = False
            current_job = None
            continue
        if not in_jobs:
            continue
        match = JOB_KEY_RE.match(raw_line)
        if match:
            current_job = match.group(1)
            blocks[current_job] = [raw_line]
            continue
        if current_job is not None:
            blocks[current_job].append(raw_line)
    return {k: "\n".join(v) for k, v in blocks.items()}


def extract_workflow_jobs(workflow_path: Path) -> set[str]:
    """解析 GitHub Actions workflow 文件的顶层 jobs 键集合。"""
    return set(extract_workflow_job_blocks(workflow_path).keys())


def module_of_test_path(rel_path: str) -> str:
    """从测试文件相对路径提取所属 Maven 模块路径。"""
    if "/src/test/" in rel_path:
        return rel_path.split("/src/test/", 1)[0]
    return rel_path.split("/", 1)[0]


def verify_shard_ownership(
    root: Path,
    *,
    cls_name: str,
    rel_path: str,
    shard_job: str,
    job_block: str,
) -> list[str]:
    """验证 historical_regression_tests 登记的 shard_job 确实执行该测试所在模块且未将其排除。"""
    errors: list[str] = []
    normalized = re.sub(r"\\\s*\n\s*", " ", job_block)
    verify_modules: set[str] = set()
    explicit_excludes: set[str] = set()

    for match in VERIFY_PL_RE.finditer(normalized):
        tail = match.group("tail")
        if "-DskipITs=false" not in tail:
            continue
        verify_modules.update(m.strip() for m in match.group(1).split(",") if m.strip())
        for exc in re.findall(r"!([A-Za-z0-9_*]+)", tail):
            explicit_excludes.add(exc)

    module = module_of_test_path(rel_path)
    if not verify_modules:
        errors.append(
            f"历史漏检回归测试 {cls_name} 绑定的 shard_job '{shard_job}' 未执行 `mvnw verify -DskipITs=false`"
        )
        return errors

    if module not in verify_modules:
        errors.append(
            f"历史漏检回归测试 {cls_name} 所属模块 '{module}' 不在 shard_job '{shard_job}' 的 verify -pl ({sorted(verify_modules)}) 中"
        )

    if cls_name in explicit_excludes:
        errors.append(
            f"历史漏检回归测试 {cls_name} 在 shard_job '{shard_job}' 中被显式排除 (!{cls_name})"
        )

    # 校验基于分片清单文件（scripts/ci/test-shards/*.txt）的包含/排除语义。
    for shard_file_rel in SHARD_LIST_FILE_RE.findall(job_block):
        shard_file = root / shard_file_rel
        if not shard_file.is_file():
            continue
        listed = {
            line.strip()
            for line in shard_file.read_text(encoding="utf-8").splitlines()
            if line.strip() and not line.strip().startswith("#")
        }
        is_exclude_list = bool(
            re.search(rf"sed\s+['\"]s/\^/!/['\"]\s+{re.escape(shard_file_rel)}", job_block)
        )
        if is_exclude_list:
            if cls_name in listed:
                errors.append(
                    f"历史漏检回归测试 {cls_name} 被 {shard_file_rel} 从 shard_job '{shard_job}' 排除"
                )
        else:
            if cls_name not in listed:
                errors.append(
                    f"历史漏检回归测试 {cls_name} 未列在 shard_job '{shard_job}' 的白名单 {shard_file_rel} 中"
                )

    return errors


def validate_parity(root: Path) -> list[str]:
    """执行 PR 与 Full CI Gate 覆盖差异与历史回归测试真实分片归属校验。"""
    errors: list[str] = []
    matrix_path = root / "docs/governance/ci-gate-coverage-matrix.json"
    full_wf = root / ".github/workflows/full-ci-gate.yml"
    pr_wf = root / ".github/workflows/pr-gate.yml"

    for required_file in (matrix_path, full_wf, pr_wf):
        if not required_file.is_file():
            return [f"缺少必需文件: {required_file.relative_to(root)}"]

    matrix = json.loads(matrix_path.read_text(encoding="utf-8"))
    full_job_blocks = extract_workflow_job_blocks(full_wf)
    actual_full_jobs = set(full_job_blocks.keys())
    actual_pr_jobs = extract_workflow_jobs(pr_wf)
    declared_jobs: dict[str, dict[str, object]] = matrix.get("full_gate_jobs", {})

    missing_in_matrix = sorted(actual_full_jobs - set(declared_jobs.keys()))
    stale_in_matrix = sorted(set(declared_jobs.keys()) - actual_full_jobs)

    for job in missing_in_matrix:
        errors.append(f"full-ci-gate.yml 作业 '{job}' 未登记到 docs/governance/ci-gate-coverage-matrix.json")
    for job in stale_in_matrix:
        errors.append(f"ci-gate-coverage-matrix.json 登记了不存在的 Full Gate 作业 '{job}'")

    for job, entry in sorted(declared_jobs.items()):
        strategy = str(entry.get("pr_coverage", ""))
        if strategy not in VALID_STRATEGIES:
            errors.append(f"作业 '{job}' 的 pr_coverage='{strategy}' 非法（须为 {sorted(VALID_STRATEGIES)}）")
        pr_jobs = entry.get("pr_jobs", [])
        if not isinstance(pr_jobs, list):
            errors.append(f"作业 '{job}' 的 pr_jobs 必须为数组")
            continue
        if strategy in {"required", "risk-tiered"} and not pr_jobs:
            errors.append(f"作业 '{job}' 声明为 {strategy}，必须映射至少一个 pr-gate.yml 作业")
        for pr_job in pr_jobs:
            if pr_job not in actual_pr_jobs:
                errors.append(f"作业 '{job}' 映射的 PR Gate 作业 '{pr_job}' 在 pr-gate.yml 中不存在")
        rationale = str(entry.get("rationale", "")).strip()
        if len(rationale) < 6:
            errors.append(f"作业 '{job}' 缺少有效 rationale 说明（至少 6 字）")

    regressions = matrix.get("historical_regression_tests", [])
    if not isinstance(regressions, list) or not regressions:
        errors.append("historical_regression_tests 必须至少登记一项历史漏检回归测试")
    else:
        for item in regressions:
            cls_name = str(item.get("class", "")).strip()
            rel_path = str(item.get("path", "")).strip()
            shard_job = str(item.get("shard_job", "")).strip()
            if not cls_name or not rel_path or not shard_job:
                errors.append(f"historical_regression_tests 存在字段不完整项: {item}")
                continue
            target = root / rel_path
            if not target.is_file():
                errors.append(f"历史漏检回归测试文件缺失（可能被移动或删除）: {rel_path}")
            elif cls_name not in target.read_text(encoding="utf-8", errors="ignore"):
                errors.append(f"历史漏检回归测试文件 {rel_path} 中未找到类定义 {cls_name}")
            if shard_job not in actual_full_jobs:
                errors.append(f"历史漏检回归测试 {cls_name} 绑定的 shard_job '{shard_job}' 不存在")
            else:
                errors.extend(
                    verify_shard_ownership(
                        root,
                        cls_name=cls_name,
                        rel_path=rel_path,
                        shard_job=shard_job,
                        job_block=full_job_blocks[shard_job],
                    )
                )

    return errors


def main() -> int:
    """命令行入口。"""
    errors = validate_parity(ROOT)
    if errors:
        print(f"❌ 不通过 | code={GATE_CODE} | gate={GATE_NAME} | exit_code=1")
        for error in errors:
            print(f"  - {error}", file=sys.stderr)
        return 1
    print(f"✅ 通过 | code={GATE_CODE} | gate={GATE_NAME}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
