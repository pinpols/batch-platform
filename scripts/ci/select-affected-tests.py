#!/usr/bin/env python3
# 用途：Test Impact Analysis (TIA) — 支持接口/父类展开、字节码倒排索引融合与 PR 分片安全类粒度选测（fail-closed）。
# 用法：在仓库根目录执行 python3 scripts/ci/select-affected-tests.py [--mode legacy|pr-shard ...]；参数见 --help 与所属 README。
"""
Test Impact Analysis (TIA) — 测试类粒度按需选测引擎。

能力：
  1. 静态源码依赖闭包（最多 5 跳）：精确 import、通配 import、同 package 引用；
  2. 接口/父类自动展开（implements / extends）：修改实现类（如 DefaultXxxService）时
     自动将父接口/父类纳入受影响集合，消除 Spring DI 面向接口注入漏选盲区；
  3. 字节码倒排索引融合（--coverage-index）：叠加 Full CI 产出的 class → tests 映射；
  4. PR 分片安全规划模式（--mode pr-shard）：
     - 非 PR 事件、非纯 Java/文档改动、共享核心模块、删除/重命名 Java 文件、
       Spring 全局装配注解（@Configuration/@Aspect 等）、选中为空或占比过高时
       一律 fail-closed 回退全模块；
     - 满足安全条件时仅运行受影响测试类 + 分片关键测试清单（shard-critical-tests.json）。
"""
from __future__ import annotations

import argparse
import fnmatch
import json
import os
import re
import runpy
import subprocess
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
PACKAGE_RE = re.compile(r"^\s*package\s+([\w.]+)\s*;", re.MULTILINE)
IMPORT_RE = re.compile(r"^\s*import\s+(?:static\s+)?([\w.]+(?:\.\*)?)\s*;", re.MULTILINE)
TYPE_DECL_RE = re.compile(
    r"\b(?:class|interface|record|enum)\s+\w+(?:<[^>{]*>)?(?:\([^)]*\))?"
    r"(?:\s+extends\s+([^{;]+?))?"
    r"(?:\s+implements\s+([^{;]+?))?"
    r"(?:\s+permits\s+[^{;]+?)?\s*\{",
    re.DOTALL,
)
SPRING_GLOBAL_WIRING_RE = re.compile(
    r"@(?:Configuration|ConfigurationProperties|EnableAutoConfiguration|ComponentScan|Aspect|Import)\b"
)

TEST_GLOB = "src/test/java"
MAIN_GLOB = "src/main/java"
EXCLUDE_PATHS = (".agents/", "target/", "build/")
MAX_HOPS = 5
DEFAULT_EXCLUDES = (
    "*IntegrationTest",
    "*ArchTest",
    "*ConventionTest",
    "ArchiveDiagnosticCadenceProbeIT",
)
DEFAULT_FULL_FILTER = "!*IntegrationTest,!*ArchTest,!*ConventionTest,!ArchiveDiagnosticCadenceProbeIT"
SHARED_FALLBACK_PREFIXES = (
    "batch-common/",
    "batch-test-support/",
    "batch-worker/core/",
)
HIGH_RISK_JAVA_PATH_TOKENS = (
    "/scheduler/",
    "/lease/",
    "/state/",
    "/statemachine/",
    "/retry/",
    "/idempot",
    "/mapper/",
)
HIGH_RISK_JAVA_NAME_TOKENS = (
    "Mapper.java",
    "StateMachine",
    "Lease",
    "Retry",
    "Idempot",
    "Scheduler",
)
JAVA_SCAN = runpy.run_path(str(Path(__file__).with_name("check-test-conventions.py")))


def log(msg: str) -> None:
    print(msg, file=sys.stderr)


def run(cmd: list[str]) -> str:
    return subprocess.check_output(cmd, cwd=REPO_ROOT, text=True)


def changed_all_files(base: str, head: str) -> list[str]:
    out = run(["git", "diff", "--no-renames", "--name-only", f"{base}...{head}"])
    return [line.strip() for line in out.splitlines() if line.strip()]


def deleted_or_renamed_java_files(base: str, head: str) -> list[str]:
    out = run(["git", "diff", "--name-only", "--diff-filter=DR", f"{base}...{head}"])
    return [line.strip() for line in out.splitlines() if line.strip().endswith(".java")]


