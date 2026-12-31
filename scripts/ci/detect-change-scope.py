#!/usr/bin/env python3
# 用途：分类变更文件并输出本地与 CI 门禁的执行范围。
# 用法：在仓库根目录执行 python3 scripts/ci/detect-change-scope.py；参数与前置环境见下方说明及所属 README。
"""分类变更范围，供本地与 GitHub Actions 路由使用。
PR 直接比较 base 与 head 两棵源码树；无法获得可信 PR 差异的事件回退到完整范围，
避免路由失败时静默跳过必要门禁。"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
from pathlib import Path
from pathlib import PurePosixPath


ROOT = Path(__file__).resolve().parents[2]
SCOPE_NAMES = (
    "java",
    "sql",
    "database",
    "scripts",
    "docs",
    "config",
    "api",
    "sdk",
    "ci",
    "tests",
    "docker",
    "helm",
    "governance",
    "maven",
    "unknown",
)
UNIT_SHARD_NAMES = (
    "unit-a-required",
    "unit-b1-required",
    "unit-b2-workers-required",
    "unit-b2-console-required",
)
ALL_UNIT_SHARDS = frozenset(UNIT_SHARD_NAMES)
CODE_SCOPES = set(SCOPE_NAMES) - {"docs", "unknown"}
PR_WORKER_MAVEN_SETTINGS = ".github/ci-maven-settings.xml"
ROOT_TOOL_CONFIG_FILES = {
    ".gitleaks.toml",
    ".gitleaksignore",
    ".node-version",
    ".nvmrc",
    ".python-version",
    ".squawk.toml",
    ".trivyignore",
    ".trivyignore.yaml",
    "qodana.yaml",
}
GOVERNANCE_CONTRACT_FILES = {
    "docs/governance/baseline-expansion-approvals.json",
    "docs/governance/soft-gates.json",
    "docs/governance/application-governance-contract.yaml",
    "docs/governance/direct-config-key-access-baseline.txt",
    "docs/governance/test-conventions-baseline.txt",
    "docs/governance/ci-gate-coverage-matrix.json",
}
L3_HIGH_RISK_PATH_TOKENS = (
    "/scheduler/",
    "/lease/",
    "/state/",
    "/statemachine/",
    "/retry/",
    "/idempot",
)
L3_HIGH_RISK_NAME_TOKENS = (
    "StateMachine",
    "Lease",
    "Retry",
    "Idempot",
    "Scheduler",
)
L2_CONTRACT_PATH_TOKENS = (
    "/mapper/",
    "/dto/",
    "/param/",
    "/query/",
    "/view/",
)
L2_CONTRACT_NAME_SUFFIXES = (
    "Mapper.java",
    "Dto.java",
    "DTO.java",
    "Param.java",
    "Query.java",
    "View.java",
    "Request.java",
    "Response.java",
)


def under(path: str, prefix: str) -> bool:
    return path == prefix or path.startswith(f"{prefix}/")


def is_markdown(path: str) -> bool:
    return path.endswith((".md", ".mdx", ".rst"))


def is_config(path: str) -> bool:
    if path.startswith(".github/") or under(path, "docs"):
        return False
    name = PurePosixPath(path).name
    if path in ROOT_TOOL_CONFIG_FILES:
        return True
    if name.startswith(".env") or name in {"Makefile", ".editorconfig"}:
        return True
    if name.startswith(("docker-compose", "docker-bake")):
        return True
    if under(path, "helm") or under(path, "deploy"):
        return True
    if "/src/main/resources/" in f"/{path}" and name.endswith(
        (".yml", ".yaml", ".properties", ".toml")
    ):
        return True
    return False


def classify_path(path: str) -> set[str]:
    """返回一个仓库相对路径所影响的全部检查范围。"""
    scopes: set[str] = set()
    normalized = path.removeprefix("./")
    name = PurePosixPath(normalized).name

    if is_markdown(normalized) or under(normalized, "docs") or under(normalized, ".agents"):
        scopes.add("docs")

    if normalized.startswith((".github/workflows/", ".github/actions/")) or under(
        normalized, "scripts/ci"
    ) or normalized in GOVERNANCE_CONTRACT_FILES | {
        PR_WORKER_MAVEN_SETTINGS,
        "docs/governance/java-contract-governance.json",
        "docs/governance/java-contract-governance-baseline.json",
    }:
        scopes.add("ci")

    if normalized in {
        "scripts/ci/run-java-governance-tests.sh",
        "scripts/ci/check-java-governance-test-coverage.py",
    } or under(normalized, ".github/actions/setup-build-env"):
        scopes.add("governance")

    if normalized.endswith(".java"):
        scopes.add("java")
    if under(normalized, "config/quality") and normalized.endswith(".xml"):
        scopes.update({"java", "config", "ci"})
    if normalized == "pom.xml" or normalized.endswith("/pom.xml") or under(
        normalized, ".mvn"
    ) or normalized.startswith("mvnw"):
        scopes.update({"java", "maven"})

    if normalized.endswith(".sql") or under(normalized, "db") or under(
        normalized, "scripts/db"
    ) or "/src/main/resources/mapper/" in f"/{normalized}":
        scopes.update({"sql", "database"})

    if under(normalized, "scripts") or under(normalized, "load-tests") or under(
        normalized, ".githooks"
    ) or name == "Makefile" or normalized.endswith((".sh", ".bash", ".zsh", ".ps1")) or "/scripts/" in f"/{normalized}":
        scopes.add("scripts")

    if under(normalized, "sdk") or under(normalized, "docs/api/sdk-contract-fixtures"):
        scopes.add("sdk")
    if normalized in {
        ".github/workflows/sdk-contract-parity.yml",
        "scripts/ci/capture-sdk-test.sh",
        "scripts/ci/report-sdk-test-summary.py",
        "docs/api/sdk-shared-constants.yaml",
        "docs/api/orchestrator-internal.openapi.yaml",
        "docs/sdk/byo-conformance-contract.md",
    }:
        scopes.add("sdk")
    if under(normalized, "batch-common/src/main/java/io/github/pinpols/batch/common/enums"):
        scopes.add("sdk")
    if under(normalized, "batch-common/src/main/java/io/github/pinpols/batch/common/security"):
        scopes.add("sdk")

    if "/src/test/" in f"/{normalized}/" or under(normalized, "tests") or under(
        normalized, "batch-e2e-tests"
    ):
        scopes.add("tests")
    if under(normalized, "test-data"):
        scopes.add("tests")

    if normalized.startswith(("Dockerfile", "docker/")) or name.startswith(
        ("Dockerfile", "docker-compose", "docker-bake")
    ):
        scopes.add("docker")
    if under(normalized, "helm"):
        scopes.add("helm")

    if normalized.startswith("docs/api/") and normalized.endswith(
        (".yaml", ".yml", ".json")
    ):
        scopes.add("api")
    if normalized.endswith("openapi.yaml") or normalized.endswith("openapi.yml"):
        scopes.add("api")
    if under(normalized, "scripts/codegen") or name.endswith("Controller.java"):
        scopes.add("api")
    if (
        under(normalized, "batch-console-api/src/main/java")
        and normalized.endswith(".java")
        and ("/contract/request/" in f"/{normalized}" or "/contract/response/" in f"/{normalized}")
    ):
        scopes.add("api")

    if is_config(normalized):
        scopes.add("config")

    if not scopes:
        scopes.add("unknown")
    return scopes


def required_unit_shards(path: str) -> set[str]:
    """保守确定一个路径所影响的单元测试分片。"""
    normalized = path.removeprefix("./")
    if normalized == PR_WORKER_MAVEN_SETTINGS:
        return {"unit-b2-workers-required"}
    # E2E 源码由 static-java-quality 的全 reactor test-compile 保证可编译，并在 main / nightly
    # 的 E2E 分片中执行；PR 单元分片不重复启动。
    if under(normalized, "batch-e2e-tests/src"):
        return set()
    if (
        under(normalized, "db/migration")
        or (normalized.endswith(".sql") and (under(normalized, "db") or under(normalized, "scripts/db")))
        or under(normalized, "scripts/db/business")
        or under(normalized, "scripts/db/test-seed")
        or normalized in {
            "scripts/ci/run-pr-coverage-integration.sh",
            "scripts/ci/check-diff-coverage.py",
            "scripts/ci/check-shard-test-execution.py",
            "scripts/ci/shard-critical-tests.json",
            "scripts/ci/shard-test-exemptions.json",
        }
        or normalized == "pom.xml"
        or normalized.endswith("/pom.xml")
        or under(normalized, ".mvn")
        or normalized.startswith("mvnw")
        or under(normalized, "batch-common/src")
        or under(normalized, "batch-test-support/src")
    ):
        return set(ALL_UNIT_SHARDS)

    if under(normalized, "batch-orchestrator/src") or under(normalized, "sdk/java"):
        return {"unit-a-required"}
    if under(normalized, "batch-worker/core/src"):
        return {
            "unit-a-required",
            "unit-b1-required",
            "unit-b2-workers-required",
        }
    if any(
        under(normalized, prefix)
        for prefix in (
            "batch-trigger/src",
            "batch-worker/process/src",
            "batch-worker/dispatch/src",
        )
    ):
        return {"unit-b1-required"}
    if any(
        under(normalized, prefix)
        for prefix in (
            "batch-worker/import/src",
            "batch-worker/export/src",
            "batch-worker/atomic/src",
        )
    ):
        return {"unit-b2-workers-required"}
    if (
        under(normalized, "batch-console-api/src")
        or normalized == "docs/api/console-api.openapi.yaml"
        or under(normalized, "test-data/tenant-config-packages")
    ):
        return {"unit-b2-console-required"}

    # 新增 reactor 模块在显式登记前保守全跑，避免范围路由漏掉测试。
    if normalized.startswith("batch-") and "/src/" in normalized:
        return set(ALL_UNIT_SHARDS)
    return set()


def is_workflow_path(path: str) -> bool:
    return under(path.removeprefix("./"), ".github/workflows")


def is_java_main_path(path: str) -> bool:
    """判断路径是否可能影响 Java 生产代码、质量规则或构建输入（纯 *Test.java 与 E2E 测试不计入）。"""
    normalized = path.removeprefix("./")
    if under(normalized, "config/quality") and normalized.endswith(".xml"):
        return True
    if (
        normalized == "pom.xml"
        or normalized.endswith("/pom.xml")
        or under(normalized, ".mvn")
        or normalized.startswith("mvnw")
    ):
        return True
    if normalized.endswith(".java"):
        if "/src/test/" in f"/{normalized}/" or under(normalized, "batch-e2e-tests"):
            return False
        return True
    return False


def is_l3_high_risk_path(path: str) -> bool:
    """判断路径是否属于 L3 核心高风险变更（公共层、迁移、Mapper XML、核心状态机/调度/租约/重试/幂等、OpenAPI/SDK 公共契约、POM）。"""
    normalized = path.removeprefix("./")
    name = PurePosixPath(normalized).name
    if (
        under(normalized, "batch-common/src")
        or under(normalized, "batch-test-support/src")
        or under(normalized, "db/migration")
        or (normalized.endswith(".sql") and (under(normalized, "db") or under(normalized, "scripts/db")))
        or "/src/main/resources/mapper/" in f"/{normalized}"
        or normalized == "pom.xml"
        or normalized.endswith("/pom.xml")
        or under(normalized, ".mvn")
        or normalized.startswith("mvnw")
        or normalized.endswith(("openapi.yaml", "openapi.yml"))
        or normalized == "docs/api/sdk-shared-constants.yaml"
    ):
        return True
    if normalized.endswith(".java") and "/src/main/" in f"/{normalized}":
        lowered = f"/{normalized.lower()}"
        if any(token in lowered for token in L3_HIGH_RISK_PATH_TOKENS):
            return True
        if any(token in name for token in L3_HIGH_RISK_NAME_TOKENS):
            return True
    return False


def is_worker_datasource_path(path: str) -> bool:
    """判断路径是否涉及 Worker 数据源装配配置。"""
    normalized = path.removeprefix("./")
    name = PurePosixPath(normalized).name
    if not normalized.endswith(".java") or "/src/main/" not in f"/{normalized}":
        return False
    if normalized == "batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/config/WorkerDataSourceSupport.java":
        return True
    return under(normalized, "batch-worker") and "DataSource" in name


def is_atomic_recovery_e2e_path(path: str) -> bool:
    """判断路径是否涉及 Atomic 数据源、生产守卫或 SQL/存储过程执行器，需在 PR 阶段前移恢复 E2E。"""
    normalized = path.removeprefix("./")
    name = PurePosixPath(normalized).name
    if normalized == "batch-worker/core/src/main/java/io/github/pinpols/batch/worker/core/config/WorkerDataSourceSupport.java":
        return True
    if not (under(normalized, "batch-worker/atomic/src/main/java") and normalized.endswith(".java")):
        return False
    lowered = f"/{normalized.lower()}"
    return (
        "/config/" in lowered
        or "/sql/" in lowered
        or "/storedproc/" in lowered
        or name == "AtomicExecutorProductionGuard.java"
    )


def is_l2_medium_risk_path(path: str) -> bool:
    """判断路径是否属于 L2 契约/配置/数据访问变更（Mapper/SQL/DTO/配置/API/CI 脚本/Worker 数据源与执行器守卫）。"""
    normalized = path.removeprefix("./")
    name = PurePosixPath(normalized).name
    if (
        normalized.endswith(".sql")
        or under(normalized, "db")
        or under(normalized, "scripts/db")
        or under(normalized, "batch-worker/core/src")
        or is_worker_datasource_path(normalized)
        or is_atomic_recovery_e2e_path(normalized)
        or name.endswith(L2_CONTRACT_NAME_SUFFIXES)
        or any(token in f"/{normalized.lower()}" for token in L2_CONTRACT_PATH_TOKENS)
    ):
        return True
    return False


def classify_risk_tier(
    paths: list[str],
    scopes: set[str],
    docs_only: bool,
    workflow_only: bool,
) -> tuple[str, bool, bool]:
    """计算 PR 风险等级（L0/L1/L2/L3）、是否禁止 TIA 裁剪与是否强制数据库契约检查。"""
    if docs_only or workflow_only:
        return ("L0", False, False)
    db_contract_required = bool(scopes & {"database", "sql"}) or any(
        "/src/main/resources/mapper/" in f"/{p.removeprefix('./')}" or p.endswith("Mapper.java")
        for p in paths
    )
    if "unknown" in scopes or any(is_l3_high_risk_path(p) for p in paths):
        return ("L3", True, db_contract_required or "unknown" in scopes)
    if (
        db_contract_required
        or bool(scopes & {"api", "config", "docker", "helm", "governance"})
        or any(is_l2_medium_risk_path(p) for p in paths)
    ):
        return ("L2", True, db_contract_required)
    return ("L1", False, False)


def classify_paths(paths: list[str]) -> dict[str, object]:
    scopes: set[str] = set()
    unit_shards: set[str] = set()
    java_main = False
    for path in paths:
        scopes.update(classify_path(path))
        unit_shards.update(required_unit_shards(path))
        if is_java_main_path(path):
            java_main = True
    code_changed = bool(scopes & CODE_SCOPES)
    if "unknown" in scopes:
        unit_shards.update(ALL_UNIT_SHARDS)
        java_main = True
    docs_only = bool(paths) and not code_changed and "unknown" not in scopes
    workflow_only = bool(paths) and all(is_workflow_path(path) for path in paths)
    risk_tier, disable_tia_pruning, db_contract_required = classify_risk_tier(
        paths, scopes, docs_only, workflow_only
    )
    atomic_recovery_e2e_required = (
        not docs_only
        and not workflow_only
        and ("unknown" in scopes or any(is_atomic_recovery_e2e_path(path) for path in paths))
    )
    return {
        "changed_files": len(paths),
        "scopes": sorted(scopes),
        "docs-only": docs_only,
        # 仅当全部改动都落在 workflow 定义文件时才收窄，任何混合或未知路径都回退重检查。
        "workflow-only": workflow_only,
        # 仅生产 Java / 质量规则 / Maven 构建输入（或未知路径）变更时为 true；纯测试 Java 改动为 false。
        "java-main": java_main,
        # 仅当 CI 治理脚本/共享 Action/契约文件变更（非纯 workflow 定义）时为 true。
        "ci-policy": ("ci" in scopes and not workflow_only) or "unknown" in scopes,
        "risk-tier": risk_tier,
        "disable-tia-pruning": disable_tia_pruning,
        "db-contract-required": db_contract_required,
        "atomic-recovery-e2e-required": atomic_recovery_e2e_required,
        "unit-required": bool(unit_shards),
        **{shard: shard in unit_shards for shard in UNIT_SHARD_NAMES},
        **{scope: scope in scopes for scope in SCOPE_NAMES},
    }


def full_result() -> dict[str, object]:
    return {
        "changed_files": 0,
        "scopes": ["full"],
        "docs-only": False,
        "workflow-only": False,
        "java-main": True,
        "ci-policy": True,
        "risk-tier": "L3",
        "disable-tia-pruning": True,
        "db-contract-required": True,
        "atomic-recovery-e2e-required": True,
        "unit-required": True,
        **{shard: True for shard in UNIT_SHARD_NAMES},
        **{scope: scope != "unknown" for scope in SCOPE_NAMES},
        "unknown": False,
    }


def changed_paths(base: str, head: str) -> list[str]:
    result = subprocess.run(
        ["git", "diff", "--no-renames", "--name-only", "-z", base, head, "--"],
        cwd=ROOT,
        check=True,
        capture_output=True,
    )
    return [item.decode("utf-8") for item in result.stdout.split(b"\0") if item]


def staged_paths() -> list[str]:
    result = subprocess.run(
        ["git", "diff", "--cached", "--no-renames", "--name-only", "-z", "--"],
        cwd=ROOT,
        check=True,
        capture_output=True,
    )
    return [item.decode("utf-8") for item in result.stdout.split(b"\0") if item]


def write_outputs(result: dict[str, object], output_path: str | None) -> None:
    if not output_path:
        return
    lines = [f"{key}={str(value).lower() if isinstance(value, bool) else value}" for key, value in result.items() if key != "scopes"]
    lines.append(f"scopes={','.join(result['scopes'])}")
    with open(output_path, "a", encoding="utf-8") as output:
        output.write("\n".join(lines) + "\n")


def write_summary(result: dict[str, object], summary_path: str | None, mode: str) -> None:
    if not summary_path:
        return
    scopes = ", ".join(result["scopes"])
    lines = [
        "### Change scope",
        f"- mode: `{mode}`",
        f"- changed files: `{result['changed_files']}`",
        f"- scopes: `{scopes}`",
        f"- risk-tier: `{result['risk-tier']}`",
        f"- disable-tia-pruning: `{str(result['disable-tia-pruning']).lower()}`",
        f"- db-contract-required: `{str(result['db-contract-required']).lower()}`",
        f"- docs-only: `{str(result['docs-only']).lower()}`",
        f"- workflow-only: `{str(result['workflow-only']).lower()}`",
    ]
    with open(summary_path, "a", encoding="utf-8") as summary:
        summary.write("\n".join(lines) + "\n")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default=os.environ.get("CHANGE_SCOPE_BASE", "origin/main"))
    parser.add_argument("--head", default=os.environ.get("CHANGE_SCOPE_HEAD", "HEAD"))
    parser.add_argument("--staged", action="store_true", help="Classify paths staged for the next commit")
    parser.add_argument(
        "--event-name",
        default=os.environ.get("GITHUB_EVENT_NAME", "pull_request"),
    )
    parser.add_argument("--github-output", help="Append outputs for GitHub Actions")
    parser.add_argument("--summary", help="Append a short report to GITHUB_STEP_SUMMARY")
    parser.add_argument("--json", action="store_true", help="Print machine-readable JSON")
    args = parser.parse_args()

    if args.staged:
        try:
            paths = staged_paths()
        except subprocess.CalledProcessError as exc:
            detail = exc.stderr.decode("utf-8", errors="replace").strip() if exc.stderr else ""
            message = f"unable to compute staged change scope: git diff exited {exc.returncode}"
            if detail:
                message += f": {detail}"
            print(message, file=sys.stderr)
            return 2
        result = classify_paths(paths)
        mode = "staged-index"
    elif args.event_name != "pull_request":
        result = full_result()
        mode = f"full-fallback:{args.event_name}"
    else:
        if not args.base or not args.head:
            print("change scope requires both --base and --head for pull_request", file=sys.stderr)
            return 2
        try:
            paths = changed_paths(args.base, args.head)
        except subprocess.CalledProcessError as exc:
            detail = exc.stderr.decode("utf-8", errors="replace").strip() if exc.stderr else ""
            message = f"unable to compute change scope: git diff exited {exc.returncode}"
            if detail:
                message += f": {detail}"
            print(message, file=sys.stderr)
            return 2
        result = classify_paths(paths)
        mode = f"tree-diff:{args.base}..{args.head}"

    write_outputs(result, args.github_output)
    write_summary(result, args.summary, mode)
    if args.json:
        print(json.dumps(result, ensure_ascii=False, sort_keys=True))
    else:
        print(f"change scope: mode={mode}")
        print(f"changed files: {result['changed_files']}")
        print(f"scopes: {', '.join(result['scopes'])}")
        print(f"docs-only: {str(result['docs-only']).lower()}")
        print(f"workflow-only: {str(result['workflow-only']).lower()}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
