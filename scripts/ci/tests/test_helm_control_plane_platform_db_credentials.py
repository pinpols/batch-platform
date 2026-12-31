#!/usr/bin/env python3
# 用途：验证控制面平台库独立凭据的 Helm 渲染：默认沿用共享账号，配置后运行时账号改用独立 Secret，迁移仍用 owner 账号。
# 用法：python3 -m unittest scripts/ci/tests/test_helm_control_plane_platform_db_credentials.py
"""渲染真实 Chart，校验 ARCH-20261103-01 控制面的分账号与回退两种配置，不访问 Kubernetes。"""

from pathlib import Path
import shutil
import subprocess
import unittest

import yaml

ROOT = Path(__file__).resolve().parents[3]
RELEASE = "creds"
CONTROL_PLANE = {
    "console-api": "consoleApi",
    "trigger": "trigger",
    "orchestrator": "orchestrator",
}
MIGRATING = ("trigger", "orchestrator")
RUNTIME_KEYS = ("BATCH_PLATFORM_DB_USERNAME", "BATCH_PLATFORM_DB_PASSWORD")
CONSOLE_KEYS = {
    "BATCH_CONSOLE_PRIMARY_USER": "BATCH_PLATFORM_DB_USERNAME",
    "BATCH_CONSOLE_PRIMARY_PASSWORD": "BATCH_PLATFORM_DB_PASSWORD",
    "BATCH_CONSOLE_REPLICA_USER": "BATCH_PLATFORM_DB_USERNAME",
    "BATCH_CONSOLE_REPLICA_PASSWORD": "BATCH_PLATFORM_DB_PASSWORD",
}
FLYWAY_KEYS = ("BATCH_PLATFORM_FLYWAY_USERNAME", "BATCH_PLATFORM_FLYWAY_PASSWORD")


def render(*overrides: str) -> dict[str, dict[str, dict]]:
    command = ["helm", "template", RELEASE, "helm/batch-platform", "--namespace", RELEASE]
    for override in overrides:
        command += ["--set", override]
    rendered = subprocess.run(command, cwd=ROOT, check=True, capture_output=True, text=True)
    environments = {}
    for document in yaml.safe_load_all(rendered.stdout):
        if not document or document.get("kind") not in ("Deployment", "StatefulSet"):
            continue
        component = document["metadata"]["labels"].get("app.kubernetes.io/component")
        container = document["spec"]["template"]["spec"]["containers"][0]
        environments[component] = {entry["name"]: entry for entry in container.get("env", [])}
    return environments


def secret_ref(entry: dict) -> dict:
    return entry["valueFrom"]["secretKeyRef"]