def changed_java_files(base: str, head: str) -> list[Path]:
    out = run(["git", "diff", "--name-only", f"{base}..{head}"])
    files = []
    for line in out.splitlines():
        if not line.endswith(".java"):
            continue
        if any(seg in line for seg in EXCLUDE_PATHS):
            continue
        p = REPO_ROOT / line
        if p.exists():
            files.append(p)
    return files


def read_text(java_file: Path) -> str:
    try:
        return java_file.read_text(encoding="utf-8", errors="ignore")
    except OSError:
        return ""


def fqn_of(java_file: Path) -> str | None:
    m = PACKAGE_RE.search(read_text(java_file))
    if not m:
        return None
    return f"{m.group(1)}.{java_file.stem}"


def package_of(java_file: Path) -> str | None:
    m = PACKAGE_RE.search(read_text(java_file))
    return m.group(1) if m else None


def imports_of(java_file: Path) -> set[str]:
    return set(IMPORT_RE.findall(read_text(java_file)))


def is_test_file(java_file: Path) -> bool:
    rel = java_file.relative_to(REPO_ROOT).as_posix()
    return TEST_GLOB in rel and (
        java_file.stem.endswith("Test")
        or java_file.stem.endswith("IT")
        or java_file.stem.endswith("Tests")
    )


def is_doc_only_path(path: str) -> bool:
    normalized = path.removeprefix("./")
    return (
        normalized.endswith((".md", ".mdx", ".rst"))
        or normalized.startswith(("docs/", ".agents/", "changelog.d/"))
        or normalized in {"LICENSE", "NOTICE"}
    )


def test_class_names(java_file: Path) -> set[str]:
    """按源码顶层类名选测，避免 package-private 测试类名与文件名不同。"""
    masked = JAVA_SCAN["mask_java"](read_text(java_file))
    nodes = JAVA_SCAN["class_nodes"](masked)
    names = {
        node.name
        for node in nodes
        if node.parent is None and node.name.endswith(("Test", "Tests", "IT"))
    }
    return names or {java_file.stem}


def worktree_java_files() -> list[Path]:
    """枚举 Git 跟踪及未忽略的未跟踪源码，排除工作区已删除文件。"""
    result = subprocess.run(
        ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z", "--", "*.java"],
        cwd=REPO_ROOT,
        capture_output=True,
        check=True,
    )
    files = {REPO_ROOT / os.fsdecode(path) for path in result.stdout.split(b"\0") if path}
    return sorted(path for path in files if path.is_file())


def all_main_files() -> list[Path]:
    out: list[Path] = []
    for java in worktree_java_files():
        rel = java.relative_to(REPO_ROOT).as_posix()
        if MAIN_GLOB in rel and not any(seg in rel for seg in EXCLUDE_PATHS):
            out.append(java)
    return out


def all_test_files() -> list[Path]:
    out: list[Path] = []
    for java in worktree_java_files():
        rel = java.relative_to(REPO_ROOT).as_posix()
        if any(seg in rel for seg in EXCLUDE_PATHS):
            continue
        if TEST_GLOB not in rel:
            continue
        if not (
            java.stem.endswith("Test")
            or java.stem.endswith("IT")
            or java.stem.endswith("Tests")
        ):
            continue
        out.append(java)
    return out


def _strip_generics(type_list: str) -> str:
    depth = 0
    chars: list[str] = []
    for ch in type_list:
        if ch == "<":
            depth += 1
        elif ch == ">":
            depth = max(0, depth - 1)
        elif depth == 0:
            chars.append(ch)
    return "".join(chars)


def supertypes_of(java_file: Path, main_index: dict[str, Path]) -> set[str]:
    """解析类/接口声明中的 extends/implements，将父接口与父类解析为仓内 FQN，消除 Spring DI 盲区。"""
    text = read_text(java_file)
    masked = JAVA_SCAN["mask_java"](text)
    pkg = package_of(java_file)
    imports = imports_of(java_file)

    raw_names: set[str] = set()
    for match in TYPE_DECL_RE.finditer(masked):
        for group in (match.group(1), match.group(2)):
            if not group:
                continue
            cleaned = _strip_generics(group)
            for token in cleaned.split(","):
                token = token.strip()
                if token:
                    raw_names.add(token)

    resolved: set[str] = set()
    for name in raw_names:
        if "." in name:
            if name in main_index:
                resolved.add(name)
            continue
        matched = False
        for imp in imports:
            if imp.endswith(f".{name}") and imp in main_index:
                resolved.add(imp)
                matched = True
            elif imp.endswith(".*"):
                candidate = f"{imp[:-2]}.{name}"
                if candidate in main_index:
                    resolved.add(candidate)
                    matched = True
        if not matched and pkg:
            candidate = f"{pkg}.{name}"
            if candidate in main_index:
                resolved.add(candidate)
    return resolved


