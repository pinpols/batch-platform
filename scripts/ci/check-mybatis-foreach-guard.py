#!/usr/bin/env python3
# 用途：MyBatis <foreach> 集合参数防裸用守卫。
# 用法：在仓库根目录执行 python3 scripts/ci/check-mybatis-foreach-guard.py [mapper.xml ...]；参数与前置环境见下方说明及所属 README。
# 扫描域：MyBatis Mapper XML（src/main/resources/mapper/**/*.xml）
# 独立规则：禁止生产 Mapper XML 裸用 <foreach>，须由 <if>/<choose>、MapperCollectionGuard 或带原因的 foreach-guard-ok 守卫。
"""守护生产 MyBatis Mapper XML 中的 ``<foreach>`` 不裸露在必选语句里。

裸 ``<foreach collection="X">`` 在直接传入空集合或 ``null`` 时会生成非法 SQL（如
``col IN ORDER BY`` 或空 ``VALUES``）。所有生产 Mapper XML 中的 ``<foreach>``
必须满足以下三项之一：

1. 位于同语句（或外层 ``<include>``）的 ``<if>`` / ``<choose>`` 分支内；
2. 所属语句直接或通过 ``<include>``（文件内 ``<sql>`` 或 ``CommonFragments``）
   调用 ``MapperCollectionGuard``；
3. 声明带有效原因（至少 3 个非空白字符）的显式豁免注释
   ``<!-- foreach-guard-ok: <reason> -->``。
"""

from __future__ import annotations

import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from xml.parsers import expat


STATEMENT_TAGS = frozenset({"select", "insert", "update", "delete"})
CONDITIONAL_TAGS = frozenset({"if", "choose"})
COMMON_GUARD_REF_RE = re.compile(r"(?:^|\.)CommonFragments\.require[A-Za-z0-9_]*$")
EXEMPT_COMMENT_RE = re.compile(r"^\s*foreach-guard-ok\s*:\s*(.+?)\s*$", re.DOTALL)


@dataclass
class ForeachOccurrence:
    collection: str
    line: int
    inside_conditional: bool


@dataclass
class IncludeOccurrence:
    refid: str
    inside_conditional: bool


@dataclass
class BlockInfo:
    block_id: str
    tag: str
    start_line: int
    end_line: int = 0
    has_direct_guard: bool = False
    foreaches: list[ForeachOccurrence] = field(default_factory=list)
    includes: list[IncludeOccurrence] = field(default_factory=list)
    exemption_lines: list[int] = field(default_factory=list)


@dataclass
class ParsedMapper:
    namespace: str
    sql_fragments: dict[str, BlockInfo]
    statements: list[BlockInfo]
    top_level_exemption_lines: set[int]


def _is_valid_exemption_comment(text: str) -> bool:
    match = EXEMPT_COMMENT_RE.match(text)
    if not match:
        return False
    reason = re.sub(r"\s+", "", match.group(1))
    return len(reason) >= 3


def parse_mapper_xml(content: str) -> ParsedMapper:
    parser = expat.ParserCreate()
    namespace = ""
    sql_fragments: dict[str, BlockInfo] = {}
    statements: list[BlockInfo] = []
    top_level_exemption_lines: set[int] = set()

    current_block: BlockInfo | None = None
    conditional_depth = 0
    depth = 0

    def start_element(name: str, attrs: dict[str, str]) -> None:
        nonlocal namespace, current_block, conditional_depth, depth
        depth += 1
        line = parser.CurrentLineNumber
        tag = name.lower()

        if tag == "mapper":
            namespace = attrs.get("namespace", "")
            return

        if depth == 2 and (tag in STATEMENT_TAGS or tag == "sql"):
            block_id = attrs.get("id", f"<anonymous@{line}>")
            current_block = BlockInfo(block_id=block_id, tag=tag, start_line=line)
            conditional_depth = 0
            return

        if current_block is None:
            return

        if tag in CONDITIONAL_TAGS:
            conditional_depth += 1
        elif tag == "bind":
            value = attrs.get("value", "")
            if "MapperCollectionGuard" in value:
                current_block.has_direct_guard = True
        elif tag == "include":
            refid = attrs.get("refid", "")
            if refid:
                current_block.includes.append(
                    IncludeOccurrence(refid=refid, inside_conditional=conditional_depth > 0)
                )
        elif tag == "foreach":
            current_block.foreaches.append(
                ForeachOccurrence(
                    collection=attrs.get("collection", ""),
                    line=line,
                    inside_conditional=conditional_depth > 0,
                )
            )

    def end_element(name: str) -> None:
        nonlocal current_block, conditional_depth, depth
        tag = name.lower()
        if current_block is not None:
            if depth == 2 and (tag in STATEMENT_TAGS or tag == "sql"):
                current_block.end_line = parser.CurrentLineNumber
                if tag == "sql":
                    sql_fragments[current_block.block_id] = current_block
                else:
                    statements.append(current_block)
                current_block = None
                conditional_depth = 0
            elif tag in CONDITIONAL_TAGS and conditional_depth > 0:
                conditional_depth -= 1
        depth -= 1

    def comment_handler(data: str) -> None:
        if not _is_valid_exemption_comment(data):
            return
        line = parser.CurrentLineNumber
        if current_block is None:
            top_level_exemption_lines.add(line)
        else:
            current_block.exemption_lines.append(line)

    parser.StartElementHandler = start_element
    parser.EndElementHandler = end_element
    parser.CommentHandler = comment_handler
    parser.Parse(content, True)

    return ParsedMapper(
        namespace=namespace,
        sql_fragments=sql_fragments,
        statements=statements,
        top_level_exemption_lines=top_level_exemption_lines,
    )


