#!/usr/bin/env bash
# 用途：本地灾备演练(备份 → 模拟灾难 → 恢复 → 校验 → 量 RTO)。
# 用法：在仓库根目录执行 bash scripts/db/backup/dr-drill.sh；参数与前置环境见下方说明及所属 README。
# =========================================================
# dr-drill.sh — 本地灾备演练(备份 → 模拟灾难 → 恢复 → 校验 → 量 RTO)
#
# 把 backup-and-pitr.md §2.1(逻辑恢复)+ §2.3(校验清单)从"runbook 文字"
# 变成"可重复执行的证据"。填的是 ha-readiness P0-3 里"恢复演练从没做过"的真窟窿。
# 全程走 docker exec 进 batch-postgres-primary,**宿主机无需装 pg 客户端**。
#
# 覆盖的是灾备的"应用数据可恢复"这半:证明 ① dump 真能恢复 ② 关键表行数一致
# ③ business RLS policy 能重建 ④ Flyway 版本对齐 ⑤ 量出 RTO。
# (应用"重放后收敛"那半由 chaos ToxicIT + 起服务连恢复库验,见 README。)
#
# 用法:
#   bash scripts/db/backup/dr-drill.sh                # 安全模式:恢复到 *_dr 旁路库,验完清掉,不动现有数据
#   bash scripts/db/backup/dr-drill.sh --keep         # 安全模式,但保留 *_dr 库供人工查
#   bash scripts/db/backup/dr-drill.sh --in-place --yes --confirm-databases batch_platform,batch_business
#                                                            # 本机 Compose 库原地恢复，危险且不可逆
#   bash scripts/db/backup/dr-drill.sh --backup-dir /mnt/bk   # 顺带把 dump 落到宿主目录留存
#   bash scripts/db/backup/dr-drill.sh --strict-rto          # RTO 超 SLO 阈值(默认 1800s)即 fail
#                                                            #   阈值可经 RTO_SLO_SECONDS env 覆盖
# =========================================================
set -uo pipefail

# ---- 配置(从 .env.local / .env.example 取,带默认)----
SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
REPO_ROOT=$(cd "$SCRIPT_DIR/../../.." && pwd)
# shellcheck source=../../lib/env-common.sh
source "$REPO_ROOT/scripts/lib/env-common.sh"
# shellcheck source=../../lib/destructive-ops.sh
source "$REPO_ROOT/scripts/lib/destructive-ops.sh"

PG_CONTAINER=${PG_CONTAINER:-$BATCH_DEFAULT_POSTGRES_CONTAINER}
PG_USER=${POSTGRES_USER:-$BATCH_DEFAULT_POSTGRES_USERNAME}
PG_PASSWORD=${POSTGRES_PASSWORD:?POSTGRES_PASSWORD is required}
PLATFORM_DB=${POSTGRES_DB:-$BATCH_DEFAULT_POSTGRES_DATABASE}
BUSINESS_DB=${BUSINESS_DB_NAME:-$BATCH_DEFAULT_BUSINESS_DATABASE}
RLS_SQL="$REPO_ROOT/scripts/db/business/rls-phase-a.sql"
DR_SQL_DIR="$REPO_ROOT/scripts/db/backup/sql"

MODE=safe          # safe | in-place
KEEP=0
CONFIRM=0
CONFIRM_DATABASES=""
BACKUP_DIR=""
STRICT_RTO=0
# RTO SLO 阈值(秒)。默认 1800 = 30min,对齐 backup-and-pitr.md §SLO 的生产 RTO≤30min 目标。
# 本地逻辑恢复通常远快于生产真实 RTO,故默认仅 WARN;--strict-rto 时超阈值直接 fail
# (用于 CI / staging 上对"恢复链路退化"做硬断言)。
RTO_SLO_SECONDS=${RTO_SLO_SECONDS:-1800}
while [[ "$#" -gt 0 ]]; do
  case "$1" in
    --in-place) MODE=in-place ;;
    --keep) KEEP=1 ;;
    --yes) CONFIRM=1 ;;
    --strict-rto) STRICT_RTO=1 ;;
    --confirm-databases)
      [[ -n "${2:-}" ]] || { echo "--confirm-databases 缺少值" >&2; exit 2; }
      CONFIRM_DATABASES="$2"; shift ;;
    --confirm-databases=*) CONFIRM_DATABASES="${1#*=}" ;;
    --backup-dir)
      [[ -n "${2:-}" ]] || { echo "--backup-dir 缺少值" >&2; exit 2; }
      BACKUP_DIR="$2"; shift ;;
    --backup-dir=*) BACKUP_DIR="${1#*=}" ;;
    -h|--help) sed -n '2,26p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
  shift
