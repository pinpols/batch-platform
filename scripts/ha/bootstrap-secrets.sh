#!/usr/bin/env bash
# 用途：② 凭据 secret 引导。在 apply CR 之前建好,避免弱默认(本仓 prod profile 会拦 minioadmin/弱口令)。
# 用法：在仓库根目录执行 bash scripts/ha/bootstrap-secrets.sh；参数与前置环境见下方说明及所属 README。
# ② 凭据 secret 引导。在 apply CR 之前建好,避免弱默认(本仓 prod profile 会拦 minioadmin/弱口令)。
# 凭据从环境变量读;**不落盘、不进 git**。CI/生产建议用 ExternalSecret/Vault 替代本脚本。
set -euo pipefail

OSS_AK="${OSS_AK:-${MINIO_AK:-}}"
OSS_SK="${OSS_SK:-${MINIO_SK:-}}"
: "${OSS_AK:?需设 OSS_AK（或兼容变量 MINIO_AK）}"
: "${OSS_SK:?需设 OSS_SK（或兼容变量 MINIO_SK）}"
: "${REDIS_PASSWORD:?需设 REDIS_PASSWORD}"
# PG 用户密码由 postgres-operator 自动生成到 Secret(<user>.<cluster>.credentials.postgresql.acid.zalan.do);
# 如需指定可在此建,默认让 operator 生成。

log() { echo "[bootstrap-secrets] $*"; }
kc() { kubectl "$@"; }

# 对象存储（RustFS）root 凭据(供 deploy/ha/40-oss-rustfs.yaml envFrom.secretRef 引用)
kc -n oss create secret generic batch-oss-creds \
  --from-literal=RUSTFS_ACCESS_KEY="$OSS_AK" \
  --from-literal=RUSTFS_SECRET_KEY="$OSS_SK" \
  --dry-run=client -o yaml | kc apply -f -
log "oss creds OK (oss/batch-oss-creds)"

# Valkey 鉴权(redis-operator auth.secretPath 引用)
kc -n redis create secret generic batch-valkey-auth \
  --from-literal=password="$REDIS_PASSWORD" \
  --dry-run=client -o yaml | kc apply -f -
log "redis auth OK (redis/batch-valkey-auth)"

# postgres-operator 访问对象存储（S3）做 WAL/备份的凭据(若用 WAL-G/WAL-E S3)
kc -n postgres-operator create secret generic pg-backup-s3 \
  --from-literal=AWS_ACCESS_KEY_ID="$OSS_AK" \
  --from-literal=AWS_SECRET_ACCESS_KEY="$OSS_SK" \
  --dry-run=client -o yaml | kc apply -f - 2>/dev/null || \
  log "  (pg-backup-s3 命名空间按 operator 实际部署调整)"
log "pg backup s3 creds OK"

log "凭据就绪。可执行 scripts/ha/apply-stage123.sh"
