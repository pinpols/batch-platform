#!/usr/bin/env python3
# 用途：校验 Compose 容器标签、Dockerfile OCI 元数据与不可变镜像摘要基线。
# 用法：在仓库根目录执行 python3 scripts/ci/check-container-governance.py；支持 --root <目录> 供单测调用。
# 扫描域：仓库内 Docker Compose 文件、Dockerfile 与 .env.example 镜像引用
# 独立规则：统一拦截缺失标准容器标签、缺失运行时 OCI 标签、遗留 REDIS_CONTAINER 回退与可变 :latest/:alpine 镜像标签
"""校验 Docker Compose 容器标签、Dockerfile 运行时 OCI LABEL 及不可变镜像摘要规范。"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[2]
GATE_CODE = "CONTAINER_GOVERNANCE"
GATE_NAME = "容器标签、OCI 元数据与镜像摘要治理"

CONTAINER_LABEL_PREFIX = "io.github.pinpols.batch"
LABEL_PREFIX = f"{CONTAINER_LABEL_PREFIX}."
REQUIRED_COMPOSE_LABELS = (
    f"{LABEL_PREFIX}project",
    f"{LABEL_PREFIX}stack",
    f"{LABEL_PREFIX}role",
    f"{LABEL_PREFIX}managed-by",
)
EXPECTED_PROJECT = "batch-platform"
ALLOWED_STACKS = frozenset({"core", "app", "test", "sim", "observability", "ha", "benchmark"})
ALLOWED_ROLES = frozenset({"infra", "init", "app", "observability", "test-double", "toolbox"})
EXPECTED_MANAGED_BY = "compose"

JAVA_LABELS_SOURCE = "batch-test-support/src/main/java/io/github/pinpols/batch/testing/TestContainerLabels.java"
SHELL_DEFAULTS_SOURCE = "scripts/lib/runtime-defaults.sh"
SHELL_LABEL_CONSUMERS = (
    "scripts/local/provision-biz-shard.sh",
    "scripts/local/clean-stale-test-env.sh",
)

# 纯应用叠加层仅覆盖 app.yml 中已定义服务的镜像、环境变量或依赖，校验其服务集合必须已由 app.yml 承载标签。
APP_OVERLAY_FILES = frozenset({
    "deploy/docker/compose/app.deploy.yml",
    "deploy/docker/compose/app.external.deploy.yml",
    "deploy/docker/compose/app-redis-sentinel.yml",
})

REQUIRED_OCI_LABELS = (
    "org.opencontainers.image.title",
    "org.opencontainers.image.description",
    "org.opencontainers.image.source",
    "org.opencontainers.image.revision",
    "org.opencontainers.image.version",
    "org.opencontainers.image.vendor",
    "org.opencontainers.image.licenses",
)
EXPECTED_OCI_VALUES = {
    "org.opencontainers.image.source": "https://github.com/pinpols/batch-platform",
    "org.opencontainers.image.vendor": "pinpols",
    "org.opencontainers.image.licenses": "Apache-2.0",
}

MUTABLE_TAG_NAMES = frozenset({"latest", "alpine"})
DIGEST_RE = re.compile(r"@sha256:[0-9a-f]{64}$")
FROM_RE = re.compile(r"^FROM\s+(?:--platform=\S+\s+)?(?P<image>\S+)(?:\s+AS\s+(?P<alias>\S+))?\s*$", re.I)
LABEL_PAIR_RE = re.compile(r'([A-Za-z0-9._-]+)\s*=\s*(?:"([^"]*)"|\'([^\']*)\'|([^\s\\]+))')
INTERPOLATION_DEFAULT_RE = re.compile(r"\$\{[^:}]+:-([^}]*)\}")
ENV_TAG_LINE_RE = re.compile(r"^\s*([A-Z0-9_]+_IMAGE_TAG)\s*=\s*([^\s#]+)")


class ComposeSafeLoader(yaml.SafeLoader):
    """兼容 Compose `!reset` 等自定义标签的 YAML 安全加载器。"""


def _construct_unknown_tag(loader: yaml.SafeLoader, tag_suffix: str, node: yaml.Node):
    if isinstance(node, yaml.ScalarNode):
        return loader.construct_scalar(node)
    if isinstance(node, yaml.SequenceNode):
        return loader.construct_sequence(node)
    if isinstance(node, yaml.MappingNode):
        return loader.construct_mapping(node)
    return None


ComposeSafeLoader.add_multi_constructor("!", _construct_unknown_tag)


def load_compose_yaml(path: Path) -> dict:
    """加载单个 Compose YAML 文件，空文件返回空字典。"""
    data = yaml.load(path.read_text(encoding="utf-8"), Loader=ComposeSafeLoader)
    return data if isinstance(data, dict) else {}


def discover_compose_files(root: Path) -> list[Path]:
    """发现仓库中受控的全部 Docker Compose 文件。"""
    found: list[Path] = []
    for path in sorted(root.glob("docker-compose*.yml")):
        if path.is_file():
            found.append(path)
    compose_dir = root / "deploy/docker/compose"
    if compose_dir.is_dir():
        for path in sorted(compose_dir.glob("*.yml")):
            if path.is_file():
                found.append(path)
    sim_compose = root / "scripts/sim/compose.yml"
    if sim_compose.is_file():
        found.append(sim_compose)
    return found


def discover_dockerfiles(root: Path) -> list[Path]:
    """发现仓库中全部 Dockerfile 文件。"""
    found: list[Path] = []
    docker_dir = root / "deploy/docker"
    if docker_dir.is_dir():
        for path in sorted(docker_dir.glob("Dockerfile*")):
            if path.is_file():
                found.append(path)
    for path in sorted(root.glob("Dockerfile*")):
        if path.is_file():
            found.append(path)
    return found


def parse_compose_labels(raw_labels: object) -> dict[str, str]:
    """将 Compose mapping 或 KEY=VALUE 列表形式的 labels 统一解析为字典。"""
    if isinstance(raw_labels, dict):
        return {str(k): "" if v is None else str(v) for k, v in raw_labels.items()}
    if isinstance(raw_labels, list):
        parsed: dict[str, str] = {}
        for item in raw_labels:
            text = str(item)
            if "=" in text:
                key, value = text.split("=", 1)
                parsed[key.strip()] = value.strip()
        return parsed
    return {}


def is_mutable_image_reference(image_ref: str) -> str | None:
    """检查单个镜像引用是否使用了未固定 @sha256 摘要的 :latest 或 :alpine 可变标签。"""
    cleaned = image_ref.strip().strip('"').strip("'")
    if not cleaned:
        return None
    if DIGEST_RE.search(cleaned):
        return None
    # 含变量插值时展开 `:-default` 默认值，校验默认值本身不得落入可变标签。
    expanded = cleaned
    while True:
        replaced = INTERPOLATION_DEFAULT_RE.sub(r"\1", expanded)
        if replaced == expanded:
            break
        expanded = replaced
    # 仍含必填或无默认值变量（如 ${IMAGE_TAG:?...} 或 ${POSTGRES_IMAGE_TAG}）时由 .env.example / 部署守卫校验。
    if "${" in expanded:
        return None
    if DIGEST_RE.search(expanded):
        return None
    last_segment = expanded.rsplit("/", 1)[-1]
    if ":" not in last_segment:
        return None
    tag = last_segment.split(":", 1)[1].strip()
    if tag in MUTABLE_TAG_NAMES:
        return f"使用了未固定 @sha256 摘要的可变镜像标签 ':{tag}'（原始引用：{image_ref}）"
    return None


def validate_compose_files(root: Path) -> list[str]:
    """校验全部 Compose 文件的容器标签、镜像摘要与容器名规范。"""
    errors: list[str] = []
    compose_files = discover_compose_files(root)
    if not compose_files:
        return ["未发现任何 Docker Compose 文件"]

    app_compose_path = root / "deploy/docker/compose/app.yml"
    app_services: set[str] = set()
    if app_compose_path.is_file():
        app_doc = load_compose_yaml(app_compose_path)
        if isinstance(app_doc.get("services"), dict):
            app_services = set(app_doc["services"].keys())

    for path in compose_files:
        rel = path.relative_to(root).as_posix()
        raw_text = path.read_text(encoding="utf-8")
        if "${REDIS_CONTAINER" in raw_text:
            errors.append(f"{rel}: 禁止残留旧版 REDIS_CONTAINER 回退，请统一使用 ${{VALKEY_CONTAINER:-batch-valkey}}")

        doc = load_compose_yaml(path)
        services = doc.get("services")
        if not isinstance(services, dict) or not services:
            continue

        is_app_overlay = rel in APP_OVERLAY_FILES
        for service_name, service_cfg in services.items():
            if not isinstance(service_cfg, dict):
                continue

            image_value = service_cfg.get("image")
            if isinstance(image_value, str):
                image_err = is_mutable_image_reference(image_value)
                if image_err:
                    errors.append(f"{rel}:{service_name}: {image_err}")

            if is_app_overlay:
                if service_name not in app_services:
                    errors.append(
                        f"{rel}:{service_name}: 纯应用叠加层包含未在 deploy/docker/compose/app.yml 定义的服务，必须显式声明标准标签"
                    )
                continue

            labels = parse_compose_labels(service_cfg.get("labels"))
            for key in REQUIRED_COMPOSE_LABELS:
                if not labels.get(key):
                    errors.append(f"{rel}:{service_name}: 缺少必需容器标签 '{key}'")

            project = labels.get(f"{LABEL_PREFIX}project")
            if project and project != EXPECTED_PROJECT:
                errors.append(
                    f"{rel}:{service_name}: 标签 '{LABEL_PREFIX}project' 必须为 '{EXPECTED_PROJECT}'，实际为 '{project}'"
                )

            stack = labels.get(f"{LABEL_PREFIX}stack")
            if stack and stack not in ALLOWED_STACKS:
                errors.append(
                    f"{rel}:{service_name}: 标签 '{LABEL_PREFIX}stack' 值 '{stack}' 不在允许集合 {sorted(ALLOWED_STACKS)} 内"
                )

            role = labels.get(f"{LABEL_PREFIX}role")
            if role and role not in ALLOWED_ROLES:
                errors.append(
                    f"{rel}:{service_name}: 标签 '{LABEL_PREFIX}role' 值 '{role}' 不在允许集合 {sorted(ALLOWED_ROLES)} 内"
                )

            managed_by = labels.get(f"{LABEL_PREFIX}managed-by")
            if managed_by and managed_by != EXPECTED_MANAGED_BY:
                errors.append(
                    f"{rel}:{service_name}: 标签 '{LABEL_PREFIX}managed-by' 必须为 '{EXPECTED_MANAGED_BY}'，实际为 '{managed_by}'"
                )

    return errors


def join_dockerfile_lines(text: str) -> list[tuple[int, str]]:
    """合并 Dockerfile 中的反斜杠续行并返回每条逻辑指令的起始行号。"""
    instructions: list[tuple[int, str]] = []
    buffer: list[str] = []
    start_line = 0
    for lineno, raw_line in enumerate(text.splitlines(), 1):
        stripped = raw_line.strip()
        if not buffer:
            if not stripped or stripped.startswith("#"):
                continue
            start_line = lineno
        if stripped.startswith("#") and buffer:
            continue
        if stripped.endswith("\\"):
            buffer.append(stripped[:-1].rstrip())
        else:
            buffer.append(stripped)
            instructions.append((start_line, " ".join(part for part in buffer if part)))
            buffer = []
    if buffer:
        instructions.append((start_line, " ".join(part for part in buffer if part)))
    return instructions


def validate_dockerfiles(root: Path) -> list[str]:
    """校验全部 Dockerfile 运行时阶段的 OCI LABEL 与基础镜像不可变摘要。"""
    errors: list[str] = []
    dockerfiles = discover_dockerfiles(root)
    if not dockerfiles:
        return ["未发现任何 Dockerfile 文件"]

    for path in dockerfiles:
        rel = path.relative_to(root).as_posix()
        instructions = join_dockerfile_lines(path.read_text(encoding="utf-8"))
        stages: list[dict[str, object]] = []
        known_aliases: set[str] = set()

        for lineno, instruction in instructions:
            from_match = FROM_RE.match(instruction)
            if from_match:
                base_image = from_match.group("image")
                alias = from_match.group("alias")
                if alias:
                    known_aliases.add(alias.lower())
                stages.append({
                    "lineno": lineno,
                    "base": base_image,
                    "alias": alias,
                    "labels": {},
                })
                # 跳过内部阶段引用与 scratch，仅对外部基础镜像校验可变标签。
                if base_image.lower() != "scratch" and base_image.lower() not in known_aliases:
                    image_err = is_mutable_image_reference(base_image)
                    if image_err:
                        errors.append(f"{rel}:{lineno}: {image_err}")
                continue

            if re.match(r"^LABEL\s+", instruction, re.I) and stages:
                body = re.sub(r"^LABEL\s+", "", instruction, count=1, flags=re.I)
                stage_labels = stages[-1]["labels"]
                assert isinstance(stage_labels, dict)
                for match in LABEL_PAIR_RE.finditer(body):
                    key = match.group(1)
                    val = next(v for v in match.groups()[1:] if v is not None)
                    stage_labels[key] = val

        if not stages:
            errors.append(f"{rel}: 缺少 FROM 指令")
            continue

        runtime_stage = stages[-1]
        runtime_labels = runtime_stage["labels"]
        assert isinstance(runtime_labels, dict)
        for key in REQUIRED_OCI_LABELS:
            if not runtime_labels.get(key):
                errors.append(f"{rel}: 运行时阶段缺少必需 OCI LABEL '{key}'")
        for key, expected_value in EXPECTED_OCI_VALUES.items():
            actual = runtime_labels.get(key)
            if actual and actual != expected_value:
                errors.append(f"{rel}: OCI LABEL '{key}' 必须为 '{expected_value}'，实际为 '{actual}'")

    return errors


def validate_env_example(root: Path) -> list[str]:
    """校验 .env.example 中不存在未固定摘要的 :latest / :alpine 镜像标签。"""
    env_example = root / ".env.example"
    if not env_example.is_file():
        return []
    errors: list[str] = []
    for lineno, line in enumerate(env_example.read_text(encoding="utf-8").splitlines(), 1):
        match = ENV_TAG_LINE_RE.match(line)
        if not match:
            continue
        key, raw_value = match.group(1), match.group(2).strip().strip('"').strip("'")
        if raw_value in MUTABLE_TAG_NAMES:
            errors.append(
                f".env.example:{lineno}: {key}={raw_value} 使用了未固定 @sha256 摘要的可变镜像标签"
            )
    return errors


def validate_label_prefix_consistency(root: Path) -> list[str]:
    """校验 Java、Shell 默认值及清理脚本统一复用 io.github.pinpols.batch 标签前缀。"""
    errors: list[str] = []

    java_labels = root / JAVA_LABELS_SOURCE
    if java_labels.is_file():
        java_text = java_labels.read_text(encoding="utf-8")
        expected_prefix_decl = f'public static final String PREFIX = "{CONTAINER_LABEL_PREFIX}";'
        if expected_prefix_decl not in java_text:
            errors.append(f"{JAVA_LABELS_SOURCE}: 缺少统一前缀常量声明 `{expected_prefix_decl}`")
        if 'OWNER = PREFIX + ".testcontainers.owner";' not in java_text:
            errors.append(f"{JAVA_LABELS_SOURCE}: OWNER 必须由 PREFIX 派生，避免重复硬编码前缀")
        if 'LOCAL_REUSE = PREFIX + ".testcontainers.reuse";' not in java_text:
            errors.append(f"{JAVA_LABELS_SOURCE}: LOCAL_REUSE 必须由 PREFIX 派生，避免重复硬编码前缀")

    shell_defaults = root / SHELL_DEFAULTS_SOURCE
    if shell_defaults.is_file():
        defaults_text = shell_defaults.read_text(encoding="utf-8")
        for expected_line in (
            f"BATCH_CONTAINER_LABEL_PREFIX={CONTAINER_LABEL_PREFIX}",
            'BATCH_TESTCONTAINERS_OWNER_LABEL="${BATCH_CONTAINER_LABEL_PREFIX}.testcontainers.owner"',
            'BATCH_SIM_PROJECT_LABEL="${BATCH_CONTAINER_LABEL_PREFIX}.sim.project"',
        ):
            if expected_line not in defaults_text:
                errors.append(f"{SHELL_DEFAULTS_SOURCE}: 缺少集中式容器标签定义 `{expected_line}`")

    for consumer_rel in SHELL_LABEL_CONSUMERS:
        consumer_path = root / consumer_rel
        if not consumer_path.is_file():
            continue
        for lineno, line in enumerate(consumer_path.read_text(encoding="utf-8").splitlines(), 1):
            stripped = line.strip()
            if stripped.startswith("#"):
                continue
            if LABEL_PREFIX in stripped:
                errors.append(
                    f"{consumer_rel}:{lineno}: 不得硬编码 '{LABEL_PREFIX}*'，请复用 runtime-defaults.sh 中的标签变量"
                )

    return errors


def validate_repository(root: Path) -> list[str]:
    """执行完整容器标签、前缀一致性、OCI 元数据与不可变镜像摘要校验。"""
    return (
        validate_compose_files(root)
        + validate_dockerfiles(root)
        + validate_env_example(root)
        + validate_label_prefix_consistency(root)
    )


def main() -> int:
    """命令行入口。"""
    parser = argparse.ArgumentParser(description="校验容器标签、OCI 元数据与不可变镜像摘要治理基线")
    parser.add_argument("--root", type=Path, default=ROOT, help="待检查仓库根目录（默认当前仓库）")
    args = parser.parse_args()

    errors = validate_repository(args.root.resolve())
    if errors:
        print(f"❌ 不通过 | code={GATE_CODE} | gate={GATE_NAME} | exit_code=1")
        for error in errors:
            print(f"  - {error}", file=sys.stderr)
        return 1

    print(f"✅ 通过 | code={GATE_CODE} | gate={GATE_NAME}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