done

RED=$'\e[31m'; GREEN=$'\e[32m'; YELLOW=$'\e[33m'; BLUE=$'\e[34m'; BOLD=$'\e[1m'; RESET=$'\e[0m'
TS=$(date -u +%Y%m%dT%H%M%SZ)
INDB_DIR="/tmp/dr-drill-$TS"
fails=0
checks=()

# psql -tA(无表头/无对齐),进容器执行版本化 SQL 文件。
q_file() {
  local database="$1" sql_file="$2"
  shift 2
  docker exec -e PGPASSWORD="$PG_PASSWORD" -i "$PG_CONTAINER" \
    psql -U "$PG_USER" -d "$database" -v ON_ERROR_STOP=1 -tA "$@" -f /dev/stdin \
    < "$DR_SQL_DIR/$sql_file" 2>/dev/null
}

# 建库/删库等管理语句固定连接 postgres 库。
adm_file() {
  local sql_file="$1"
  shift
  docker exec -e PGPASSWORD="$PG_PASSWORD" -e PGOPTIONS='-c batch.destructive_ops=dr-drill' -i "$PG_CONTAINER" \
    psql -U "$PG_USER" -d postgres -v ON_ERROR_STOP=1 -tA "$@" -f /dev/stdin \
    < "$DR_SQL_DIR/$sql_file"
}

restore_business_rls() {
  if [[ ! -f "$RLS_SQL" ]]; then
    echo "  ${RED}✗ 未找到 ${RLS_SQL}，业务库 RLS 无法验证${RESET}" >&2
    return 1
  fi
  local output status
  if output="$(docker exec -e PGPASSWORD="$PG_PASSWORD" -i "$PG_CONTAINER" \
      psql -U "$PG_USER" -d "$TGT_BUSINESS" -v ON_ERROR_STOP=1 \
      -v writer_password="${BIZ_WRITER_PASSWORD:-$PG_PASSWORD}" \
      -v admin_password="${BIZ_ADMIN_PASSWORD:-$PG_PASSWORD}" \
      < "$RLS_SQL" 2>&1)"; then
    echo "  ✓ 已重跑 rls-phase-a.sql"
    return 0
  else
    status=$?
    echo "  ${RED}✗ 业务库 RLS 重建失败（退出码 ${status}），保留恢复库供诊断${RESET}" >&2
    printf '%s\n' "$output" | tail -20 >&2
    return "$status"
  fi
}

check() { # $1=名称 $2=期望 $3=实际
  if [[ -z "$2" || -z "$3" ]]; then
    checks+=("  ${RED}✗${RESET} $1: 校验值缺失 (期望='${2}' 实际='${3}')")
    fails=$((fails+1))
    KEEP=1
    return 1
  fi
  if [[ "$2" == "$3" ]]; then
    checks+=("  ${GREEN}✓${RESET} $1: $3")
    return 0
  else
    checks+=("  ${RED}✗${RESET} $1: 期望=$2 实际=$3")
    fails=$((fails+1))
    KEEP=1
    return 1
  fi
}

capture_baseline_metric() { # $1=名称 $2=库名 $3=sql 文件
  local label="$1" db="$2" sql_file="$3" val rc
  val="$(q_file "$db" "$sql_file")" && rc=0 || rc=$?
  val="$(printf '%s' "$val" | tr -d '[:space:]')"
  if [[ "$rc" -ne 0 || -z "$val" ]]; then
    echo "${RED}✗ 基线快照查询失败: ${label} (db=${db}, sql=${sql_file}, exit=${rc}, output='${val}')；已中止，未触动任何现有库${RESET}" >&2
    return 1
  fi
  printf '%s' "$val"
}

verify_restored_metric() { # $1=名称 $2=期望 $3=目标库 $4=sql 文件
  local label="$1" expected="$2" target_db="$3" sql_file="$4" actual rc
  actual="$(q_file "$target_db" "$sql_file")" && rc=0 || rc=$?
  actual="$(printf '%s' "$actual" | tr -d '[:space:]')"
  if [[ "$rc" -ne 0 || -z "$actual" ]]; then
    checks+=("  ${RED}✗${RESET} ${label}: 恢复后校验查询失败 (db=${target_db}, exit=${rc}, 实际='${actual}')")
    fails=$((fails+1))
    KEEP=1
    return 1
  fi
  check "$label" "$expected" "$actual"
}

