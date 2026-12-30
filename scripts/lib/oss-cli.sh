#!/usr/bin/env bash
# 用途：使用固定版本的 AWS CLI 容器访问 S3 兼容对象存储；不依赖服务端内置 CLI 或 bitnamilegacy/minio。
# 用法：在仓库根目录执行 bash scripts/lib/oss-cli.sh <aws 子命令与参数...>；如 bash scripts/lib/oss-cli.sh s3 ls。
# 本工具仅通过 Docker 运行，与 scripts/sim 的执行方式保持一致。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
# shellcheck source=env-common.sh
source "$ROOT/scripts/lib/env-common.sh"

OSS_CONTAINER="${OSS_CONTAINER:-${MINIO_CONTAINER:-$BATCH_DEFAULT_OSS_CONTAINER}}"
OSS_CLI_IMAGE_REPOSITORY="${OSS_CLI_IMAGE_REPOSITORY:-amazon/aws-cli}"
OSS_CLI_IMAGE_TAG="${OSS_CLI_IMAGE_TAG:-2.44.10}"
OSS_CLI_ENDPOINT="${OSS_CLI_ENDPOINT:-${MINIO_MC_ENDPOINT:-$BATCH_DEFAULT_OSS_CONTAINER_ENDPOINT}}"
OSS_CLI_REGION="${OSS_CLI_REGION:-${BATCH_S3_REGION:-us-east-1}}"
OSS_CLI_ACCESS_KEY="${OSS_CLI_ACCESS_KEY:-${MINIO_MC_ACCESS_KEY:-${BATCH_S3_ACCESS_KEY:-${OSS_ROOT_USER:-${MINIO_ROOT_USER:-}}}}}"
OSS_CLI_SECRET_KEY="${OSS_CLI_SECRET_KEY:-${MINIO_MC_SECRET_KEY:-${BATCH_S3_SECRET_KEY:-${OSS_ROOT_PASSWORD:-${MINIO_ROOT_PASSWORD:-}}}}}"

if [[ -z "${OSS_CLI_NETWORK:-}" ]]; then
  OSS_CLI_NETWORK="${MINIO_MC_NETWORK:-}"
fi
if [[ -z "${OSS_CLI_NETWORK:-}" ]]; then
  OSS_CLI_NETWORK="$(docker inspect -f '{{range $name, $network := .NetworkSettings.Networks}}{{println $name}}{{end}}' \
    "$OSS_CONTAINER" 2>/dev/null | head -n 1 || true)"
fi
OSS_CLI_NETWORK="${OSS_CLI_NETWORK:-${COMPOSE_PROJECT_NAME:-batch-platform}_batch-network}"

if [[ -z "$OSS_CLI_ACCESS_KEY" || -z "$OSS_CLI_SECRET_KEY" ]]; then
  echo "OSS CLI credentials are not configured" >&2
  exit 2
fi

exec docker run --rm -i \
  --user 10001:10001 \
  --network "$OSS_CLI_NETWORK" \
  -e HOME=/tmp \
  -e "AWS_ACCESS_KEY_ID=$OSS_CLI_ACCESS_KEY" \
  -e "AWS_SECRET_ACCESS_KEY=$OSS_CLI_SECRET_KEY" \
  -e "AWS_DEFAULT_REGION=$OSS_CLI_REGION" \
  -e AWS_EC2_METADATA_DISABLED=true \
  -e AWS_REQUEST_CHECKSUM_CALCULATION=when_required \
  -e AWS_RESPONSE_CHECKSUM_VALIDATION=when_required \
  -e "OSS_CLI_ENDPOINT=$OSS_CLI_ENDPOINT" \
  -e "OSS_CLI_REGION=$OSS_CLI_REGION" \
  --entrypoint /bin/sh \
  "$OSS_CLI_IMAGE_REPOSITORY:$OSS_CLI_IMAGE_TAG" \
  -c 'set -eu
      cfg=/tmp/oss-aws-config
      printf "[default]\nregion = %s\ns3 =\n    addressing_style = path\n" "$OSS_CLI_REGION" > "$cfg"
      export AWS_CONFIG_FILE="$cfg"
      export AWS_SHARED_CREDENTIALS_FILE=/tmp/oss-aws-credentials-empty
      exec aws --endpoint-url "$OSS_CLI_ENDPOINT" "$@"' \
  sh "$@"