@unittest.skipUnless(shutil.which("helm"), "需要本地 Helm 才能渲染 Chart")
class HelmControlPlanePlatformDbCredentialsTest(unittest.TestCase):
    def test_default_render_keeps_shared_platform_account(self):
        environments = render()
        for component in CONTROL_PLANE:
            for key in (*RUNTIME_KEYS, *CONSOLE_KEYS, *FLYWAY_KEYS):
                self.assertNotIn(key, environments[component], component)

    def test_each_module_uses_its_own_runtime_secret_and_owner_for_migrations(self):
        overrides = [f"{values}.platformDb.credentialsSecretName={component}-db"
                     for component, values in CONTROL_PLANE.items()]
        environments = render(*overrides)
        for component in CONTROL_PLANE:
            for key in RUNTIME_KEYS:
                self.assertEqual(secret_ref(environments[component][key]),
                                 {"name": f"{component}-db", "key": key}, component)
        for component in MIGRATING:
            environment = environments[component]
            self.assertEqual(environment["BATCH_PLATFORM_FLYWAY_USERNAME"]["valueFrom"]["configMapKeyRef"],
                             {"name": f"{RELEASE}-batch-platform-config", "key": "BATCH_PLATFORM_DB_USERNAME"})
            self.assertEqual(secret_ref(environment["BATCH_PLATFORM_FLYWAY_PASSWORD"]),
                             {"name": f"{RELEASE}-batch-platform-secret", "key": "BATCH_PLATFORM_DB_PASSWORD"})
        console = environments["console-api"]
        for key, source in CONSOLE_KEYS.items():
            self.assertEqual(secret_ref(console[key]), {"name": "console-api-db", "key": source}, key)
        for key in FLYWAY_KEYS:
            self.assertNotIn(key, console, "Console 不执行 Flyway")

    def test_single_module_override_leaves_others_shared(self):
        environments = render("trigger.platformDb.credentialsSecretName=trigger-db")
        self.assertIn("BATCH_PLATFORM_FLYWAY_USERNAME", environments["trigger"])
        for component in set(CONTROL_PLANE) - {"trigger"}:
            for key in (*RUNTIME_KEYS, *FLYWAY_KEYS):
                self.assertNotIn(key, environments[component], component)

    def test_hook_job_mode_decouples_flyway_from_control_plane_pods(self):
        command = [
            "helm", "template", RELEASE, "helm/batch-platform", "--namespace", RELEASE,
            "--set", "dbMigration.mode=hook-job",
            "--set", "dbMigration.ownerCredentialsSecretName=platform-owner-db",
            "--set", "orchestrator.platformDb.credentialsSecretName=orchestrator-db",
            "--set", "trigger.platformDb.credentialsSecretName=trigger-db",
        ]
        rendered = subprocess.run(command, cwd=ROOT, check=True, capture_output=True, text=True)
        jobs = {}
        deployments = {}
        for document in yaml.safe_load_all(rendered.stdout):
            if not document:
                continue
            kind = document.get("kind")
            component = document["metadata"]["labels"].get("app.kubernetes.io/component")
            if kind == "Job":
                jobs[component] = document
            elif kind in ("Deployment", "StatefulSet"):
                container = document["spec"]["template"]["spec"]["containers"][0]
                deployments[component] = {entry["name"]: entry for entry in container.get("env", [])}

        self.assertIn("db-migrate", jobs)
        job = jobs["db-migrate"]
        self.assertEqual(job["metadata"]["annotations"]["helm.sh/hook"], "pre-install,pre-upgrade")
        job_container = job["spec"]["template"]["spec"]["containers"][0]
        self.assertNotIn("envFrom", job_container, "pre-install hook Job 不得依赖非 hook ConfigMap/Secret")
        self.assertIn(
            "io.github.pinpols.batch.orchestrator.BatchFlywayMigrateApplication",
            " ".join(job_container.get("command", [])),
        )
        job_env = {entry["name"]: entry for entry in job_container["env"]}
        self.assertIn("BATCH_PLATFORM_DB_URL", job_env)
        self.assertEqual(job_env["SPRING_FLYWAY_ENABLED"]["value"], "true")
        self.assertEqual(job_env["BATCH_FLYWAY_MODE"]["value"], "migrate")
        self.assertEqual(job_env["SPRING_FLYWAY_BASELINE_ON_MIGRATE"]["value"], "false")
        self.assertIn("lock_timeout=", job_env["PGOPTIONS"]["value"])
        self.assertIn("statement_timeout=", job_env["PGOPTIONS"]["value"])
        self.assertEqual(
            secret_ref(job_env["BATCH_PLATFORM_FLYWAY_USERNAME"]),
            {"name": "platform-owner-db", "key": "BATCH_PLATFORM_DB_USERNAME"},
        )
        self.assertEqual(
            secret_ref(job_env["BATCH_PLATFORM_FLYWAY_PASSWORD"]),
            {"name": "platform-owner-db", "key": "BATCH_PLATFORM_DB_PASSWORD"},
        )

        for component in MIGRATING:
            env = deployments[component]
            self.assertEqual(env["BATCH_FLYWAY_MODE"]["value"], "validate-only", component)
            for key in FLYWAY_KEYS:
                self.assertNotIn(key, env, f"{component} Pod 不应挂载 owner 迁移凭据 {key}")
            for key in RUNTIME_KEYS:
                self.assertEqual(secret_ref(env[key]), {"name": f"{component}-db", "key": key}, component)

    def test_hook_job_is_self_contained_on_fresh_pre_install_without_owner_secret(self):
        # 无 ownerCredentialsSecretName 且无 existingSecretName：渲染 hook-annotated Secret，不引用非 hook ConfigMap/Secret
        command = [
            "helm", "template", RELEASE, "helm/batch-platform", "--namespace", RELEASE,
            "--set", "dbMigration.mode=hook-job",
            "--set", "postgresql.platform.url=jdbc:postgresql://pg.internal:5432/batch_platform",
            "--set", "postgresql.platform.username=batch_owner",
            "--set", "postgresql.platform.password=test-owner-pass",
        ]
        rendered = subprocess.run(command, cwd=ROOT, check=True, capture_output=True, text=True)
        docs = [doc for doc in yaml.safe_load_all(rendered.stdout) if doc]
        jobs = [doc for doc in docs if doc.get("kind") == "Job"]
        self.assertEqual(len(jobs), 1)
        job_container = jobs[0]["spec"]["template"]["spec"]["containers"][0]
        self.assertNotIn("envFrom", job_container)
        job_env = {entry["name"]: entry for entry in job_container["env"]}
        for name, entry in job_env.items():
            self.assertNotIn("configMapKeyRef", entry.get("valueFrom", {}), f"{name} 不得引用非 hook ConfigMap")
        self.assertEqual(job_env["BATCH_PLATFORM_DB_URL"]["value"], "jdbc:postgresql://pg.internal:5432/batch_platform")
        self.assertEqual(job_env["BATCH_PLATFORM_FLYWAY_USERNAME"]["value"], "batch_owner")
        hook_secret_name = f"{RELEASE}-batch-platform-db-migrate-secret"
        self.assertEqual(
            secret_ref(job_env["BATCH_PLATFORM_FLYWAY_PASSWORD"]),
            {"name": hook_secret_name, "key": "BATCH_PLATFORM_DB_PASSWORD"},
        )
        hook_secrets = [
            doc for doc in docs
            if doc.get("kind") == "Secret" and doc["metadata"]["name"] == hook_secret_name
        ]
        self.assertEqual(len(hook_secrets), 1)
        self.assertEqual(hook_secrets[0]["metadata"]["annotations"]["helm.sh/hook"], "pre-install,pre-upgrade")

    def test_hook_job_uses_existing_secret_on_fresh_pre_install(self):
        # 生产常见配置：existingSecretName 已预先存在于集群，不应生成 hook Secret 也不应引用非 hook ConfigMap
        command = [
            "helm", "template", RELEASE, "helm/batch-platform", "--namespace", RELEASE,
            "--set", "dbMigration.mode=hook-job",
            "--set", "security.existingSecretName=batch-platform-runtime",
            "--set", "postgresql.platform.url=jdbc:postgresql://pg.prod:5432/batch_platform",
            "--set", "postgresql.platform.username=batch_user",
        ]
        rendered = subprocess.run(command, cwd=ROOT, check=True, capture_output=True, text=True)
        docs = [doc for doc in yaml.safe_load_all(rendered.stdout) if doc]
        jobs = [doc for doc in docs if doc.get("kind") == "Job"]
        self.assertEqual(len(jobs), 1)
        job_container = jobs[0]["spec"]["template"]["spec"]["containers"][0]
        self.assertNotIn("envFrom", job_container)
        job_env = {entry["name"]: entry for entry in job_container["env"]}
        self.assertEqual(job_env["BATCH_PLATFORM_FLYWAY_USERNAME"]["value"], "batch_user")
        self.assertEqual(
            secret_ref(job_env["BATCH_PLATFORM_FLYWAY_PASSWORD"]),
            {"name": "batch-platform-runtime", "key": "BATCH_PLATFORM_DB_PASSWORD"},
        )
        hook_secrets = [
            doc for doc in docs
            if doc.get("kind") == "Secret" and doc["metadata"]["name"].endswith("-db-migrate-secret")
        ]
        self.assertEqual(hook_secrets, [])


if __name__ == "__main__":
    unittest.main()
