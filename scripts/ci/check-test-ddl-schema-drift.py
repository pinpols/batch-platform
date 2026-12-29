#!/usr/bin/env python3
# 用途：检查集成测试中手写 CREATE TABLE DDL 与变更的 MyBatis Mapper XML 及 Flyway 迁移列是否漂移。
# 用法：在仓库根目录执行 python3 scripts/ci/check-test-ddl-schema-drift.py [--base origin/main] [--full]。
# 扫描域：数据库迁移、MyBatis Mapper XML 与测试手写 DDL 一致性
# 独立规则：检测 PR 新增的 Mapper 列或 Flyway 表列在手写建表集成测试中的缺失漂移
"""检测集成测试手写 CREATE TABLE / ALTER TABLE DDL 与 Mapper XML / Flyway 迁移的列漂移。

专门拦截 PR #1693 暴露的问题：当 Mapper XML 新增写入列或 Flyway 新增表列时，
只手写局部建表语句（未跑完整 Flyway）的 `*IntegrationTest.java` 在 PR 单测阶段不会执行，
合并后才在 Full CI 集成测试阶段因 `column ... does not exist` 失败。
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GATE_CODE = "TEST_DDL_SCHEMA_DRIFT"
GATE_NAME = "测试手写 DDL 与 Schema 漂移"

CREATE_TABLE_RE = re.compile(
    r"create\s+table\s+(?:if\s+not\s+exists\s+)?(?:batch\.)?([a-z_][a-z0-9_]*)\s*\((.*?)\)",
    re.IGNORECASE | re.DOTALL,
)
ALTER_TABLE_BLOCK_RE = re.compile(
    r"alter\s+table\s+(?:if\s+exists\s+)?(?:batch\.)?([a-z_][a-z0-9_]*)\s+([^;\"]+)",
    re.IGNORECASE | re.DOTALL,
)
ADD_COLUMN_RE = re.compile(
    r"add\s+column\s+(?:if\s+not\s+exists\s+)?([a-z_][a-z0-9_]*)\b",
    re.IGNORECASE,
)
MAPPER_REF_RE = re.compile(r'["\'](mapper/[A-Za-z0-9_/-]+\.xml)["\']')
MIGRATION_REF_RE = re.compile(r'["\'](db/migration/[^"\']+\.sql)["\']')

SQL_KEYWORDS = frozenset(
    {
        "constraint",
        "primary",
        "unique",
        "foreign",
        "check",
        "exclude",
        "like",
        "partition",
        "references",
        "default",
        "not",
        "null",
        "table",
        "index",
        "on",
        "using",
        "where",
        "set",
        "coalesce",
        "case",
        "when",
        "then",
        "else",
        "end",
        "and",
        "or",
        "values",
        "select",
        "from",
        "returning",
        "current_timestamp",
    }
)

STMT_ID_BLOCK_RE = re.compile(
    r"<(update|insert)\b[^>]*\bid\s*=\s*['\"]([^'\"]+)['\"][^>]*>(.*?)</\1>",
    re.IGNORECASE | re.DOTALL,
)
UPDATE_TABLE_RE = re.compile(
    r"update\s+(?:batch\.)?([a-z_][a-z0-9_]*)\s+set\b(.*?)(?:\bwhere\b|\breturning\b|$)",
    re.IGNORECASE | re.DOTALL,
)
SET_ASSIGN_RE = re.compile(
    r"(?:^|[,\s>])([a-z_][a-z0-9_]*)\s*=",
    re.IGNORECASE | re.MULTILINE,
)
INSERT_TABLE_COLS_RE = re.compile(
    r"insert\s+into\s+(?:batch\.)?([a-z_][a-z0-9_]*)\s*\(([^)]+)\)",
    re.IGNORECASE | re.DOTALL,
)
XML_TAG_RE = re.compile(r"<[^>]+>")
XML_COMMENT_RE = re.compile(r"<!--.*?-->", re.DOTALL)


def _split_top_level_commas(body: str) -> list[str]:
    """按括号层级零拆分 CREATE TABLE 字段定义。"""
    parts: list[str] = []
    depth = 0
    buf: list[str] = []
    for ch in body:
        if ch == "(":
            depth += 1
            buf.append(ch)
        elif ch == ")":
            depth = max(0, depth - 1)
            buf.append(ch)
        elif ch == "," and depth == 0:
            parts.append("".join(buf))
            buf = []
        else:
            buf.append(ch)
    if buf:
        parts.append("".join(buf))
    return parts


def extract_manual_ddl_columns(text: str, root: Path = ROOT) -> dict[str, set[str]]:
    """从测试源码（含其显式执行的单条迁移脚本）提取手写建表的 batch 表列集合。"""
    combined = text
    for mig in MIGRATION_REF_RE.findall(text):
        for candidate in (
            root / mig,
            root / "batch-common" / "src" / "main" / "resources" / mig,
            root / "db" / "migration" / Path(mig).name,
        ):
            if candidate.is_file():
                combined += "\n" + candidate.read_text(encoding="utf-8", errors="ignore")
                break

    tables: dict[str, set[str]] = {}
    for match in CREATE_TABLE_RE.finditer(combined):
        table = match.group(1).lower()
        body = match.group(2)
        cols = tables.setdefault(table, set())
        for segment in _split_top_level_commas(body):
            cleaned = re.sub(r"--[^\n]*", "", segment).strip()
            if not cleaned:
                continue
            token_match = re.match(r'^"?([a-z_][a-z0-9_]*)"?\s+[a-z]', cleaned, re.IGNORECASE)
            if not token_match:
                continue
            col = token_match.group(1).lower()
            if col not in SQL_KEYWORDS:
                cols.add(col)

    for match in ALTER_TABLE_BLOCK_RE.finditer(combined):
        table = match.group(1).lower()
        clause = match.group(2)
        cols = tables.setdefault(table, set())
        for col in ADD_COLUMN_RE.findall(clause):
            col_lower = col.lower()
            if col_lower not in SQL_KEYWORDS:
                cols.add(col_lower)

    return tables


def extract_mapper_statement_columns(xml_text: str) -> dict[tuple[str, str], set[str]]:
    """按 SQL 语句 ID 提取 MyBatis Mapper XML 中 UPDATE/INSERT 写入的 {(stmt_id, table): {cols}}。"""
    cleaned = XML_COMMENT_RE.sub(" ", xml_text)
    stmt_cols: dict[tuple[str, str], set[str]] = {}

    for kind, stmt_id, block in STMT_ID_BLOCK_RE.findall(cleaned):
        stripped = XML_TAG_RE.sub(" ", block)
        if kind.lower() == "update":
            for upd in UPDATE_TABLE_RE.finditer(stripped):
                table = upd.group(1).lower()
                set_clause = upd.group(2)
                cols = stmt_cols.setdefault((stmt_id, table), set())
                for col in SET_ASSIGN_RE.findall(set_clause):
                    col_lower = col.lower()
                    if col_lower not in SQL_KEYWORDS:
                        cols.add(col_lower)
        else:
            for ins in INSERT_TABLE_COLS_RE.finditer(stripped):
                table = ins.group(1).lower()
                col_list = ins.group(2)
                cols = stmt_cols.setdefault((stmt_id, table), set())
                for raw in col_list.split(","):
                    col = raw.strip().strip('"').lower()
                    if re.fullmatch(r"[a-z_][a-z0-9_]*", col) and col not in SQL_KEYWORDS:
                        cols.add(col)

    return stmt_cols


def extract_mapper_write_columns(xml_text: str) -> dict[str, set[str]]:
    """汇总 MyBatis Mapper XML 中全部 UPDATE/INSERT 语句写入的目标表与列集合。"""
    table_cols: dict[str, set[str]] = {}
    for (_stmt_id, table), cols in extract_mapper_statement_columns(xml_text).items():
        table_cols.setdefault(table, set()).update(cols)
    return table_cols


def extract_mapper_refs(test_text: str) -> set[str]:
    """提取测试源码中加载的 mapper/*.xml 相对路径。"""
    return set(MAPPER_REF_RE.findall(test_text))


def find_mapper_xml_files(root: Path) -> dict[str, Path]:
    """构建 mapper/XxxMapper.xml 到仓库文件的索引。"""
    index: dict[str, Path] = {}
    for xml in root.glob("**/src/main/resources/mapper/**/*.xml"):
        rel_after_resources = xml.as_posix().split("/src/main/resources/", 1)[-1]
        index[rel_after_resources] = xml
    return index


