#!/usr/bin/env python3
# 用途：按 PR 风险等级与数据库/Mapper 变更动态选出高风险集成测试类，防止 L2/L3 变更在 PR 阶段漏跑 IT。
# 用法：python3 scripts/ci/select-high-risk-integration-tests.py --shard <分片> --risk-tier <L0-L3> --db-contract-required <true|false> --base <sha> --head <sha>。
"""按风险等级（L2/L3）与数据库/Mapper 变更补充 PR 阶段需要执行的集成测试清单。

与 run-pr-coverage-integration.sh 配合使用：
1. 发生 db/migration、scripts/db 或工作流迁移脚本/代码变更时，强制纳入所属分片全部 `*MigrationIntegrationTest`
   （如 `LocalFlywayPlatformMigrationsIntegrationTest`、`BatchDaySqlMigrationsIntegrationTest`）；
2. 发生 Mapper XML / `*Mapper.java` / db/migration 变更时，强制纳入所属分片全部 `*MapperIntegrationTest`
   （含 PR #1693 暴露的 `JobMonitoringPolicyMapperIntegrationTest`）；
3. 发生 L3 核心共享层或高风险状态机/调度/租约变更时，纳入所属分片全部迁移与 Mapper 集成测试以及直接引用受影响源码的 `*IntegrationTest`。
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]

SHARD_MODULES: dict[str, tuple[str, ...]] = {
    "a": ("batch-orchestrator", "batch-worker/core"),
    "a-extra": ("batch-orchestrator",),
    "b1": (
        "batch-common",
        "batch-test-support",
        "batch-trigger",
        "batch-worker/process",
        "batch-worker/dispatch",
    ),
    "b2-workers": (
        "batch-worker/import",
        "batch-worker/export",
        "batch-worker/atomic",
    ),
    "b2-console": ("batch-console-api",),
    "b2-console-extra": ("batch-console-api",),
}


def changed_files(root: Path, base: str, head: str) -> list[str]:
    """返回 base...head 变更文件相对路径清单。"""
    if not base or not head:
        return []
    out = subprocess.check_output(
        ["git", "diff", "--no-renames", "--name-only", f"{base}...{head}"],
        cwd=root,
        text=True,
    )
    return [line.strip() for line in out.splitlines() if line.strip()]


def discover_module_integration_tests(root: Path, module: str) -> list[Path]:
    """扫描指定模块下的全部非抽象集成测试源文件。"""
    test_dir = root / module / "src" / "test" / "java"
    if not test_dir.is_dir():
        return []
    results: list[Path] = []
    for path in sorted(test_dir.rglob("*.java")):
        name = path.name
        if (
            name.startswith("Abstract")
            or name.endswith("E2eIT.java")
            or name == "ArchiveDiagnosticCadenceProbeIT.java"
        ):
            continue
        if name.endswith("IntegrationTest.java") or name.endswith("IT.java"):
            results.append(path)
    return results


def _has_migration_change(paths: list[str]) -> bool:
    for raw in paths:
        p = raw.removeprefix("./")
        lowered = p.lower()
        if (
            p.startswith("db/migration/")
            or p.startswith("scripts/db/")
            or "migration" in lowered
            or "promotion" in lowered
        ):
            return True
    return False


def _has_mapper_change(paths: list[str]) -> bool:
    for raw in paths:
        p = raw.removeprefix("./")
        if (
            "/src/main/resources/mapper/" in f"/{p}"
            or p.endswith("Mapper.java")
            or p.startswith("db/migration/")
        ):
            return True
    return False


def _has_worker_datasource_change(paths: list[str]) -> bool:
    for raw in paths:
        p = raw.removeprefix("./")
        if not p.endswith(".java") or "/src/main/" not in f"/{p}":
            continue
        if p == "batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/config/WorkerDataSourceSupport.java":
            return True
        if p.startswith("batch-worker/") and "DataSource" in Path(p).name:
            return True
    return False


def _has_atomic_datasource_or_executor_change(paths: list[str]) -> bool:
    for raw in paths:
        p = raw.removeprefix("./")
        if p == "batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/config/WorkerDataSourceSupport.java":
            return True
        if not (p.startswith("batch-worker/atomic/src/main/java/") and p.endswith(".java")):
            continue
        lowered = f"/{p.lower()}"
        if (
            "/config/" in lowered
            or "/sql/" in lowered
            or "/storedproc/" in lowered
            or Path(p).name == "AtomicExecutorProductionGuard.java"
        ):
            return True
    return False


def _has_archive_contract_change(paths: list[str]) -> bool:
    for raw in paths:
        p = raw.removeprefix("./")
        lowered = p.lower()
        if (
            p.startswith("db/migration/")
            or "/archive/" in f"/{lowered}"
            or (
                "archive" in Path(p).name.lower()
                and ("/src/main/" in f"/{p}" or p.startswith("scripts/db/"))
            )
        ):
            return True
    return False


ATOMIC_RECOVERY_INTEGRATION_TESTS = frozenset(
    {
        "BatchWorkerAtomicApplicationIntegrationTest",
        "BatchWorkerAtomicEndToEndIntegrationTest",
        "SqlTaskExecutorIntegrationTest",
        "StoredProcHardeningIntegrationTest",
    }
)

DB_BASELINE_AND_ARCHIVE_INTEGRATION_TESTS: dict[str, frozenset[str]] = {
    "batch-worker/import": frozenset(
        {
            "ImportIngressScanPersistenceIntegrationTest",
        }
    ),
    "batch-orchestrator": frozenset(
        {
            "BatchDayReplayOutputsOnlyIntegrationTest",
            "LineageEvidenceArchiveFallbackIntegrationTest",
            "MonitoringAlertRecoveryIntegrationTest",
            "OutboxReferenceIntegrityIntegrationTest",
        }
    ),
}


def select_high_risk_its(
    *,
    root: Path,
    shard: str,
    risk_tier: str,
    db_contract_required: bool,
    paths: list[str],
    already_scheduled: set[str] | None = None,
) -> dict[str, list[str]]:
    """根据分片、风险等级与变更路径计算需要追加执行的集成测试（按模块分组）。"""
    tier = risk_tier.strip().upper()
    modules = SHARD_MODULES.get(shard, ())
    if not modules:
        return {}

    migration_changed = _has_migration_change(paths)
    mapper_changed = _has_mapper_change(paths)
    archive_contract_changed = _has_archive_contract_change(paths)
    worker_datasource_changed = _has_worker_datasource_change(paths)
    atomic_datasource_or_executor_changed = _has_atomic_datasource_or_executor_change(paths)
    db_baseline_or_archive_changed = (
        migration_changed or archive_contract_changed or db_contract_required
    )
    escalated = (
        tier in {"L2", "L3"}
        or db_baseline_or_archive_changed
        or mapper_changed
        or worker_datasource_changed
        or atomic_datasource_or_executor_changed
    )
    if not escalated:
        return {}

    # 仅在主分片追加高风险 IT，避免 a 与 a-extra / b2-console 与 b2-console-extra 重复执行。
    if shard in {"a-extra", "b2-console-extra"}:
        return {}

    scheduled = already_scheduled or set()
    changed_stems = {
        Path(p).stem for p in paths if p.endswith(".java") and "/src/main/" in f"/{p}"
    }
    selected: dict[str, list[str]] = {}

    for module in modules:
        chosen: list[str] = []
        db_baseline_tests = DB_BASELINE_AND_ARCHIVE_INTEGRATION_TESTS.get(module, frozenset())
        for it_file in discover_module_integration_tests(root, module):
            cls = it_file.stem
            if cls in scheduled:
                continue
            include = False
            if (migration_changed or tier == "L3") and "Migration" in cls:
                include = True
            if (mapper_changed or db_contract_required or tier == "L3") and "Mapper" in cls:
                include = True
            if db_baseline_or_archive_changed and cls in db_baseline_tests:
                include = True
            if worker_datasource_changed and module.startswith("batch-worker/") and cls.endswith("ApplicationIntegrationTest"):
                include = True
            if atomic_datasource_or_executor_changed and module == "batch-worker/atomic" and cls in ATOMIC_RECOVERY_INTEGRATION_TESTS:
                include = True
            if not include and changed_stems:
                text = it_file.read_text(encoding="utf-8", errors="ignore")
                if any(stem in text for stem in changed_stems):
                    include = True
            if include:
                chosen.append(cls)
        if chosen:
            selected[module] = sorted(set(chosen))
    return selected


def main(argv: list[str] | None = None) -> int:
    """命令行入口：输出按模块分组的 `<module>\\t<TestA,TestB>` 行或 JSON。"""
    parser = argparse.ArgumentParser(description="高风险 PR 集成测试增量选测器")
    parser.add_argument("--shard", required=True, choices=tuple(SHARD_MODULES.keys()))
    parser.add_argument("--risk-tier", default="")
    parser.add_argument("--db-contract-required", default="false")
    parser.add_argument("--base", default="")
    parser.add_argument("--head", default="")
    parser.add_argument("--already-scheduled", default="", help="逗号分隔的既有分片测试类名")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args(argv)

    paths: list[str] = []
    if args.base and args.head:
        try:
            paths = changed_files(ROOT, args.base, args.head)
        except subprocess.CalledProcessError as exc:
            print(f"[high-risk-it] git diff 失败，保守按 L3 全选迁移与 Mapper IT: {exc}", file=sys.stderr)
            args.risk_tier = "L3"

    already = {item.strip().split("#", 1)[0] for item in args.already_scheduled.split(",") if item.strip()}
    selected = select_high_risk_its(
        root=ROOT,
        shard=args.shard,
        risk_tier=args.risk_tier,
        db_contract_required=str(args.db_contract_required).strip().lower() == "true",
        paths=paths,
        already_scheduled=already,
    )
    if args.json:
        print(json.dumps(selected, ensure_ascii=False, sort_keys=True))
    else:
        for module, classes in selected.items():
            print(f"{module}\t{','.join(classes)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