def references_any(
    java_file: Path,
    imports: set[str],
    target_fqns: set[str],
) -> bool:
    if not target_fqns:
        return False
    for imp in imports:
        if imp.endswith(".*"):
            pkg = imp[:-2]
            if any(fqn.rsplit(".", 1)[0] == pkg for fqn in target_fqns):
                return True
        elif imp in target_fqns:
            return True

    pkg = package_of(java_file)
    if pkg:
        same_pkg_simples = [
            fqn.rsplit(".", 1)[-1]
            for fqn in target_fqns
            if fqn.rsplit(".", 1)[0] == pkg
        ]
        if same_pkg_simples:
            text = read_text(java_file)
            for simple in same_pkg_simples:
                if re.search(rf"\b{re.escape(simple)}\b", text):
                    return True
    return False


def load_coverage_index(index_path: Path | None) -> dict[str, list[str]]:
    if not index_path or not index_path.is_file():
        return {}
    try:
        data = json.loads(index_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        log(f"[tia] ignore unreadable coverage index {index_path}: {exc}")
        return {}
    mapping = data.get("classToTests", {}) if isinstance(data, dict) else {}
    if not isinstance(mapping, dict):
        return {}
    return {
        str(k): [str(t) for t in v]
        for k, v in mapping.items()
        if isinstance(v, list)
    }


def compute_impacted_and_selected(
    changed: list[Path],
    coverage_index: dict[str, list[str]] | None = None,
) -> tuple[set[str], set[str], list[Path]]:
    changed_main_fqns: set[str] = set()
    directly_changed_tests: set[str] = set()
    for f in changed:
        fqn = fqn_of(f)
        if not fqn:
            continue
        if is_test_file(f):
            directly_changed_tests.update(test_class_names(f))
        else:
            changed_main_fqns.add(fqn)

    main_files = all_main_files()
    main_index: dict[str, Path] = {}
    for jf in main_files:
        fqn = fqn_of(jf)
        if fqn:
            main_index[fqn] = jf

    impacted: set[str] = set(changed_main_fqns)
    # 沿继承/实现链向上递归展开父接口与父类，覆盖多层继承下的 Spring DI 面向接口注入
    super_frontier: set[str] = set(changed_main_fqns)
    for _ in range(MAX_HOPS):
        if not super_frontier:
            break
        next_supers: set[str] = set()
        for fqn in super_frontier:
            jf = main_index.get(fqn)
            if jf:
                next_supers.update(supertypes_of(jf, main_index) - impacted)
        if not next_supers:
            break
        impacted |= next_supers
        super_frontier = next_supers

    frontier: set[str] = set(impacted)
    for hop in range(1, MAX_HOPS + 1):
        if not frontier:
            break
        next_frontier: set[str] = set()
        for fqn, jf in main_index.items():
            if fqn in impacted:
                continue
            if references_any(jf, imports_of(jf), frontier):
                next_frontier.add(fqn)
                next_frontier.update(supertypes_of(jf, main_index) - impacted)
        new_count = len(next_frontier - impacted)
        log(f"[tia] hop {hop}: +{new_count} impacted main FQNs")
        impacted |= next_frontier
        frontier = next_frontier
        if not new_count:
            break

    test_files = all_test_files()
    existing_test_names: set[str] = set()
    selected: set[str] = set(directly_changed_tests)
    for tf in test_files:
        names = test_class_names(tf)
        existing_test_names.update(names)
        if references_any(tf, imports_of(tf), impacted):
            selected.update(names)

    # 融合字节码/覆盖率倒排索引（仅保留当前工作树中仍存在的测试类）
    if coverage_index:
        from_index: set[str] = set()
        for fqn in impacted:
            for test_name in coverage_index.get(fqn, ()):
                if test_name in existing_test_names:
                    from_index.add(test_name)
        if from_index:
            log(f"[tia] coverage index added {len(from_index - selected)} additional tests")
            selected.update(from_index)

    return impacted, selected, test_files


def _is_unit_test_name(name: str) -> bool:
    return not any(fnmatch.fnmatchcase(name, pattern) for pattern in DEFAULT_EXCLUDES)


def _belongs_to_modules(test_file: Path, modules: list[str]) -> bool:
    rel = test_file.relative_to(REPO_ROOT).as_posix()
    return any(rel.startswith(f"{m}/") for m in modules)


def load_shard_critical_simple_names(critical_file: Path | None, shard: str) -> set[str]:
    if not critical_file or not critical_file.is_file() or not shard:
        return set()
    try:
        data = json.loads(critical_file.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return set()
    entries = data.get(shard, []) if isinstance(data, dict) else []
    names: set[str] = set()
    for entry in entries:
        fqn = entry.get("class", "") if isinstance(entry, dict) else ""
        if fqn:
            names.add(fqn.rsplit(".", 1)[-1])
    return names


def plan_pr_shard(
    *,
    event_name: str,
    base: str,
    head: str,
    shard: str,
    modules: list[str],
    critical_file: Path | None,
    coverage_index: dict[str, list[str]],
    max_ratio: float = 0.5,
    risk_tier: str = "",
    disable_tia_pruning: bool = False,
) -> dict[str, object]:
    """为 PR 单测分片做安全类粒度选测；任一不安全条件一律 fail-closed 回退 full。"""
    def fallback(reason: str) -> dict[str, object]:
        return {
            "tia_mode": "full",
            "tia_reason": reason,
            "tia_selected_count": 0,
            "tia_total_count": 0,
            "mvn_test_filter": DEFAULT_FULL_FILTER,
        }

    if disable_tia_pruning or risk_tier.upper() in {"L2", "L3"}:
        return fallback(f"risk-tier escalation ({risk_tier or 'disable-tia-pruning'})")

    if event_name != "pull_request" or not base or not head:
        return fallback(f"non-PR event ({event_name or 'unknown'})")

    try:
        all_changed = changed_all_files(base, head)
        deleted_java = deleted_or_renamed_java_files(base, head)
    except subprocess.CalledProcessError as exc:
        return fallback(f"git diff failed ({exc.returncode})")

    if not all_changed:
        return fallback("empty git diff")

    if deleted_java:
        return fallback(f"deleted/renamed Java files ({len(deleted_java)})")

    non_java_code = [
        p for p in all_changed if not p.endswith(".java") and not is_doc_only_path(p)
    ]
    if non_java_code:
        return fallback(f"non-Java code/config changed ({non_java_code[0]})")

    java_paths = [p for p in all_changed if p.endswith(".java")]
    if not java_paths:
        return fallback("no Java files changed")

    for p in java_paths:
        if any(p.startswith(prefix) for prefix in SHARED_FALLBACK_PREFIXES):
            return fallback(f"shared core module changed ({p})")
        if "/src/main/" in f"/{p}":
            lowered = f"/{p.lower()}"
            name = Path(p).name
            if any(tok in lowered for tok in HIGH_RISK_JAVA_PATH_TOKENS) or any(
                tok in name for tok in HIGH_RISK_JAVA_NAME_TOKENS
            ):
                return fallback(f"high-risk core/mapper Java changed ({p})")

    changed_files: list[Path] = []
    for p in java_paths:
        full = REPO_ROOT / p
        if not full.is_file():
            return fallback(f"missing changed Java file ({p})")
        changed_files.append(full)
        if not is_test_file(full):
            masked = JAVA_SCAN["mask_java"](read_text(full))
            if SPRING_GLOBAL_WIRING_RE.search(masked):
                return fallback(f"Spring global wiring annotation changed ({p})")

    _, selected_all, all_tests = compute_impacted_and_selected(
        changed_files, coverage_index=coverage_index
    )

    shard_unit_names: set[str] = set()
    for tf in all_tests:
        if not _belongs_to_modules(tf, modules):
            continue
        for name in test_class_names(tf):
            if _is_unit_test_name(name):
                shard_unit_names.add(name)

    if not shard_unit_names:
        return fallback("no unit test classes indexed in shard modules")

    shard_selected = {name for name in selected_all if name in shard_unit_names}
    if not shard_selected:
        return fallback("TIA selected 0 unit tests in shard modules")

    critical_names = load_shard_critical_simple_names(critical_file, shard)
    final_selected = sorted(shard_selected | (critical_names & shard_unit_names))

    ratio = len(final_selected) / len(shard_unit_names)
    if ratio > max_ratio:
        return fallback(
            f"selected ratio {len(final_selected)}/{len(shard_unit_names)} ({ratio:.0%}) exceeds {max_ratio:.0%}"
        )

    return {
        "tia_mode": "tia",
        "tia_reason": (
            f"class-level TIA selected {len(final_selected)}/{len(shard_unit_names)} "
            f"unit tests (incl. {len(critical_names & shard_unit_names)} critical)"
        ),
        "tia_selected_count": len(final_selected),
        "tia_total_count": len(shard_unit_names),
        "mvn_test_filter": ",".join(final_selected),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Test Impact Analysis (TIA) — 类粒度选测")
    parser.add_argument("--mode", choices=("legacy", "pr-shard"), default="legacy")
    parser.add_argument("--base", default=os.environ.get("TIA_BASE", "origin/main"))
    parser.add_argument("--head", default=os.environ.get("TIA_HEAD", "HEAD"))
    parser.add_argument("--event-name", default=os.environ.get("GITHUB_EVENT_NAME", "pull_request"))
    parser.add_argument("--shard", default="")
    parser.add_argument("--modules", default="")
    parser.add_argument(
        "--critical-file",
        default=str(REPO_ROOT / "scripts/ci/shard-critical-tests.json"),
    )
    parser.add_argument(
        "--coverage-index",
        default=os.environ.get("TIA_COVERAGE_INDEX", ""),
    )
    parser.add_argument("--max-ratio", type=float, default=0.5)
    parser.add_argument("--risk-tier", default=os.environ.get("CHANGE_RISK_TIER", ""))
    parser.add_argument(
        "--disable-tia-pruning",
        default=os.environ.get("DISABLE_TIA_PRUNING", "false"),
    )
    parser.add_argument("--github-output", default="")
    parser.add_argument("--summary", default="")
    args = parser.parse_args(argv)

    coverage_index = load_coverage_index(Path(args.coverage_index) if args.coverage_index else None)

    if args.mode == "pr-shard":
        modules = [m.strip() for m in args.modules.split(",") if m.strip()]
        plan = plan_pr_shard(
            event_name=args.event_name,
            base=args.base,
            head=args.head,
            shard=args.shard,
            modules=modules,
            critical_file=Path(args.critical_file) if args.critical_file else None,
            coverage_index=coverage_index,
            max_ratio=args.max_ratio,
            risk_tier=args.risk_tier,
            disable_tia_pruning=str(args.disable_tia_pruning).strip().lower() == "true",
        )
        log(f"[tia:{args.shard}] mode={plan['tia_mode']} reason={plan['tia_reason']}")
        if args.github_output:
            with open(args.github_output, "a", encoding="utf-8") as fh:
                for key in ("tia_mode", "tia_reason", "tia_selected_count", "tia_total_count", "mvn_test_filter"):
                    fh.write(f"{key}={plan[key]}\n")
        if args.summary:
            with open(args.summary, "a", encoding="utf-8") as fh:
                fh.write(
                    f"### TIA ({args.shard})\n"
                    f"- mode: `{plan['tia_mode']}`\n"
                    f"- reason: {plan['tia_reason']}\n"
                )
        print(json.dumps(plan, ensure_ascii=False, sort_keys=True))
        return 0

    log(f"[tia] base={args.base} head={args.head} root={REPO_ROOT}")
    try:
        changed = changed_java_files(args.base, args.head)
    except subprocess.CalledProcessError as exc:
        log(f"[tia] git diff failed: {exc}")
        return 2

    if not changed:
        log("[tia] no changed .java files (非 java 改动? 见 runbook 盲区)")
        return 0

    impacted, selected, test_files = compute_impacted_and_selected(
        changed, coverage_index=coverage_index
    )
    log(f"[tia] total impacted main FQNs (transitive): {len(impacted)}")
    log(f"[tia] selected tests: {len(selected)} / {len(test_files)}")
    for name in sorted(selected):
        print(name)
    return 0


if __name__ == "__main__":
    sys.exit(main())