def find_manual_ddl_tests(root: Path) -> list[Path]:
    """查找包含手写 CREATE TABLE 且加载 Mapper XML 的集成测试文件。"""
    tests: list[Path] = []
    for java in sorted(root.glob("**/src/test/java/**/*.java")):
        if not (java.name.endswith("IntegrationTest.java") or java.name.endswith("IT.java")):
            continue
        text = java.read_text(encoding="utf-8", errors="ignore")
        if "create table" not in text.lower():
            continue
        if not MAPPER_REF_RE.search(text):
            continue
        tests.append(java)
    return tests


def diff_added_mapper_columns(root: Path, base: str) -> dict[str, dict[str, set[str]]]:
    """按语句 ID 比较 base..HEAD 变更的 Mapper XML，返回每个 mapper 新增写入的 {table: {cols}}。"""
    changed = subprocess.check_output(
        ["git", "diff", "--name-only", base, "HEAD", "--", ":(glob)**/src/main/resources/mapper/**/*.xml"],
        cwd=root,
        text=True,
    ).splitlines()
    added_by_mapper: dict[str, dict[str, set[str]]] = {}
    for rel_path in changed:
        if not rel_path or not (root / rel_path).is_file():
            continue
        mapper_key = rel_path.split("/src/main/resources/", 1)[-1]
        head_text = (root / rel_path).read_text(encoding="utf-8", errors="ignore")
        head_stmts = extract_mapper_statement_columns(head_text)
        try:
            base_text = subprocess.check_output(
                ["git", "show", f"{base}:{rel_path}"],
                cwd=root,
                text=True,
                stderr=subprocess.DEVNULL,
            )
            base_stmts = extract_mapper_statement_columns(base_text)
        except subprocess.CalledProcessError:
            base_stmts = {}
        delta: dict[str, set[str]] = {}
        for (stmt_id, table), cols in head_stmts.items():
            new_cols = cols - base_stmts.get((stmt_id, table), set())
            if new_cols:
                delta.setdefault(table, set()).update(new_cols)
        if delta:
            added_by_mapper[mapper_key] = delta
    return added_by_mapper


