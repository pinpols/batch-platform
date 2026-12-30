# 用途：验证 Stage 6c/6d 定时 Trigger 夹具与脚本遵守方案 B（纯工作流持有调度）及跨租户模拟归属隔离契约。
# 用法：python3 -m unittest scripts/ci/tests/test_sim_stage6_plan_b_contract.py。
import ast
from pathlib import Path
import re
import sqlite3
import unittest

ROOT = Path(__file__).resolve().parents[3]
FIXTURE_SQL = ROOT / "test-data/sim/sim-stage6c-trigger-fixtures.sql"
STAGE6D_SCRIPT = ROOT / "scripts/sim/24-trigger-stage6d.sh"
SELECT_WF_ID_SQL = ROOT / "scripts/sim/sql/select-workflow-definition-id.sql"


def _split_top_level_csv(clause: str) -> list[str]:
    """按顶层逗号拆分 SQL 列清单或 SELECT 投影表达式（忽略括号与单引号内逗号）。"""
    items: list[str] = []
    current: list[str] = []
    depth = 0
    in_single_quote = False
    i = 0
    while i < len(clause):
        ch = clause[i]
        if ch == "'":
            in_single_quote = not in_single_quote
            current.append(ch)
        elif not in_single_quote:
            if ch == "(":
                depth += 1
                current.append(ch)
            elif ch == ")":
                depth -= 1
                current.append(ch)
            elif ch == "," and depth == 0:
                items.append("".join(current).strip())
                current = []
            else:
                current.append(ch)
        else:
            current.append(ch)
        i += 1
    tail = "".join(current).strip()
    if tail:
        items.append(tail)
    return items


def _extract_embedded_python_blocks(shell_script: str) -> list[str]:
    blocks = [
        match.group(1)
        for match in re.finditer(r'<<\s*[\'"]PY[\'"].*?\n(.*?)\nPY(?:\s|$)', shell_script, re.DOTALL)
    ]
    if not blocks:
        raise AssertionError("未在 24-trigger-stage6d.sh 中找到内嵌 Python 区块")
    return blocks


def _extract_cleanup_sql_block(fixture_sql: str) -> str:
    match = re.search(
        r"(CREATE\s+TEMP\s+TABLE\s+sim_stage6c_old_workflows\b.*?UPDATE\s+batch\.workflow_definition\b.*?;)",
        fixture_sql,
        re.DOTALL | re.IGNORECASE,
    )
    if not match:
        raise AssertionError("未找到 sim_stage6c_old_workflows 完整清理 SQL 区块")
    return match.group(1)


def _pg_delete_using_to_sqlite(stmt: str) -> str:
    """将 PostgreSQL DELETE FROM t alias USING u u_alias WHERE ... 转换为 SQLite 等价 DELETE WHERE EXISTS。"""
    match = re.match(
        r"DELETE\s+FROM\s+([\w.]+)\s+(\w+)\s+USING\s+([\w.]+)\s+(\w+)\s+WHERE\s+(.*)",
        stmt.strip(),
        re.DOTALL | re.IGNORECASE,
    )
    if not match:
        return stmt
    table, alias, using_table, using_alias, where_clause = match.groups()
    return (
        f"DELETE FROM {table} AS {alias} "
        f"WHERE EXISTS (SELECT 1 FROM {using_table} AS {using_alias} WHERE {where_clause})"
    )


def _pg_update_from_to_sqlite(stmt: str) -> str:
    """将 PostgreSQL UPDATE batch.workflow_definition wf SET ... FROM sim_stage6c_old_workflows old_wf WHERE ... 适配 SQLite。"""
    match = re.match(
        r"UPDATE\s+([\w.]+)\s+(\w+)\s+SET\s+(.*?)\s+FROM\s+([\w.]+)\s+(\w+)\s+WHERE\s+(.*)",
        stmt.strip(),
        re.DOTALL | re.IGNORECASE,
    )
    if not match:
        return stmt
    table, alias, set_clause, from_table, from_alias, where_clause = match.groups()
    sqlite_set = re.sub(r"\bfalse\b", "0", set_clause, flags=re.IGNORECASE)
    return (
        f"UPDATE {table} AS {alias} SET {sqlite_set} "
        f"WHERE EXISTS (SELECT 1 FROM {from_table} AS {from_alias} WHERE {where_clause})"
    )


