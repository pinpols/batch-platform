#!/usr/bin/env python3
# 用途：验证容器标签、Dockerfile OCI 元数据与不可变镜像摘要守卫的正反例行为。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_check_container_governance.py
"""验证 check-container-governance.py 的放行与拦截边界。"""

from __future__ import annotations

import importlib.util
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[3]
MODULE_PATH = ROOT / "scripts/ci/check-container-governance.py"


def load_module():
    """动态加载带短横线文件名的容器治理守卫模块。"""
    spec = importlib.util.spec_from_file_location("check_container_governance", MODULE_PATH)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


VALID_COMPOSE = """\
services:
  demo-infra:
    image: jmcombs/sftp:${SFTP_IMAGE_TAG:-alpine@sha256:8683a0b724d6ad8aa43b858a6e3dc6b940f3613bb600fbbeafecf8995b524464}
    container_name: ${VALKEY_CONTAINER:-batch-valkey}
    labels:
      io.github.pinpols.batch.project: batch-platform
      io.github.pinpols.batch.stack: core
      io.github.pinpols.batch.role: infra
      io.github.pinpols.batch.managed-by: compose
  demo-app:
    image: batch-console-api:${APP_IMAGE_TAG:-dev}
    labels:
      - io.github.pinpols.batch.project=batch-platform
      - io.github.pinpols.batch.stack=app
      - io.github.pinpols.batch.role=app
      - io.github.pinpols.batch.managed-by=compose
"""

VALID_DOCKERFILE = """\
# syntax=docker/dockerfile:1.7
FROM alpine:3.23@sha256:469c9ea410b9215eaee7976ba6c0639039b444be8e5d638f7abbada189971eb2 AS base
FROM base

ARG BUILD_REVISION=unknown
ARG BUILD_VERSION=dev

LABEL org.opencontainers.image.title="demo-service" \\
      org.opencontainers.image.description="Demo runtime image" \\
      org.opencontainers.image.source="https://github.com/pinpols/batch-platform" \\
      org.opencontainers.image.revision="${BUILD_REVISION}" \\
      org.opencontainers.image.version="${BUILD_VERSION}" \\
      org.opencontainers.image.vendor="pinpols" \\
      org.opencontainers.image.licenses="Apache-2.0"
"""

VALID_ENV_EXAMPLE = """\
SFTP_IMAGE_TAG=alpine@sha256:8683a0b724d6ad8aa43b858a6e3dc6b940f3613bb600fbbeafecf8995b524464
OPS_TOOLBOX_IMAGE_TAG=dev
"""


