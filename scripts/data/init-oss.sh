#!/bin/sh
# 用途：初始化 S3 兼容对象存储（OSS）bucket 与基础生命周期策略。
# 用法：在仓库根目录执行 bash scripts/data/init-oss.sh；参数与前置环境见下方说明及所属 README。
# =========================================================
# init-oss.sh - 初始化 S3 兼容对象存储（OSS）bucket
# 说明：
# 1) 等待 S3 兼容对象存储可用后创建批量文件桶和 AI 附件专用桶。
# 2) 生产 / 测试 / 托管对象存储必须显式传入 endpoint、凭据和 bucket；
#    未传时才回退到仓库本地 Compose 默认值。
# 3) 使用标准 AWS CLI（aws s3api / s3），不依赖 MinIO mc。
# =========================================================
# 本地回退端点：http://oss:9000。
# 本地回退 bucket：batch-dev。
#
# 使用方法（显式连接外部或本地端口）：
#   OSS_ROOT_USER=minioadmin OSS_ROOT_PASSWORD=minioadmin123 \
#   OSS_ENDPOINT=http://localhost:19000 \
#     bash scripts/data/init-oss.sh
set -eu

SCRIPT_DIR=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
# shellcheck source=scripts/lib/runtime-defaults.sh
. "$SCRIPT_DIR/../lib/runtime-defaults.sh"

endpoint="${OSS_ENDPOINT:-${MINIO_ENDPOINT:-$BATCH_DEFAULT_OSS_CONTAINER_ENDPOINT}}"
access_key="${OSS_ROOT_USER:-${MINIO_ROOT_USER:-${BATCH_S3_ACCESS_KEY:-$BATCH_DEFAULT_OSS_ACCESS_KEY}}}"
secret_key="${OSS_ROOT_PASSWORD:-${MINIO_ROOT_PASSWORD:-${BATCH_S3_SECRET_KEY:-$BATCH_DEFAULT_OSS_SECRET_KEY}}}"
region="${OSS_REGION:-${BATCH_S3_REGION:-us-east-1}}"
bucket="${OSS_BUCKET:-${MINIO_BUCKET:-$BATCH_DEFAULT_OSS_BUCKET}}"
ai_attachment_bucket="${OSS_AI_ATTACHMENT_BUCKET:-${MINIO_AI_ATTACHMENT_BUCKET:-batch-ai-attachments}}"
lifecycle_apply="${OSS_LIFECYCLE_APPLY_ON_INIT:-${MINIO_LIFECYCLE_APPLY_ON_INIT:-true}}"
lifecycle_env="${OSS_LIFECYCLE_ENVIRONMENT:-${MINIO_LIFECYCLE_ENVIRONMENT:-local}}"

if [ "$bucket" = "$ai_attachment_bucket" ]; then
  echo "AI attachment bucket must differ from batch file bucket" >&2
  exit 1
fi

command -v aws >/dev/null 2>&1 || { echo "aws CLI not found in PATH" >&2; exit 2; }
[ -n "$access_key" ] || { echo "OSS access key is required" >&2; exit 2; }
[ -n "$secret_key" ] || { echo "OSS secret key is required" >&2; exit 2; }

tmp_dir="$(mktemp -d "${TMPDIR:-/tmp}/batch-oss-init.XXXXXX")"
trap 'rm -rf "$tmp_dir"' EXIT
aws_config="${tmp_dir}/aws-config"
cat >"$aws_config" <<EOF
[default]
region = ${region}
s3 =
    addressing_style = path
EOF

oss_aws() {
  AWS_ACCESS_KEY_ID="$access_key" \
  AWS_SECRET_ACCESS_KEY="$secret_key" \
  AWS_DEFAULT_REGION="$region" \
  AWS_CONFIG_FILE="$aws_config" \
  AWS_SHARED_CREDENTIALS_FILE="${tmp_dir}/aws-credentials-empty" \
  AWS_EC2_METADATA_DISABLED=true \
  AWS_REQUEST_CHECKSUM_CALCULATION=when_required \
  AWS_RESPONSE_CHECKSUM_VALIDATION=when_required \
    aws --endpoint-url "$endpoint" "$@"
}

ensure_bucket() {
  target_bucket="$1"
  if ! oss_aws s3api head-bucket --bucket "$target_bucket" >/dev/null 2>&1; then
    oss_aws s3api create-bucket --bucket "$target_bucket" >/dev/null
  fi
}

echo "Waiting for OSS at ${endpoint} ..."
until oss_aws s3api list-buckets >/dev/null 2>&1; do
  sleep 2
done

ensure_bucket "${bucket}"
ensure_bucket "${ai_attachment_bucket}"

if [ "${lifecycle_apply}" = "true" ]; then
  lifecycle_script="${OSS_LIFECYCLE_SCRIPT:-${MINIO_LIFECYCLE_SCRIPT:-/scripts/oss/apply-lifecycle.sh}}"
  if [ ! -x "${lifecycle_script}" ] && [ -x "${SCRIPT_DIR}/../oss/apply-lifecycle.sh" ]; then
    lifecycle_script="${SCRIPT_DIR}/../oss/apply-lifecycle.sh"
  fi
  if [ -x "${lifecycle_script}" ]; then
    OSS_ENDPOINT="${endpoint}" \
    OSS_ROOT_USER="${access_key}" \
    OSS_ROOT_PASSWORD="${secret_key}" \
    OSS_REGION="${region}" \
    OSS_BUCKET="${bucket}" \
    OSS_AI_ATTACHMENT_BUCKET="${ai_attachment_bucket}" \
      "${lifecycle_script}" --environment "${lifecycle_env}" --apply
  else
    echo "OSS lifecycle script not found or not executable: ${lifecycle_script}; skip lifecycle apply"
  fi
fi

echo "OSS buckets ready:"
oss_aws s3 ls
