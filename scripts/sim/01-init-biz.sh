#!/usr/bin/env bash
# 用途：初始化 SIM 业务表、权限与对象存储空间。
# 用法：在仓库根目录执行 bash scripts/sim/01-init-biz.sh；参数与前置环境见下方说明及所属 README。
# =========================================================
# 01-init-biz.sh:模拟器初始化(幂等)
#   1. 在 BUSINESS_DB 配置的业务库应用 scripts/db/business/create_biz_tables.sql(biz.* 业务表)
#   2. OSS 创建 ta/tb/tc 各自的 prefix 路径(共用 batch-dev bucket,文件 prefix 隔离)
#
# 跑前:主 compose 必须已 up(PG / OSS healthy)
# 跑后:可继续 02-start-sim.sh 起 sftp + mockserver
# =========================================================
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
# 统一读取本地环境，业务库名由 BUSINESS_DB / BUSINESS_DB_NAME 管理。
# shellcheck source=../lib/env-common.sh
source "$ROOT/scripts/lib/env-common.sh"

PG_USER="${PG_USER:-$PGUSER}"
OSS_CONTAINER="${OSS_CONTAINER:-${MINIO_CONTAINER:-$BATCH_DEFAULT_OSS_CONTAINER}}"
OSS_AK="${OSS_AK:-${MINIO_AK:-${OSS_ROOT_USER:-${MINIO_ROOT_USER:-$BATCH_S3_ACCESS_KEY}}}}"
OSS_SK="${OSS_SK:-${MINIO_SK:-${OSS_ROOT_PASSWORD:-${MINIO_ROOT_PASSWORD:-$BATCH_S3_SECRET_KEY}}}}"
export OSS_CONTAINER OSS_CLI_ACCESS_KEY="$OSS_AK" OSS_CLI_SECRET_KEY="$OSS_SK"
OSS_CLI_HELPER="$ROOT/scripts/lib/oss-cli.sh"

echo "==> 1/2 应用 biz.* 业务表($BUSINESS_DB 业务库)"
docker exec -i "$PG_CONTAINER" psql -U "$PG_USER" -d "$BUSINESS_DB" \
  < scripts/db/business/create_biz_tables.sql > /tmp/init-biz-tables.log 2>&1
applied=$(docker exec -i "$PG_CONTAINER" psql -X -U "$PG_USER" -d "$BUSINESS_DB" \
  -v ON_ERROR_STOP=1 -q -tA -f /dev/stdin < scripts/local/sql/count-biz-schema-tables.sql)
echo "  biz schema 现有 $applied 张表"

echo "==> 2/2 OSS bucket / prefix 准备"
bash "$OSS_CLI_HELPER" s3api head-bucket --bucket "$OSS_BUCKET" >/dev/null 2>&1 \
  || bash "$OSS_CLI_HELPER" s3api create-bucket --bucket "$OSS_BUCKET" >/dev/null
# 用占位文件提前建好 ta/tb/tc 输出 prefix(channel_config 里的 oss_object_prefix)
for p in "ta/outbound/report" "tb/outbound/statement" "tc/outbound/risk-alert"; do
  echo "init-$(date +%s)" | bash "$OSS_CLI_HELPER" \
    s3 cp - "s3://$OSS_BUCKET/$p/.keep" >/dev/null
done
bash "$OSS_CLI_HELPER" s3 ls "s3://$OSS_BUCKET" --recursive 2>&1 \
  | awk '/\.keep/ && shown < 6 { print; shown++ }'

echo "==> ✅ 初始化完成"
echo "    biz tables: $applied ($BUSINESS_DB)"
echo "    OSS bucket: $OSS_BUCKET(ta/tb/tc prefix 已建)"
