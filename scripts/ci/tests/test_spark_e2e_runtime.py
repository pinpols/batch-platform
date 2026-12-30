#!/usr/bin/env python3
# 用途：验证 Spark E2E 运行时准备脚本在平台 JDK 25 下为 Apache Spark 4.0.1 隔离配置 JDK 21。
# 用法：python3 -m unittest scripts/ci/tests/test_spark_e2e_runtime.py
"""验证 spark-e2e-runtime.py 的 Spark JDK 17/21 解析、spark-env.sh 生成与环境隔离。"""

import importlib.util
import os
import pathlib
import subprocess
import tempfile
import unittest
from unittest import mock

ROOT = pathlib.Path(__file__).resolve().parents[3]
MODULE_PATH = ROOT / "scripts/local/spark-e2e-runtime.py"
SPEC = importlib.util.spec_from_file_location("spark_e2e_runtime", MODULE_PATH)
MOD = importlib.util.module_from_spec(SPEC)
assert SPEC is not None and SPEC.loader is not None
SPEC.loader.exec_module(MOD)


def make_fake_jdk(root: pathlib.Path, name: str, version: str) -> pathlib.Path:
    jdk_home = root / name
    java_bin = jdk_home / "bin" / "java"
    java_bin.parent.mkdir(parents=True, exist_ok=True)
    java_bin.write_text(
        f'#!/usr/bin/env sh\necho \'openjdk version "{version}"\' >&2\n',
        encoding="utf-8",
    )
    java_bin.chmod(0o755)
    return jdk_home


class SparkE2eRuntimeTest(unittest.TestCase):
    def test_selects_jdk21_for_spark_while_keeping_platform_jdk25(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            jdk25 = make_fake_jdk(root, "jdk25", "25.0.2")
            jdk21 = make_fake_jdk(root, "jdk21", "21.0.12")
            runtime = root / "runtime"
            spark_home = runtime / "spark"
            spark_home.mkdir(parents=True)

            env = {
                "JAVA_HOME": str(jdk25),
                "JAVA_HOME_21_X64": str(jdk21),
                "PATH": os.environ.get("PATH", ""),
            }
            with mock.patch.dict(os.environ, env, clear=True):
                resolved = MOD.resolve_spark_java_home()
                self.assertEqual(resolved, jdk21.resolve())
                conf_dir = MOD.write_spark_env(runtime, resolved)
                spark_env = conf_dir / "spark-env.sh"
                self.assertTrue(spark_env.is_file())
                subprocess.run(["sh", "-n", str(spark_env)], check=True)
                content = spark_env.read_text(encoding="utf-8")
                self.assertIn(f"export JAVA_HOME={jdk21.resolve()}", content)

                iso = MOD.isolated_environment(spark_home, conf_dir)
                self.assertEqual(iso["JAVA_HOME"], str(jdk25))
                self.assertEqual(iso["SPARK_CONF_DIR"], str(conf_dir))
                self.assertEqual(iso["SPARK_HOME"], str(spark_home))

    def test_rejects_explicit_jdk25_override_for_spark(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            jdk25 = make_fake_jdk(pathlib.Path(tmp), "jdk25", "25.0.2")
            with mock.patch.dict(
                os.environ,
                {"BATCH_E2E_SPARK_JAVA_HOME": str(jdk25)},
                clear=True,
            ):
                with self.assertRaises(ValueError):
                    MOD.resolve_spark_java_home()


if __name__ == "__main__":
    unittest.main()