class ContainerGovernanceTest(unittest.TestCase):
    """覆盖容器标签、OCI 标签与不可变摘要检查的正向放行与负向拦截。"""

    def setUp(self) -> None:
        self.checker = load_module()

    def _create_fixture(
        self,
        *,
        compose_text: str = VALID_COMPOSE,
        dockerfile_text: str = VALID_DOCKERFILE,
        env_text: str = VALID_ENV_EXAMPLE,
    ) -> tempfile.TemporaryDirectory[str]:
        tmp = tempfile.TemporaryDirectory()
        root = Path(tmp.name)
        (root / "deploy/docker").mkdir(parents=True)
        (root / "docker-compose.yml").write_text(compose_text, encoding="utf-8")
        (root / "deploy/docker/Dockerfile.demo").write_text(dockerfile_text, encoding="utf-8")
        (root / ".env.example").write_text(env_text, encoding="utf-8")
        return tmp

    def test_real_repository_passes(self) -> None:
        errors = self.checker.validate_repository(ROOT)
        self.assertEqual([], errors)

    def test_valid_fixture_allows_pinned_digest_and_dev_local_targets(self) -> None:
        with self._create_fixture() as tmp_name:
            errors = self.checker.validate_repository(Path(tmp_name))
            self.assertEqual([], errors)

    def test_rejects_missing_compose_labels(self) -> None:
        bad_compose = """\
services:
  unlabeled:
    image: postgres:19.0
    labels:
      io.github.pinpols.batch.project: batch-platform
      io.github.pinpols.batch.stack: core
"""
        with self._create_fixture(compose_text=bad_compose) as tmp_name:
            errors = self.checker.validate_repository(Path(tmp_name))
            self.assertTrue(any("io.github.pinpols.batch.role" in err for err in errors), errors)
            self.assertTrue(any("io.github.pinpols.batch.managed-by" in err for err in errors), errors)

    def test_rejects_wrong_namespace_or_invalid_stack_role(self) -> None:
        bad_compose = """\
services:
  wrong-ns:
    image: postgres:19.0
    labels:
      com.otterflow.project: batch-platform
      io.github.pinpols.batch.project: batch-platform
      io.github.pinpols.batch.stack: unknown-stack
      io.github.pinpols.batch.role: rogue-role
      io.github.pinpols.batch.managed-by: compose
"""
        with self._create_fixture(compose_text=bad_compose) as tmp_name:
            errors = self.checker.validate_repository(Path(tmp_name))
            self.assertTrue(any("unknown-stack" in err for err in errors), errors)
            self.assertTrue(any("rogue-role" in err for err in errors), errors)

    def test_rejects_mutable_alpine_or_latest_in_compose_and_env(self) -> None:
        bad_compose = """\
services:
  sftp:
    image: jmcombs/sftp:${SFTP_IMAGE_TAG:-alpine}
    labels:
      io.github.pinpols.batch.project: batch-platform
      io.github.pinpols.batch.stack: test
      io.github.pinpols.batch.role: test-double
      io.github.pinpols.batch.managed-by: compose
  floating:
    image: busybox:latest
    labels:
      io.github.pinpols.batch.project: batch-platform
      io.github.pinpols.batch.stack: test
      io.github.pinpols.batch.role: toolbox
      io.github.pinpols.batch.managed-by: compose
"""
        with self._create_fixture(compose_text=bad_compose, env_text="SFTP_IMAGE_TAG=alpine\n") as tmp_name:
            errors = self.checker.validate_repository(Path(tmp_name))
            self.assertTrue(any("sftp" in err and ":alpine" in err for err in errors), errors)
            self.assertTrue(any("floating" in err and ":latest" in err for err in errors), errors)
            self.assertTrue(any(".env.example" in err and "SFTP_IMAGE_TAG=alpine" in err for err in errors), errors)

    def test_rejects_missing_dockerfile_oci_labels_and_mutable_base(self) -> None:
        bad_dockerfile = """\
FROM alpine:latest
LABEL org.opencontainers.image.title="demo"
"""
        with self._create_fixture(dockerfile_text=bad_dockerfile) as tmp_name:
            errors = self.checker.validate_repository(Path(tmp_name))
            self.assertTrue(any(":latest" in err for err in errors), errors)
            self.assertTrue(any("org.opencontainers.image.source" in err for err in errors), errors)
            self.assertTrue(any("org.opencontainers.image.revision" in err for err in errors), errors)

    def test_rejects_stale_redis_container_fallback(self) -> None:
        bad_compose = VALID_COMPOSE.replace(
            "${VALKEY_CONTAINER:-batch-valkey}",
            "${VALKEY_CONTAINER:-${REDIS_CONTAINER:-batch-valkey}}",
        )
        with self._create_fixture(compose_text=bad_compose) as tmp_name:
            errors = self.checker.validate_repository(Path(tmp_name))
            self.assertTrue(any("REDIS_CONTAINER" in err for err in errors), errors)

    def test_rejects_label_prefix_drift_across_java_and_shell(self) -> None:
        with self._create_fixture() as tmp_name:
            root = Path(tmp_name)
            java_file = root / self.checker.JAVA_LABELS_SOURCE
            java_file.parent.mkdir(parents=True, exist_ok=True)
            java_file.write_text(
                'public final class TestContainerLabels { public static final String OWNER = "com.otterflow.owner"; }\n',
                encoding="utf-8",
            )
            shell_defaults = root / self.checker.SHELL_DEFAULTS_SOURCE
            shell_defaults.parent.mkdir(parents=True, exist_ok=True)
            shell_defaults.write_text("BATCH_CONTAINER_LABEL_PREFIX=com.otterflow\n", encoding="utf-8")
            consumer = root / "scripts/local/clean-stale-test-env.sh"
            consumer.parent.mkdir(parents=True, exist_ok=True)
            consumer.write_text(
                'docker ps --filter "label=io.github.pinpols.batch.testcontainers.owner=batch-platform"\n',
                encoding="utf-8",
            )

            errors = self.checker.validate_repository(root)
            self.assertTrue(any("TestContainerLabels.java" in err for err in errors), errors)
            self.assertTrue(any("runtime-defaults.sh" in err for err in errors), errors)
            self.assertTrue(any("clean-stale-test-env.sh" in err for err in errors), errors)

    def test_backend_multiarch_workflow_and_bake_modes(self) -> None:
        workflow = yaml.safe_load(
            (ROOT / ".github/workflows/docker-image-build.yml").read_text(encoding="utf-8")
        )
        build_job = workflow["jobs"]["build"]
        step_uses = [step.get("uses", "") for step in build_job["steps"]]
        qemu_idx = next((i for i, u in enumerate(step_uses) if u.startswith("docker/setup-qemu-action@")), -1)
        buildx_idx = next((i for i, u in enumerate(step_uses) if u.startswith("docker/setup-buildx-action@")), -1)
        self.assertGreaterEqual(qemu_idx, 0, "docker-image-build.yml 缺少 docker/setup-qemu-action")
        self.assertLess(qemu_idx, buildx_idx, "setup-qemu-action 必须位于 setup-buildx-action 之前")
        self.assertIn("linux/amd64,linux/arm64", build_job["env"].get("IMAGE_PLATFORMS", ""))

        if shutil.which("docker") is None:
            return
        if subprocess.run(["docker", "buildx", "version"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode != 0:
            return

        base_env = os.environ.copy()
        base_env.pop("IMAGE_PLATFORMS", None)
        bake_cmd = ["docker", "buildx", "bake", "-f", "docker-bake.hcl", "-f", "docker-bake.ci.hcl", "--print", "ci"]

        default_plan = json.loads(subprocess.check_output(bake_cmd, cwd=ROOT, env=base_env, text=True))
        for target_name in ("console-api", "ops-toolbox"):
            self.assertIsNone(default_plan["target"][target_name].get("platforms"))

        multi_env = base_env.copy()
        multi_env["IMAGE_PLATFORMS"] = "linux/amd64,linux/arm64"
        multi_plan = json.loads(subprocess.check_output(bake_cmd, cwd=ROOT, env=multi_env, text=True))
        for target_name in ("console-api", "ops-toolbox"):
            self.assertEqual(["linux/amd64", "linux/arm64"], multi_plan["target"][target_name].get("platforms"))


if __name__ == "__main__":
    unittest.main()