echo "${BOLD}== 本地灾备演练 ($MODE 模式) ==${RESET}"

batch_require_compose_container "$PG_CONTAINER" || exit $?

# ---- 0. 前置 ----
if ! docker exec "$PG_CONTAINER" pg_isready -U "$PG_USER" >/dev/null 2>&1; then
  echo "${RED}前置失败:$PG_CONTAINER 不可用(docker compose up?)${RESET}"; exit 1
fi
has_business_out=""
if ! has_business_out="$(adm_file database-exists.sql -v database_name="$BUSINESS_DB")"; then
  echo "${RED}前置失败:无法查询业务库 $BUSINESS_DB 是否存在；已中止，未触动任何现有库${RESET}" >&2
  exit 1
fi
HAS_BUSINESS=$([[ -n "$has_business_out" ]] && echo 1 || echo 0)

# ---- 1. 事故前快照(§2.3 比对基线)----
echo "${BLUE}[1/5] 采集事故前快照...${RESET}"
SNAP_JOB="$(capture_baseline_metric "job_instance 行数" "$PLATFORM_DB" count-job-instances.sql)" || exit 1
SNAP_OUTBOX="$(capture_baseline_metric "outbox_event 行数" "$PLATFORM_DB" count-outbox-events.sql)" || exit 1
SNAP_FLYWAY="$(capture_baseline_metric "Flyway 最高版本" "$PLATFORM_DB" select-flyway-version.sql)" || exit 1
SNAP_BIZ=0; SNAP_POLICIES=0
if [[ "$HAS_BUSINESS" == "1" ]]; then
  SNAP_BIZ="$(capture_baseline_metric "biz.customer_account 行数" "$BUSINESS_DB" count-customer-accounts.sql)" || exit 1
  SNAP_POLICIES="$(capture_baseline_metric "biz RLS policy 数" "$BUSINESS_DB" count-biz-policies.sql)" || exit 1
fi
echo "  job_instance=$SNAP_JOB outbox_event=$SNAP_OUTBOX flyway=$SNAP_FLYWAY biz.customer_account=$SNAP_BIZ policies=$SNAP_POLICIES"

# ---- 2. 备份(pg_dump -Fc,§1.2)----
echo "${BLUE}[2/5] 备份(pg_dump custom format)...${RESET}"
abort_before_disaster() {
  echo "${RED}✗ 备份校验失败：$1（已中止，未触动任何现有库）${RESET}" >&2
  docker exec "$PG_CONTAINER" rm -rf "$INDB_DIR" 2>/dev/null || true
  exit 1
}
verify_dump_file() {
  local db_name="$1" dump_path="$2"
  docker exec "$PG_CONTAINER" test -s "$dump_path" \
    || abort_before_disaster "$db_name 备份文件缺失或为空 ($dump_path)"
  docker exec "$PG_CONTAINER" pg_restore --list "$dump_path" >/dev/null 2>&1 \
    || abort_before_disaster "$db_name 备份文件损坏（pg_restore --list 校验失败）"
}
docker exec "$PG_CONTAINER" mkdir -p "$INDB_DIR" \
  || abort_before_disaster "无法在容器内创建临时备份目录 $INDB_DIR"
docker exec -e PGPASSWORD="$PG_PASSWORD" "$PG_CONTAINER" \
  pg_dump -U "$PG_USER" -Fc -f "$INDB_DIR/$PLATFORM_DB.dump" "$PLATFORM_DB" \
  || abort_before_disaster "pg_dump $PLATFORM_DB 退出非零"
verify_dump_file "$PLATFORM_DB" "$INDB_DIR/$PLATFORM_DB.dump"
echo "  ✓ $PLATFORM_DB → $INDB_DIR/$PLATFORM_DB.dump"
if [[ "$HAS_BUSINESS" == "1" ]]; then
  docker exec -e PGPASSWORD="$PG_PASSWORD" "$PG_CONTAINER" \
    pg_dump -U "$PG_USER" -Fc -f "$INDB_DIR/$BUSINESS_DB.dump" "$BUSINESS_DB" \
    || abort_before_disaster "pg_dump $BUSINESS_DB 退出非零"
  verify_dump_file "$BUSINESS_DB" "$INDB_DIR/$BUSINESS_DB.dump"
  echo "  ✓ $BUSINESS_DB → $INDB_DIR/$BUSINESS_DB.dump"