class SimStage6PlanBContractTest(unittest.TestCase):
    def test_stage6c_scheduled_workflows_bind_null_single_job_definition_id_exact_column(self):
        """按列位精确解析 INSERT/SELECT 与 ON CONFLICT，防止 `job . id` 等变体绕过字符串检测。"""
        sql = FIXTURE_SQL.read_text(encoding="utf-8")
        insert_match = re.search(
            r"INSERT\s+INTO\s+batch\.workflow_definition\s*\((.*?)\)\s*SELECT\s+(.*?)\s+FROM\b(.*?)ON\s+CONFLICT\s*\([^)]*\)\s*DO\s+UPDATE\s+SET\s+(.*?);",
            sql,
            re.DOTALL | re.IGNORECASE,
        )
        self.assertIsNotNone(insert_match, "未找到 workflow_definition 写入语句")
        columns = [col.strip().lower() for col in _split_top_level_csv(insert_match.group(1))]
        projections = _split_top_level_csv(insert_match.group(2))
        conflict_set_clause = insert_match.group(4)

        self.assertEqual(
            len(columns),
            len(projections),
            f"INSERT 列数 ({len(columns)}) 与 SELECT 投影数 ({len(projections)}) 不一致",
        )
        self.assertIn("single_job_definition_id", columns)
        idx = columns.index("single_job_definition_id")
        self.assertEqual(
            projections[idx].strip().upper(),
            "NULL",
            f"single_job_definition_id 投影必须严格为 NULL，实际为: {projections[idx]!r}",
        )

        assignments = {}
        for assignment in _split_top_level_csv(conflict_set_clause):
            left, _, right = assignment.partition("=")
            assignments[left.strip().lower()] = right.strip().upper()
        self.assertEqual(
            assignments.get("single_job_definition_id"),
            "NULL",
            "ON CONFLICT DO UPDATE 必须将 single_job_definition_id 显式清零为 NULL",
        )

    def test_stage6d_ast_resolves_and_disables_misfire_workflow_id(self):
        """通过 AST 精确验证 Stage 6d 停用目标传入 select-workflow-definition-id.sql 的实际变量与目标 ID。"""
        script = STAGE6D_SCRIPT.read_text(encoding="utf-8")
        py_blocks = _extract_embedded_python_blocks(script)
        py_src = max(py_blocks, key=len)
        tree = ast.parse(py_src)

        misfire_assign = None
        disable_request_assign = None
        for node in ast.walk(tree):
            if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
                if node.targets[0].id == "misfire_workflow_id":
                    misfire_assign = node.value
                elif node.targets[0].id == "disable_request":
                    disable_request_assign = node.value

        self.assertIsNotNone(misfire_assign, "未找到 misfire_workflow_id 赋值语句")
        self.assertIsInstance(misfire_assign, ast.Call)
        self.assertIsInstance(misfire_assign.func, ast.Name)
        self.assertEqual(misfire_assign.func.id, "int")
        self.assertEqual(len(misfire_assign.args), 1)

        scalar_call = misfire_assign.args[0]
        self.assertIsInstance(scalar_call, ast.Call)
        self.assertIsInstance(scalar_call.func, ast.Name)
        self.assertEqual(
            scalar_call.func.id,
            "scalar",
            "misfire_workflow_id 必须通过 scalar(select-workflow-definition-id.sql, ...) 解析，不能使用单作业托管壳辅助函数",
        )
        self.assertEqual(len(scalar_call.args), 2)
        sql_file = ast.literal_eval(scalar_call.args[0])
        sql_vars = ast.literal_eval(scalar_call.args[1])
        self.assertEqual(sql_file, "select-workflow-definition-id.sql")
        self.assertEqual(
            sql_vars,
            {"tenant_id": "ta", "workflow_code": "WF-TA_TRIGGER_STAGE6C_MISFIRE"},
            f"Stage 6d 停用目标必须精确查询 WF-TA_TRIGGER_STAGE6C_MISFIRE，实际为: {sql_vars!r}",
        )

        # 验证 disable_request 确实把 misfire_workflow_id 拼入停用接口 URL 且 enabled=False
        self.assertIsNotNone(disable_request_assign, "未找到 disable_request 赋值语句")
        disable_src = ast.unparse(disable_request_assign)
        self.assertIn("/api/console/workflow-definitions/{misfire_workflow_id}", disable_src)
        self.assertIn("'enabled': False", disable_src)

        # 验证 select-workflow-definition-id.sql 行为：传入 misfire 编码时只返回 misfire 工作流 ID，不返回 scheduled ID
        select_sql = SELECT_WF_ID_SQL.read_text(encoding="utf-8")
        conn = sqlite3.connect(":memory:")
        try:
            conn.execute("ATTACH DATABASE ':memory:' AS batch")
            conn.execute(
                """
                CREATE TABLE batch.workflow_definition (
                    id INTEGER PRIMARY KEY,
                    tenant_id TEXT NOT NULL,
                    workflow_code TEXT NOT NULL,
                    version INTEGER NOT NULL,
                    enabled BOOLEAN NOT NULL
                )
                """
            )
            conn.executemany(
                "INSERT INTO batch.workflow_definition (id, tenant_id, workflow_code, version, enabled) VALUES (?, ?, ?, ?, ?)",
                [
                    (101, "ta", "WF-TA_TRIGGER_STAGE6C_SCHEDULED", 1, 1),
                    (202, "ta", "WF-TA_TRIGGER_STAGE6C_MISFIRE", 1, 1),
                    (203, "ta", "WF-TA_TRIGGER_STAGE6C_MISFIRE", 2, 0),
                    (303, "tb", "WF-TA_TRIGGER_STAGE6C_MISFIRE", 1, 1),
                ],
            )
            sqlite_sql = (
                select_sql.replace(":'tenant_id'", ":tenant_id")
                .replace(":'workflow_code'", ":workflow_code")
                .replace("TRUE", "1")
            )
            resolved = conn.execute(sqlite_sql, sql_vars).fetchone()
            self.assertEqual(resolved, (202,), "按 workflow_code 查询应精确返回 ta 下启用中的 MISFIRE 工作流 ID")
        finally:
            conn.close()

    def test_stage6c_old_workflow_cleanup_protects_manual_and_multiversion_takeover_workflows(self):
        """实际执行完整清理 SQL（含 Quartz 删除与 Workflow 更新），验证跨租户保护及 SIM v1 / 人工 v2 共存不误删 Quartz 调度。"""
        fixture_sql = FIXTURE_SQL.read_text(encoding="utf-8")
        cleanup_block = _extract_cleanup_sql_block(fixture_sql)

        # 结构断言：确保清理链保留 id/version、Quartz 删除走最新 SIM 判定、Workflow 更新按 id 精确执行
        self.assertRegex(
            cleanup_block,
            r"CREATE\s+TEMP\s+TABLE\s+sim_stage6c_old_quartz_workflows\b",
            "必须通过独立最新版本号判定表限制 Quartz 删除范围",
        )
        self.assertRegex(
            cleanup_block,
            re.compile(r"UPDATE\s+batch\.workflow_definition\s+wf\b.*?WHERE\b.*?\bwf\.id\s*=\s*old_wf\.id\b", re.DOTALL),
            "Workflow 更新必须按已验证的 wf.id 精确执行",
        )

        conn = sqlite3.connect(":memory:")
        try:
            conn.execute("ATTACH DATABASE ':memory:' AS batch")
            conn.execute("ATTACH DATABASE ':memory:' AS quartz")
            conn.execute(
                """
                CREATE TABLE batch.job_definition (
                    id INTEGER PRIMARY KEY,
                    tenant_id TEXT NOT NULL,
                    job_code TEXT NOT NULL,
                    biz_type TEXT NOT NULL,
                    created_by TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE batch.workflow_definition (
                    id INTEGER PRIMARY KEY,
                    tenant_id TEXT NOT NULL,
                    workflow_code TEXT NOT NULL,
                    version INTEGER NOT NULL,
                    calendar_code TEXT,
                    single_job_definition_id INTEGER,
                    schedule_enabled BOOLEAN NOT NULL,
                    created_by TEXT NOT NULL,
                    updated_by TEXT NOT NULL,
                    updated_at TEXT
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE batch.workflow_node (
                    id INTEGER PRIMARY KEY,
                    tenant_id TEXT NOT NULL,
                    workflow_definition_id INTEGER NOT NULL,
                    node_type TEXT NOT NULL,
                    related_job_code TEXT
                )
                """
            )
            for table in (
                "qrtz_fired_triggers",
                "qrtz_blob_triggers",
                "qrtz_cron_triggers",
                "qrtz_simple_triggers",
                "qrtz_simprop_triggers",
            ):
                conn.execute(
                    f"""
                    CREATE TABLE quartz.{table} (
                        sched_name TEXT NOT NULL,
                        trigger_name TEXT NOT NULL,
                        trigger_group TEXT NOT NULL
                    )
                    """
                )
            conn.execute(
                """
                CREATE TABLE quartz.qrtz_triggers (
                    sched_name TEXT NOT NULL,
                    trigger_name TEXT NOT NULL,
                    trigger_group TEXT NOT NULL,
                    job_name TEXT NOT NULL
                )
                """
            )
            conn.execute(
                """
                CREATE TABLE quartz.qrtz_job_details (
                    sched_name TEXT NOT NULL,
                    job_name TEXT NOT NULL
                )
                """
            )

            def seed_quartz(tenant_id: str, workflow_code: str) -> None:
                job_name = f"{tenant_id}:WF:{workflow_code}"
                trig_name = f"trg:{job_name}"
                conn.execute("INSERT INTO quartz.qrtz_job_details VALUES ('sched', ?)", (job_name,))
                conn.execute(
                    "INSERT INTO quartz.qrtz_triggers VALUES ('sched', ?, 'batch-trigger', ?)",
                    (trig_name, job_name),
                )
                conn.execute(
                    "INSERT INTO quartz.qrtz_cron_triggers VALUES ('sched', ?, 'batch-trigger')",
                    (trig_name,),
                )

            # 1. tb 租户同名手工维护工作流（必须完整保留）
            conn.execute(
                "INSERT INTO batch.job_definition VALUES (1, 'tb', 'TA_TRIGGER_STAGE6C_SCHEDULED', 'BIZ_PROD', 'manual')"
            )
            conn.execute(
                "INSERT INTO batch.workflow_definition VALUES (10, 'tb', 'WF-TA_TRIGGER_STAGE6C_SCHEDULED', 1, 'default_calendar', NULL, 1, 'manual', 'manual', NULL)"
            )
            conn.execute(
                "INSERT INTO batch.workflow_node VALUES (100, 'tb', 10, 'JOB', 'TA_TRIGGER_STAGE6C_SCHEDULED')"
            )
            seed_quartz("tb", "WF-TA_TRIGGER_STAGE6C_SCHEDULED")

            # 2. tb 租户曾由 sim 创建但被人工接管修改的工作流（updated_by='manual'，必须保留）
            conn.execute(
                "INSERT INTO batch.job_definition VALUES (2, 'tb', 'TA_TRIGGER_STAGE6C_MISFIRE', 'TRIGGER_STAGE6C', 'sim')"
            )
            conn.execute(
                "INSERT INTO batch.workflow_definition VALUES (11, 'tb', 'WF-TA_TRIGGER_STAGE6C_MISFIRE', 1, 'stage6c_manual_catchup', NULL, 1, 'sim', 'manual', NULL)"
            )
            conn.execute(
                "INSERT INTO batch.workflow_node VALUES (101, 'tb', 11, 'JOB', 'TA_TRIGGER_STAGE6C_MISFIRE')"
            )
            seed_quartz("tb", "WF-TA_TRIGGER_STAGE6C_MISFIRE")

            # 3. 非模拟租户白名单（prod_tenant）即使字段相似也不得清理
            conn.execute(
                "INSERT INTO batch.job_definition VALUES (3, 'prod_tenant', 'TA_TRIGGER_STAGE6C_SCHEDULED', 'TRIGGER_STAGE6C', 'sim')"
            )
            conn.execute(
                "INSERT INTO batch.workflow_definition VALUES (12, 'prod_tenant', 'WF-TA_TRIGGER_STAGE6C_SCHEDULED', 1, 'stage6c_scheduled', NULL, 1, 'sim', 'sim', NULL)"
            )
            conn.execute(
                "INSERT INTO batch.workflow_node VALUES (102, 'prod_tenant', 12, 'JOB', 'TA_TRIGGER_STAGE6C_SCHEDULED')"
            )
            seed_quartz("prod_tenant", "WF-TA_TRIGGER_STAGE6C_SCHEDULED")

            # 4. ta 租户当前正式模拟夹具（不得被旧租户清理误选）
            conn.execute(
                "INSERT INTO batch.job_definition VALUES (4, 'ta', 'TA_TRIGGER_STAGE6C_SCHEDULED', 'TRIGGER_STAGE6C', 'sim')"
            )
            conn.execute(
                "INSERT INTO batch.workflow_definition VALUES (13, 'ta', 'WF-TA_TRIGGER_STAGE6C_SCHEDULED', 1, 'stage6c_scheduled', NULL, 1, 'sim', 'sim', NULL)"
            )
            conn.execute(
                "INSERT INTO batch.workflow_node VALUES (103, 'ta', 13, 'JOB', 'TA_TRIGGER_STAGE6C_SCHEDULED')"
            )
            seed_quartz("ta", "WF-TA_TRIGGER_STAGE6C_SCHEDULED")

            # 5. default 租户历史 Plan A 托管单作业模拟夹具（仅 v1 且为 SIM，应关闭并删除 Quartz）
            conn.execute(
                "INSERT INTO batch.job_definition VALUES (5, 'default', 'TA_TRIGGER_STAGE6C_SCHEDULED', 'TRIGGER_STAGE6C', 'sim')"
            )
            conn.execute(
                "INSERT INTO batch.workflow_definition VALUES (14, 'default', 'JOB-WF-LEGACY-14', 1, 'stage6c_scheduled', 5, 1, 'sim', 'sim', NULL)"
            )
            seed_quartz("default", "JOB-WF-LEGACY-14")

            # 6. tc 租户历史 Plan B 纯工作流模拟夹具（仅 v1 且为 SIM，应关闭并删除 Quartz）
            conn.execute(
                "INSERT INTO batch.job_definition VALUES (6, 'tc', 'TA_TRIGGER_STAGE6C_MISFIRE', 'TRIGGER_STAGE6C', 'sim')"
            )
            conn.execute(
                "INSERT INTO batch.workflow_definition VALUES (15, 'tc', 'WF-TA_TRIGGER_STAGE6C_MISFIRE', 1, 'stage6c_manual_catchup', NULL, 1, 'sim', 'sim', NULL)"
            )
            conn.execute(
                "INSERT INTO batch.workflow_node VALUES (105, 'tc', 15, 'JOB', 'TA_TRIGGER_STAGE6C_MISFIRE')"
            )
            seed_quartz("tc", "WF-TA_TRIGGER_STAGE6C_MISFIRE")

            # 7. tx 租户多版本共存：v1 为历史 SIM，v2 为人工接管最新版本（v1 应关闭，v2 与 Quartz 必须完整保留）
            conn.execute(
                "INSERT INTO batch.job_definition VALUES (7, 'tx', 'TA_TRIGGER_STAGE6C_MISFIRE', 'TRIGGER_STAGE6C', 'sim')"
            )
            conn.execute(
                "INSERT INTO batch.workflow_definition VALUES (16, 'tx', 'WF-TA_TRIGGER_STAGE6C_MISFIRE', 1, 'stage6c_manual_catchup', NULL, 1, 'sim', 'sim', NULL)"
            )
            conn.execute(
                "INSERT INTO batch.workflow_node VALUES (106, 'tx', 16, 'JOB', 'TA_TRIGGER_STAGE6C_MISFIRE')"
            )
            conn.execute(
                "INSERT INTO batch.workflow_definition VALUES (17, 'tx', 'WF-TA_TRIGGER_STAGE6C_MISFIRE', 2, 'stage6c_manual_catchup', NULL, 1, 'manual', 'manual', NULL)"
            )
            conn.execute(
                "INSERT INTO batch.workflow_node VALUES (107, 'tx', 17, 'JOB', 'TA_TRIGGER_STAGE6C_MISFIRE')"
            )
            seed_quartz("tx", "WF-TA_TRIGGER_STAGE6C_MISFIRE")

            # 执行真实清理 SQL 区块
            for raw_stmt in cleanup_block.split(";"):
                stmt = re.sub(r"(?m)^\s*--.*$", "", raw_stmt).strip()
                if not stmt:
                    continue
                upper = stmt.upper()
                if upper.startswith("DELETE "):
                    stmt = _pg_delete_using_to_sqlite(stmt)
                elif upper.startswith("UPDATE "):
                    stmt = _pg_update_from_to_sqlite(stmt)
                conn.execute(stmt)

            schedule_states = dict(
                conn.execute("SELECT id, schedule_enabled FROM batch.workflow_definition").fetchall()
            )
            self.assertEqual(
                schedule_states,
                {
                    10: 1,  # tb 人工工作流：保留开启
                    11: 1,  # tb 人工接管 v1：保留开启
                    12: 1,  # prod_tenant 非白名单：保留开启
                    13: 1,  # ta 正式夹具：保留开启
                    14: 0,  # default 历史 SIM v1：关闭
                    15: 0,  # tc 历史 SIM v1：关闭
                    16: 0,  # tx 历史 SIM v1：关闭
                    17: 1,  # tx 人工接管 v2：保留开启
                },
            )

            remaining_jobs = sorted(
                row[0] for row in conn.execute("SELECT job_name FROM quartz.qrtz_job_details").fetchall()
            )
            remaining_triggers = sorted(
                row[0] for row in conn.execute("SELECT job_name FROM quartz.qrtz_triggers").fetchall()
            )
            expected_remaining_quartz = sorted(
                [
                    "tb:WF:WF-TA_TRIGGER_STAGE6C_SCHEDULED",
                    "tb:WF:WF-TA_TRIGGER_STAGE6C_MISFIRE",
                    "prod_tenant:WF:WF-TA_TRIGGER_STAGE6C_SCHEDULED",
                    "ta:WF:WF-TA_TRIGGER_STAGE6C_SCHEDULED",
                    "tx:WF:WF-TA_TRIGGER_STAGE6C_MISFIRE",  # 最新版本 v2 为人工维护，Quartz 调度必须保留
                ]
            )
            self.assertEqual(
                remaining_jobs,
                expected_remaining_quartz,
                f"Quartz Job 清理越界或漏删，实际剩余: {remaining_jobs!r}",
            )
            self.assertEqual(
                remaining_triggers,
                expected_remaining_quartz,
                f"Quartz Trigger 清理越界或漏删，实际剩余: {remaining_triggers!r}",
            )
        finally:
            conn.close()


if __name__ == "__main__":
    unittest.main()