def check_drift(
    root: Path,
    *,
    base: str | None = None,
    full: bool = False,
) -> list[str]:
    """校验手写 DDL 集成测试是否缺失 Mapper XML 所需列。"""
    violations: list[str] = []
    mapper_index = find_mapper_xml_files(root)
    tests = find_manual_ddl_tests(root)

    if full or not base:
        mapper_requirements: dict[str, dict[str, set[str]]] = {}
        for mapper_key, xml_path in mapper_index.items():
            mapper_requirements[mapper_key] = extract_mapper_write_columns(
                xml_path.read_text(encoding="utf-8", errors="ignore")
            )
    else:
        mapper_requirements = diff_added_mapper_columns(root, base)

    if not mapper_requirements:
        return []

    for test_file in tests:
        text = test_file.read_text(encoding="utf-8", errors="ignore")
        refs = extract_mapper_refs(text)
        manual_tables = extract_manual_ddl_columns(text, root=root)
        rel_test = test_file.relative_to(root).as_posix()
        for ref in sorted(refs):
            required_tables = mapper_requirements.get(ref)
            if not required_tables:
                continue
            for table, req_cols in sorted(required_tables.items()):
                if table not in manual_tables:
                    continue
                missing = sorted(req_cols - manual_tables[table])
                if missing:
                    violations.append(
                        f"{rel_test}: 手写表 batch.{table} 缺少 {ref} 写入列: {', '.join(missing)}"
                    )
    return violations


def main(argv: list[str] | None = None) -> int:
    """命令行入口：支持按 --base 增量阻断或 --full 全仓扫描。"""
    parser = argparse.ArgumentParser(description="检查集成测试手写 DDL 与 Mapper/Flyway 漂移")
    parser.add_argument("--base", default="", help="增量对比基线（如 origin/main）")
    parser.add_argument("--full", action="store_true", help="全仓对比所有已加载 Mapper 写入列")
    parser.add_argument("--report-only", action="store_true", help="仅报告不返回非零退出码")
    args = parser.parse_args(argv)

    violations = check_drift(ROOT, base=args.base or None, full=args.full)
    if violations:
        prefix = "⚠️ 报告" if args.report_only else "❌ 不通过"
        print(f"{prefix} | code={GATE_CODE} | gate={GATE_NAME} | violations={len(violations)}")
        for item in violations:
            print(f"  - {item}", file=sys.stderr if not args.report_only else sys.stdout)
        return 0 if args.report_only else 1

    mode = "full" if (args.full or not args.base) else f"diff:{args.base}"
    print(f"✅ 通过 | code={GATE_CODE} | gate={GATE_NAME} | mode={mode}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
