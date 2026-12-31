#!/usr/bin/env python3
# 用途：验证后端容器镜像多架构（linux/amd64,linux/arm64）构建契约、$BUILDPLATFORM 交叉编译与 Bake 解析边界。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_docker_multiarch_build.py
"""验证后端多架构容器构建工作流、Dockerfile 跨平台源与 Docker Bake 配置契约。"""

from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import unittest
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[3]
WORKFLOW_PATH = ROOT / ".github/workflows/docker-image-build.yml"
BAKE_PATH = ROOT / "docker-bake.hcl"
BAKE_CI_PATH = ROOT / "docker-bake.ci.hcl"
APP_DOCKERFILE_PATH = ROOT / "deploy/docker/Dockerfile.app"
TOOLBOX_DOCKERFILE_PATH = ROOT / "deploy/docker/Dockerfile.ops-toolbox"

EXPECTED_PLATFORMS = ["linux/amd64", "linux/arm64"]
EXPECTED_CI_TARGETS = (
    "console-api",
    "trigger",
    "orchestrator",
    "worker-import",
    "worker-export",
    "worker-process",
    "worker-dispatch",
    "worker-atomic",
    "ops-toolbox",
)


def _docker_buildx_available() -> bool:
    if shutil.which("docker") is None:
        return False
    probe = subprocess.run(
        ["docker", "buildx", "version"],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        check=False,
    )
    return probe.returncode == 0


class DockerMultiArchBuildTest(unittest.TestCase):
    """验证后端容器镜像多架构发布配置不退化且不破坏单架构 --load 构建。"""

    def test_workflow_configures_qemu_and_multiarch_default_platforms(self) -> None:
        workflow = yaml.safe_load(WORKFLOW_PATH.read_text(encoding="utf-8"))
        triggers = workflow.get("on", workflow.get(True, {}))

        for trigger_name in ("workflow_dispatch", "workflow_call"):
            inputs = triggers[trigger_name]["inputs"]
            self.assertIn("platforms", inputs, f"{trigger_name} 缺少 platforms 输入")
            self.assertEqual("linux/amd64,linux/arm64", inputs["platforms"]["default"])

        build_job = workflow["jobs"]["build"]
        self.assertIn("IMAGE_PLATFORMS", build_job["env"])
        self.assertIn("linux/amd64,linux/arm64", build_job["env"]["IMAGE_PLATFORMS"])

        step_uses = [step.get("uses", "") for step in build_job["steps"]]
        qemu_indexes = [i for i, uses in enumerate(step_uses) if uses.startswith("docker/setup-qemu-action@")]
        buildx_indexes = [i for i, uses in enumerate(step_uses) if uses.startswith("docker/setup-buildx-action@")]
        self.assertEqual(1, len(qemu_indexes), "docker-image-build.yml 必须配置 docker/setup-qemu-action")
        self.assertEqual(1, len(buildx_indexes), "docker-image-build.yml 必须配置 docker/setup-buildx-action")
        self.assertLess(qemu_indexes[0], buildx_indexes[0], "setup-qemu-action 必须位于 setup-buildx-action 之前")

    def test_dockerfiles_pin_build_stages_to_buildplatform_and_keep_runtime_multiarch(self) -> None:
        app_text = APP_DOCKERFILE_PATH.read_text(encoding="utf-8")
        self.assertRegex(
            app_text,
            re.compile(r"^FROM --platform=\$BUILDPLATFORM maven:.* AS maven-base$", re.M),
            "Dockerfile.app 的 Maven 构建阶段应固定 --platform=$BUILDPLATFORM 避免 QEMU 编译",
        )
        self.assertRegex(
            app_text,
            re.compile(r"^FROM eclipse-temurin:25-jre-jammy@sha256:[0-9a-f]{64}$", re.M),
            "Dockerfile.app 的运行时阶段不得硬编码 --platform，应随目标平台切换 JRE",
        )
        self.assertIn("ARG APT_PORTS_MIRROR=", app_text)
        self.assertIn("http://ports.ubuntu.com", app_text)

        toolbox_text = TOOLBOX_DOCKERFILE_PATH.read_text(encoding="utf-8")
        self.assertRegex(
            toolbox_text,
            re.compile(r"^FROM --platform=\$BUILDPLATFORM apache/kafka:.* AS kafka-client$", re.M),
            "Dockerfile.ops-toolbox 的 Kafka CLI 提取阶段应固定 --platform=$BUILDPLATFORM",
        )
        self.assertRegex(
            toolbox_text,
            re.compile(r"^FROM python:\$\{PYTHON_VERSION\}-slim-bookworm@sha256:[0-9a-f]{64}$", re.M),
            "Dockerfile.ops-toolbox 的运行时阶段不得硬编码 --platform",
        )

    def test_ci_bake_overlay_sets_independent_ports_mirror_for_arm64(self) -> None:
        bake_ci_text = BAKE_CI_PATH.read_text(encoding="utf-8")
        self.assertIn('APT_MIRROR       = "https://azure.archive.ubuntu.com"', bake_ci_text)
        self.assertIn('APT_PORTS_MIRROR = "https://ports.ubuntu.com"', bake_ci_text)

    @unittest.skipUnless(_docker_buildx_available(), "docker buildx unavailable in current environment")
    def test_bake_plan_supports_both_single_arch_default_and_multiarch_override(self) -> None:
        base_env = os.environ.copy()
        base_env.pop("IMAGE_PLATFORMS", None)

        default_plan = json.loads(
            subprocess.check_output(
                ["docker", "buildx", "bake", "-f", str(BAKE_PATH), "-f", str(BAKE_CI_PATH), "--print", "ci"],
                cwd=ROOT,
                env=base_env,
                text=True,
            )
        )
        for target_name in EXPECTED_CI_TARGETS:
            target = default_plan["target"][target_name]
            self.assertIsNone(
                target.get("platforms"),
                f"默认单架构模式下 target {target_name} 不应写入 platforms，以保持 --load 兼容",
            )

        multiarch_env = base_env.copy()
        multiarch_env["IMAGE_PLATFORMS"] = "linux/amd64,linux/arm64"
        multiarch_plan = json.loads(
            subprocess.check_output(
                ["docker", "buildx", "bake", "-f", str(BAKE_PATH), "-f", str(BAKE_CI_PATH), "--print", "ci"],
                cwd=ROOT,
                env=multiarch_env,
                text=True,
            )
        )
        for target_name in EXPECTED_CI_TARGETS:
            target = multiarch_plan["target"][target_name]
            self.assertEqual(
                EXPECTED_PLATFORMS,
                target.get("platforms"),
                f"多架构模式下 target {target_name} 必须覆盖 linux/amd64 与 linux/arm64",
            )


if __name__ == "__main__":
    unittest.main()
