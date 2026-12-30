#!/usr/bin/env bash
# 用途：演练 MinIO 与目标 S3 兼容存储之间的数据迁移。
# 用法：bash scripts/local/s3-compatible-minio-migration.sh <endpoint> <access-key> <secret-key>；仅在明确的隔离目标执行。
set -Eeuo pipefail

TARGET_ENDPOINT="${1:?usage: s3-compatible-minio-migration.sh endpoint access-key secret-key}"
TARGET_ACCESS_KEY="${2:?usage: s3-compatible-minio-migration.sh endpoint access-key secret-key}"
TARGET_SECRET_KEY="${3:?usage: s3-compatible-minio-migration.sh endpoint access-key secret-key}"

for command in mc openssl; do
  if ! command -v "$command" >/dev/null 2>&1; then
    printf 'Missing required command: %s\n' "$command" >&2
    exit 2
  fi
done

# Linux 通常只有 sha256sum，macOS 使用 shasum。
if command -v sha256sum >/dev/null 2>&1; then
  sha256() { sha256sum "$@"; }
elif command -v shasum >/dev/null 2>&1; then
  sha256() { shasum -a 256 "$@"; }
else
  printf 'Missing required command: sha256sum or shasum\n' >&2
  exit 2
fi

# 严格隔离：禁止自动加载本机 .env.local 触碰日常 MinIO 服务；
# 调用方必须显式传入专建隔离源端的 S3_MIGRATION_SOURCE_* 环境变量。
SOURCE_ENDPOINT="${S3_MIGRATION_SOURCE_ENDPOINT:-}"
SOURCE_ACCESS_KEY="${S3_MIGRATION_SOURCE_ACCESS_KEY:-}"
SOURCE_SECRET_KEY="${S3_MIGRATION_SOURCE_SECRET_KEY:-}"
if [[ -z "$SOURCE_ENDPOINT" || -z "$SOURCE_ACCESS_KEY" || -z "$SOURCE_SECRET_KEY" ]]; then
  printf 'Missing explicit isolated source credentials: set S3_MIGRATION_SOURCE_ENDPOINT, S3_MIGRATION_SOURCE_ACCESS_KEY, S3_MIGRATION_SOURCE_SECRET_KEY.\n' >&2
  exit 2
fi

RUN_ID="$(openssl rand -hex 8)"
SOURCE_ALIAS="pocsrc${RUN_ID}"
TARGET_ALIAS="poctgt${RUN_ID}"
SOURCE_BUCKET="s3-poc-src-${RUN_ID}"
TARGET_BUCKET="s3-poc-dst-${RUN_ID}"
WORK_DIR="$(mktemp -d "${TMPDIR:-/tmp}/s3-migration-poc.XXXXXX")"
SOURCE_BUCKET_CREATED=false
TARGET_BUCKET_CREATED=false

cleanup() {
  local status=$?
  trap - EXIT
  if [[ "$SOURCE_BUCKET_CREATED" == true ]]; then
    mc rm --recursive --force "${SOURCE_ALIAS}/${SOURCE_BUCKET}" >/dev/null 2>&1 || true
    mc rb "${SOURCE_ALIAS}/${SOURCE_BUCKET}" >/dev/null 2>&1 || true
  fi
  if [[ "$TARGET_BUCKET_CREATED" == true ]]; then
    mc rm --recursive --force "${TARGET_ALIAS}/${TARGET_BUCKET}" >/dev/null 2>&1 || true
    mc rb "${TARGET_ALIAS}/${TARGET_BUCKET}" >/dev/null 2>&1 || true
  fi
  mc alias rm "$SOURCE_ALIAS" >/dev/null 2>&1 || true
  mc alias rm "$TARGET_ALIAS" >/dev/null 2>&1 || true
  rm -rf "$WORK_DIR"
  exit "$status"
}
trap cleanup EXIT

mc alias set "$SOURCE_ALIAS" "$SOURCE_ENDPOINT" "$SOURCE_ACCESS_KEY" "$SOURCE_SECRET_KEY" >/dev/null
mc alias set "$TARGET_ALIAS" "$TARGET_ENDPOINT" "$TARGET_ACCESS_KEY" "$TARGET_SECRET_KEY" >/dev/null
mc mb "${SOURCE_ALIAS}/${SOURCE_BUCKET}" >/dev/null
SOURCE_BUCKET_CREATED=true
mc mb "${TARGET_ALIAS}/${TARGET_BUCKET}" >/dev/null
TARGET_BUCKET_CREATED=true

mkdir -p "$WORK_DIR/source" "$WORK_DIR/source-download" "$WORK_DIR/target-download"
for size_kib in {1..32}; do
  openssl rand -out "$WORK_DIR/source/object-${size_kib}.bin" "$((size_kib * 1024))"
done

mc cp --recursive "$WORK_DIR/source/" "${SOURCE_ALIAS}/${SOURCE_BUCKET}/" >/dev/null
mc mirror "${SOURCE_ALIAS}/${SOURCE_BUCKET}" "${TARGET_ALIAS}/${TARGET_BUCKET}" >/dev/null
mc cp --recursive "${SOURCE_ALIAS}/${SOURCE_BUCKET}/" "$WORK_DIR/source-download/" >/dev/null
mc cp --recursive "${TARGET_ALIAS}/${TARGET_BUCKET}/" "$WORK_DIR/target-download/" >/dev/null

manifest() {
  (
    cd "$1"
    find . -type f -print | LC_ALL=C sort | while IFS= read -r file; do
      sha256 "$file"
    done
  )
}

manifest "$WORK_DIR/source" >"$WORK_DIR/expected.sha256"
manifest "$WORK_DIR/source-download" >"$WORK_DIR/source.sha256"
manifest "$WORK_DIR/target-download" >"$WORK_DIR/target.sha256"
cmp "$WORK_DIR/expected.sha256" "$WORK_DIR/source.sha256"
cmp "$WORK_DIR/expected.sha256" "$WORK_DIR/target.sha256"
printf 'MinIO migration check passed: objects=32 bytes=589824 sha256=matched endpoint=%s\n' \
  "$TARGET_ENDPOINT"