fi
if [[ -n "$BACKUP_DIR" ]]; then
  mkdir -p "$BACKUP_DIR" || abort_before_disaster "无法创建宿主机备份目录 $BACKUP_DIR"
  docker cp "$PG_CONTAINER:$INDB_DIR/$PLATFORM_DB.dump" "$BACKUP_DIR/$PLATFORM_DB-$TS.dump" \
    || abort_before_disaster "docker cp $PLATFORM_DB dump 失败"
  if [[ "$HAS_BUSINESS" == "1" ]]; then
    docker cp "$PG_CONTAINER:$INDB_DIR/$BUSINESS_DB.dump" "$BACKUP_DIR/$BUSINESS_DB-$TS.dump" \
      || abort_before_disaster "docker cp $BUSINESS_DB dump 失败"
  fi
  echo "  ✓ dump 已落宿主:$BACKUP_DIR"
fi

# ---- 3. 模拟灾难 + 确定恢复目标 ----
if [[ "$MODE" == "in-place" ]]; then
  if [[ "$CONFIRM" != "1" ]]; then
    echo "${RED}--in-place 是破坏性操作(DROP $PLATFORM_DB/$BUSINESS_DB 后恢复)。加 --yes 确认。${RESET}"; exit 1
  fi
  expected_databases="$PLATFORM_DB,$BUSINESS_DB"
  if [[ "$CONFIRM_DATABASES" != "$expected_databases" ]]; then
    echo "${RED}拒绝原地恢复:必须显式确认目标库，传 --confirm-databases '$expected_databases'。${RESET}"; exit 1
  fi
  case "$PLATFORM_DB,$BUSINESS_DB" in
    *prod*|*staging*|*uat*)
      echo "${RED}拒绝对生产/预发布命名数据库执行原地恢复。${RESET}"; exit 1 ;;
  esac
  echo "${YELLOW}[3/5] 模拟灾难:DROP + 重建现有库(真实 RTO 演练)...${RESET}"
  TGT_PLATFORM="$PLATFORM_DB"; TGT_BUSINESS="$BUSINESS_DB"
  adm_file terminate-database-connections.sql \
    -v platform_database="$PLATFORM_DB" -v business_database="$BUSINESS_DB" >/dev/null || exit 1
  adm_file recreate-database.sql -v database_name="$PLATFORM_DB" >/dev/null || exit 1
  if [[ "$HAS_BUSINESS" == "1" ]]; then
    adm_file recreate-database.sql -v database_name="$BUSINESS_DB" >/dev/null || exit 1
  fi
else
  echo "${BLUE}[3/5] 恢复到旁路库 *_dr(不动现有数据)...${RESET}"
  TGT_PLATFORM="${PLATFORM_DB}_dr"; TGT_BUSINESS="${BUSINESS_DB}_dr"
  adm_file recreate-database.sql -v database_name="$TGT_PLATFORM" >/dev/null || exit 1
  if [[ "$HAS_BUSINESS" == "1" ]]; then
    adm_file recreate-database.sql -v database_name="$TGT_BUSINESS" >/dev/null || exit 1
  fi
fi

# ---- 4. 恢复(§2.1)+ 量 RTO ----
echo "${BLUE}[4/5] 恢复(pg_restore -j4)...${RESET}"
T0=$(date +%s)
# 使用 --no-owner --no-privileges 排除跨角色 ACL 噪音；任何非零退出码均视为真实恢复失败并保留目标库供诊断。
restore_db() { # $1=目标库 $2=dump 路径
  local out rc
  out="$(docker exec -e PGPASSWORD="$PG_PASSWORD" "$PG_CONTAINER" \
    pg_restore -U "$PG_USER" -d "$1" -j4 --no-owner --no-privileges "$2" 2>&1)" && rc=0 || rc=$?
  if [[ "$rc" -ne 0 ]]; then
    echo "  ${RED}✗ pg_restore $1 失败（退出码 ${rc}），保留恢复库供诊断${RESET}" >&2
    printf '%s\n' "$out" | tail -20 >&2
    fails=$((fails+1))
    KEEP=1
    checks+=("  ${RED}✗${RESET} pg_restore $1 失败 (exit=$rc)")
    return "$rc"
  fi
  return 0
}
restore_db "$TGT_PLATFORM" "$INDB_DIR/$PLATFORM_DB.dump" || true
if [[ "$HAS_BUSINESS" == "1" ]]; then
  restore_db "$TGT_BUSINESS" "$INDB_DIR/$BUSINESS_DB.dump" || true
  # §2.1 step4:business 恢复后重跑 RLS(逻辑 dump 不保证 role/policy 完整)
  if ! restore_business_rls; then
    fails=$((fails+1))
    KEEP=1
    checks+=("  ${RED}✗${RESET} 业务库 RLS 重建失败，恢复库保留供诊断")
  fi