def _load_common_guard_refids(root: Path) -> set[str]:
    common_file = root / "batch-common/src/main/resources/mapper/CommonFragments.xml"
    if not common_file.is_file():
        return set()
    parsed = parse_mapper_xml(common_file.read_text(encoding="utf-8", errors="replace"))
    guarded: set[str] = set()
    for frag_id, frag in parsed.sql_fragments.items():
        if frag.has_direct_guard:
            guarded.add(frag_id)
            if parsed.namespace:
                guarded.add(f"{parsed.namespace}.{frag_id}")
    return guarded


def _resolve_local_fragment(parsed: ParsedMapper, refid: str) -> BlockInfo | None:
    if refid in parsed.sql_fragments:
        return parsed.sql_fragments[refid]
    if parsed.namespace and refid.startswith(parsed.namespace + "."):
        local_id = refid[len(parsed.namespace) + 1 :]
        return parsed.sql_fragments.get(local_id)
    return None


def _block_has_guard(
    parsed: ParsedMapper,
    block: BlockInfo,
    common_guard_refids: set[str],
    visited: set[str],
) -> bool:
    if block.has_direct_guard:
        return True
    for inc in block.includes:
        if inc.refid in common_guard_refids or COMMON_GUARD_REF_RE.search(inc.refid):
            return True
        frag = _resolve_local_fragment(parsed, inc.refid)
        if frag is None or frag.block_id in visited:
            continue
        visited.add(frag.block_id)
        if _block_has_guard(parsed, frag, common_guard_refids, visited):
            return True
    return False


def _collect_foreaches(
    parsed: ParsedMapper,
    block: BlockInfo,
    inherited_conditional: bool,
    visited: set[str],
) -> list[ForeachOccurrence]:
    results: list[ForeachOccurrence] = [
        ForeachOccurrence(
            collection=fe.collection,
            line=fe.line,
            inside_conditional=inherited_conditional or fe.inside_conditional,
        )
        for fe in block.foreaches
    ]
    for inc in block.includes:
        frag = _resolve_local_fragment(parsed, inc.refid)
        if frag is None or frag.block_id in visited:
            continue
        visited.add(frag.block_id)
        results.extend(
            _collect_foreaches(
                parsed,
                frag,
                inherited_conditional or inc.inside_conditional,
                visited,
            )
        )
    return results


def _has_statement_or_line_exemption(
    parsed: ParsedMapper, stmt: BlockInfo, foreach_line: int
) -> bool:
    if any(
        stmt.start_line - 2 <= line <= stmt.start_line
        for line in parsed.top_level_exemption_lines
    ):
        return True
    return any(line <= foreach_line for line in stmt.exemption_lines)


def check_mapper_file(
    mapper_path: Path, root: Path, common_guard_refids: set[str]
) -> list[str]:
    content = mapper_path.read_text(encoding="utf-8", errors="replace")
    parsed = parse_mapper_xml(content)
    try:
        rel_path = mapper_path.relative_to(root).as_posix()
    except ValueError:
        rel_path = mapper_path.as_posix()

    violations: list[str] = []
    for stmt in parsed.statements:
        if _block_has_guard(parsed, stmt, common_guard_refids, set()):
            continue
        for fe in _collect_foreaches(parsed, stmt, False, set()):
            if fe.inside_conditional:
                continue
            if _has_statement_or_line_exemption(parsed, stmt, fe.line):
                continue
            violations.append(
                f'{rel_path}:{fe.line} [{stmt.block_id}] bare <foreach collection="{fe.collection}"> '
                "without <if>/<choose> or MapperCollectionGuard"
            )
    return violations


def mapper_files(root: Path, candidates: list[str] | None = None) -> list[Path]:
    if candidates is not None:
        result: list[Path] = []
        for raw in candidates:
            candidate = Path(raw)
            path = candidate if candidate.is_absolute() else root / candidate
            if (
                path.is_file()
                and path.suffix == ".xml"
                and "target" not in path.parts
                and "test" not in path.parts
                and "mapper" in path.parts
            ):
                result.append(path)
        return sorted(result)

    return sorted(
        path
        for path in root.rglob("*.xml")
        if "src" in path.parts
        and "main" in path.parts
        and "resources" in path.parts
        and "mapper" in path.parts
        and ".git" not in path.parts
        and "target" not in path.parts
        and "test" not in path.parts
    )


def main(argv: list[str] | None = None) -> int:
    root = Path(__file__).resolve().parents[2]
    candidates = argv if argv else None
    common_guard_refids = _load_common_guard_refids(root)
    files = mapper_files(root, candidates)

    violations: list[str] = []
    for mapper in files:
        violations.extend(check_mapper_file(mapper, root, common_guard_refids))

    if violations:
        print(
            "MyBatis <foreach> must be guarded by <if>/<choose>, MapperCollectionGuard, "
            "or <!-- foreach-guard-ok: reason -->:",
            file=sys.stderr,
        )
        for violation in violations:
            print(f"  {violation}", file=sys.stderr)
        return 1

    print(f"MyBatis <foreach> guard clean ({len(files)} mapper XML files scanned)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
