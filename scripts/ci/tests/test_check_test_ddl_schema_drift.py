# 用途：验证测试手写 DDL 与 Mapper XML / Flyway Schema 漂移检查器。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_test_ddl_schema_drift.py。
from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "check-test-ddl-schema-drift.py"
SPEC = importlib.util.spec_from_file_location("check_test_ddl_schema_drift", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


class CheckTestDdlSchemaDriftTest(unittest.TestCase):
    """覆盖手写建表列提取、Mapper 写入列解析以及 #1693 同类漂移拦截正反例。"""

    def test_detects_missing_column_in_manual_create_table_test(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            mapper = root / "batch-console-api/src/main/resources/mapper/JobDefinitionMapper.xml"
            mapper.parent.mkdir(parents=True)
            mapper.write_text(
                """
                <mapper namespace="JobDefinitionMapper">
                  <update id="updateJobDefinitionMaintenance">
                    update batch.job_definition
                    set job_name = #{jobName},
                        biz_type = coalesce(#{bizType}, biz_type),
                        dag_enabled = coalesce(#{dagEnabled}, dag_enabled)
                    where id = #{id}
                  </update>
                </mapper>
                """,
                encoding="utf-8",
            )
            test_java = (
                root
                / "batch-console-api/src/test/java/io/example/JobMonitoringPolicyMapperIntegrationTest.java"
            )
            test_java.parent.mkdir(parents=True)
            test_java.write_text(
                """
                class JobMonitoringPolicyMapperIntegrationTest {
                    void setup() {
                        String sql = "create table batch.job_definition (id bigint primary key, job_name varchar(128))";
                        parseMapper(cfg, "mapper/JobDefinitionMapper.xml");
                    }
                }
                """,
                encoding="utf-8",
            )

            violations = MODULE.check_drift(root, full=True)
            self.assertEqual(1, len(violations))
            self.assertIn("biz_type", violations[0])
            self.assertIn("dag_enabled", violations[0])

    def test_passes_when_alter_table_or_migration_adds_required_columns(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            mapper = root / "batch-console-api/src/main/resources/mapper/JobDefinitionMapper.xml"
            mapper.parent.mkdir(parents=True)
            mapper.write_text(
                """
                <mapper namespace="JobDefinitionMapper">
                  <update id="updateJobDefinitionMaintenance">
                    update batch.job_definition
                    set job_name = #{jobName},
                        biz_type = coalesce(#{bizType}, biz_type)
                    where id = #{id}
                  </update>
                </mapper>
                """,
                encoding="utf-8",
            )
            test_java = (
                root
                / "batch-console-api/src/test/java/io/example/JobMonitoringPolicyMapperIntegrationTest.java"
            )
            test_java.parent.mkdir(parents=True)
            test_java.write_text(
                """
                class JobMonitoringPolicyMapperIntegrationTest {
                    void setup() {
                        String sql = "create table batch.job_definition (id bigint primary key)";
                        String alter = "alter table batch.job_definition add column job_name varchar(128), add column biz_type varchar(32)";
                        parseMapper(cfg, "mapper/JobDefinitionMapper.xml");
                    }
                }
                """,
                encoding="utf-8",
            )

            violations = MODULE.check_drift(root, full=True)
            self.assertEqual([], violations)


if __name__ == "__main__":
    unittest.main()