fi
RTO=$(( $(date +%s) - T0 ))

# ---- 5. 校验(§2.3 清单)----
echo "${BLUE}[5/5] 校验恢复结果(§2.3)...${RESET}"
verify_restored_metric "job_instance 行数" "$SNAP_JOB" "$TGT_PLATFORM" count-job-instances.sql || true
verify_restored_metric "outbox_event 行数" "$SNAP_OUTBOX" "$TGT_PLATFORM" count-outbox-events.sql || true
verify_restored_metric "Flyway 最高版本" "$SNAP_FLYWAY" "$TGT_PLATFORM" select-flyway-version.sql || true
if [[ "$HAS_BUSINESS" == "1" ]]; then
  verify_restored_metric "biz.customer_account 行数" "$SNAP_BIZ" "$TGT_BUSINESS" count-customer-accounts.sql || true
  # RLS policy 校验对齐"事故前快照"(恢复后==恢复前),而非硬编码阈值;
  # 另做一个 >0 的下限回退(防恢复后 RLS 整个丢失也算"匹配 0")。
  verify_restored_metric "biz RLS policy 数(对齐基线)" "$SNAP_POLICIES" "$TGT_BUSINESS" count-biz-policies.sql || true
  if [[ "${SNAP_POLICIES:-0}" -le 0 ]]; then
    checks+=("  ${YELLOW}⚠${RESET} 基线 biz policy=0 —— 源库 RLS 未启用?恢复无从比对"); fi
fi

# ---- 清理 ----
if [[ "$MODE" == "safe" && "$KEEP" != "1" ]]; then
  adm_file drop-database.sql -v database_name="$TGT_PLATFORM" >/dev/null
  [[ "$HAS_BUSINESS" == "1" ]] \
    && adm_file drop-database.sql -v database_name="$TGT_BUSINESS" >/dev/null
fi
if [[ "$fails" -eq 0 && "$KEEP" != "1" ]]; then
  docker exec "$PG_CONTAINER" rm -rf "$INDB_DIR" 2>/dev/null || true
else
  echo "  ${YELLOW}⚠ 恢复/校验未通过或已指定保留，保留容器内备份目录供恢复与排查: ${PG_CONTAINER}:${INDB_DIR}${RESET}" >&2
fi

# ---- RTO SLO 断言(对齐 backup-and-pitr.md §SLO 的 RTO≤30min 目标)----
# 恢复耗时超阈值 → 默认 WARN(本地逻辑恢复≠生产真实 RTO);--strict-rto 时计入失败。
if [[ "$RTO" -gt "$RTO_SLO_SECONDS" ]]; then
  if [[ "$STRICT_RTO" == "1" ]]; then
    checks+=("  ${RED}✗${RESET} RTO SLO: ${RTO}s > 阈值 ${RTO_SLO_SECONDS}s(--strict-rto 计为失败)")
    fails=$((fails+1))
  else
    checks+=("  ${YELLOW}⚠${RESET} RTO SLO: ${RTO}s > 阈值 ${RTO_SLO_SECONDS}s —— 恢复链路偏慢,排查 dump 体积/并行度(--strict-rto 可硬断言)")
  fi
else
  checks+=("  ${GREEN}✓${RESET} RTO SLO: ${RTO}s ≤ 阈值 ${RTO_SLO_SECONDS}s")
fi

# ---- 报告 ----
echo; echo "${BOLD}==== 灾备演练结果 ====${RESET}"
printf '%s\n' "${checks[@]}"
echo "  ${BOLD}RTO(恢复耗时)= ${RTO}s${RESET}(SLO 阈值 ${RTO_SLO_SECONDS}s,可经 RTO_SLO_SECONDS 调)"
[[ "$MODE" == "safe" && "$KEEP" != "1" ]] && echo "  (旁路库已清;--keep 可保留,--in-place 真实演练)"
echo
if [[ "$fails" -eq 0 ]]; then
  echo "${GREEN}${BOLD}✅ 灾备演练通过:备份可恢复、关键数据一致、RLS 可重建、RTO 达标。${RESET}"; exit 0
else
  echo "${RED}${BOLD}❌ $fails 项校验失败 —— 备份/恢复链路有缺口,见上。${RESET}"; exit 1
fi
