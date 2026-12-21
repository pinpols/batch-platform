# 用途：验证 restart.sh 依据真实运行态选择裸 JVM 或容器模式。
# 用法：在仓库根目录执行 python3 -m unittest scripts.ci.tests.test_restart_runtime_mode。
"""restart.sh 不能因为残留容器把正在裸跑的模块切到容器模式。"""

import os
import re
import subprocess
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
RESTART = ROOT / "scripts/local/restart.sh"
RUNTIME_JAR = ROOT / "build/runtime-jars/worker-export.jar"


def function_source(path, name):
    source = path.read_text()
    match = re.search(r"(?ms)^" + re.escape(name) + r"\(\) \{.*?^\}", source)
    if match is None:
        raise AssertionError(f"missing shell function {name} in {path}")
    return match.group()


def run(script, env=None):
    return subprocess.run(
        ["bash", "-c", script],
        env={**os.environ, **(env or {})},
        text=True,
        capture_output=True,
    )


class RestartRuntimeModeTest(unittest.TestCase):
    def provider_script(self, *, running, label, runtime, host_running):
        functions = "\n\n".join(
            function_source(RESTART, name)
            for name in ("is_host_runtime_module", "is_containerized_module")
        )
        return f"""
set -euo pipefail
RUNTIME_JAR_DIR={ROOT}/build/runtime-jars
PID_FILE=/tmp/does-not-exist.pids
BATCH_SCRIPT_RUNTIME={runtime}
{functions}
container_name_for() {{ printf 'batch-worker-export\\n'; }}
compose_service_for() {{ printf 'worker-export\\n'; }}
port_for() {{ printf '18084\\n'; }}
is_host_runtime_module() {{ return {0 if host_running else 1}; }}
docker() {{
  [[ "$1" == info ]] && return 0
  if [[ "$1" == inspect ]]; then
    case "$*" in
      *State.Running*) printf '%s\\n' "{running}"; return 0 ;;
      *compose.service*) printf '%s\\n' "{label}"; return 0 ;;
    esac
  fi
  return 1
}}
if is_containerized_module worker-export; then printf 'docker\\n'; else printf 'host\\n'; fi
"""

    def test_running_container_stays_container(self):
        result = run(self.provider_script(running="true", label="worker-export", runtime="auto", host_running=False))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "docker")

    def test_stopped_container_does_not_override_running_host_jvm(self):
        result = run(self.provider_script(running="false", label="worker-export", runtime="auto", host_running=True))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "host")

    def test_stopped_container_is_recovered_after_fault_injection(self):
        result = run(self.provider_script(running="false", label="worker-export", runtime="auto", host_running=False))
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "docker")

    def test_explicit_runtime_override_wins(self):
        forced_host = run(self.provider_script(running="true", label="worker-export", runtime="host", host_running=True))
        self.assertEqual(forced_host.stdout.strip(), "host", forced_host.stderr)
        forced_docker = run(self.provider_script(running="false", label="worker-export", runtime="docker", host_running=True))
        self.assertEqual(forced_docker.stdout.strip(), "docker", forced_docker.stderr)

    def test_pid_file_entry_identifies_host_jvm(self):
        source = function_source(RESTART, "is_host_runtime_module")
        with tempfile.TemporaryDirectory() as temporary:
            pid_file = Path(temporary) / "start-all.pids"
            script = f"""
set -euo pipefail
RUNTIME_JAR_DIR={ROOT}/build/runtime-jars
PID_FILE={pid_file}
printf 'worker-export\\t%s\\t%s\\n' "$$" "{RUNTIME_JAR}" > "$PID_FILE"
{source}
port_for() {{ return 1; }}
process_listen_pids() {{ return 1; }}
process_pid_uses_jar() {{ [[ "$1" == "$$" && "$2" == "{RUNTIME_JAR}" ]]; }}
is_host_runtime_module worker-export
"""
            result = run(script)
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_port_listener_identifies_host_jvm_when_pid_file_is_stale(self):
        source = function_source(RESTART, "is_host_runtime_module")
        with tempfile.TemporaryDirectory() as temporary:
            pid_file = Path(temporary) / "start-all.pids"
            script = f"""
set -euo pipefail
RUNTIME_JAR_DIR={ROOT}/build/runtime-jars
PID_FILE={pid_file}
printf 'worker-export\\t999999\\t/x.jar\\n' > "$PID_FILE"
{source}
port_for() {{ printf '18084\\n'; }}
process_listen_pids() {{ printf '4242\\n'; }}
process_pid_uses_jar() {{ [[ "$1" == "4242" ]]; }}
is_host_runtime_module worker-export
"""
            result = run(script)
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_mode_is_decided_before_stopping_the_module(self):
        source = function_source(RESTART, "module_is_containerized")
        script = f"""
set -euo pipefail
MODULE_DECIDED=""
MODULE_CONTAINER=""
{source}
mode=host
is_containerized_module() {{ [[ "$mode" == "docker" ]]; }}
# 停止前判定：裸 JVM → 只登记已判定，不进入容器列表。
MODULE_DECIDED+=" worker-export"
if is_containerized_module worker-export; then MODULE_CONTAINER+=" worker-export"; fi
# 停止后端口和 PID 消失，再判定会误落容器分支。
mode=docker
if module_is_containerized worker-export; then printf 'docker\\n'; else printf 'host\\n'; fi
"""
        result = run(script)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "host")

    def test_undecided_module_falls_back_to_live_detection(self):
        source = function_source(RESTART, "module_is_containerized")
        script = f"""
set -euo pipefail
MODULE_DECIDED=""
MODULE_CONTAINER=""
{source}
is_containerized_module() {{ return 0; }}
if module_is_containerized worker-export; then printf 'docker\\n'; else printf 'host\\n'; fi
"""
        result = run(script)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "docker")

    def test_foreign_port_owner_is_not_host_jvm(self):
        source = function_source(RESTART, "is_host_runtime_module")
        script = f"""
set -euo pipefail
RUNTIME_JAR_DIR={ROOT}/build/runtime-jars
PID_FILE=/tmp/absent-restart-runtime-mode.pids
{source}
port_for() {{ printf '18084\\n'; }}
process_listen_pids() {{ printf '4242\\n'; }}
process_pid_uses_jar() {{ return 1; }}
if is_host_runtime_module worker-export; then printf 'host\\n'; else printf 'foreign\\n'; fi
"""
        result = run(script)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.strip(), "foreign")


if __name__ == "__main__":
    unittest.main()
