#!/usr/bin/env bash
# 用途：重置明确指定的本地平台数据库 Flyway 历史记录。
# 用法：在仓库根目录执行 bash scripts/db/reset_platform_flyway_history.sh；参数与前置环境见下方说明及所属 README。
set -euo pipefail

# 清空 batch.flyway_schema_history，重启 batch-orchestrator 或 batch-trigger 后会重新执行迁移并回填历史。
# 默认连接与 batch-orchestrator application-local.yml 一致；可通过环境变量覆盖。

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# shellcheck source=scripts/lib/env-common.sh
source "$ROOT/scripts/lib/env-common.sh"
# shellcheck source=scripts/lib/destructive-ops.sh
source "$ROOT/scripts/lib/destructive-ops.sh"
SQL="${ROOT}/scripts/db/reset_platform_flyway_history.sql"
PGDATABASE="${PGDATABASE:-$PLATFORM_DB}"

CONFIRM=0
CONFIRM_DATABASE=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --yes) CONFIRM=1 ;;
    --confirm-database)
      [[ -n "${2:-}" ]] || { echo "--confirm-database 缺少值" >&2; exit 2; }
      CONFIRM_DATABASE="$2"; shift ;;
    --confirm-database=*) CONFIRM_DATABASE="${1#*=}" ;;
    -h|--help)
      echo "用法: bash scripts/db/reset_platform_flyway_history.sh --yes --confirm-database <db>"
      exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
  shift
done

batch_require_local_host "$PGHOST" || exit $?
case "${PGDATABASE}" in
  *prod*|*staging*|*uat*)
    echo "破坏性操作拒绝执行:禁止对生产/预发布库 (${PGDATABASE}) 重置 Flyway 历史。" >&2
    exit 2 ;;
esac
if [[ "$CONFIRM" != "1" || "$CONFIRM_DATABASE" != "$PGDATABASE" ]]; then
  echo "破坏性操作拒绝执行:请显式传入 --yes --confirm-database '${PGDATABASE}' 确认清空 batch.flyway_schema_history。" >&2
  exit 2
fi

if [[ ! -f "${SQL}" ]]; then
  echo "missing ${SQL}" >&2
  exit 1
fi

echo "Truncating batch.flyway_schema_history on ${PGUSER}@${PGHOST}:${PGPORT}/${PGDATABASE} ..."
psql -v ON_ERROR_STOP=1 -h "${PGHOST}" -p "${PGPORT}" -U "${PGUSER}" -d "${PGDATABASE}" -f "${SQL}"
echo "Done. Start orchestrator (and/or trigger) to re-run Flyway migrations."
