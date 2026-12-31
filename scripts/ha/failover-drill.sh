#!/usr/bin/env bash
# 用途：④ HA 故障演练(混沌):逐组件 kill leader / 滚动重启,断言自动恢复。
# 用法：在仓库根目录执行 bash scripts/ha/failover-drill.sh；参数与前置环境见下方说明及所属 README。
# ④ HA 故障演练(混沌):逐组件 kill leader / 滚动重启,断言自动恢复。
# 这是"HA 真的成立"的证据——把 deploy/ha/README.md 的验证表变成可重复跑的脚本。
# ⚠️ 会真删 pod,**只在非生产/演练集群跑**(prod 演练需变更窗口 + 知会)。
# 用法:bash scripts/ha/failover-drill.sh [pg|kafka|redis|oss|all] \
#   --confirm-context <kubectl-context> --confirm-namespaces batch-data,kafka,redis,oss
set -euo pipefail
TARGET=all
CONFIRM_CONTEXT=""
CONFIRM_NAMESPACES=""
DRILL_POLL_INTERVAL="${DRILL_POLL_INTERVAL:-3}"
DRILL_TIMEOUT_PG="${DRILL_TIMEOUT_PG:-120}"
DRILL_TIMEOUT_KAFKA="${DRILL_TIMEOUT_KAFKA:-180}"
DRILL_TIMEOUT_REDIS="${DRILL_TIMEOUT_REDIS:-120}"
DRILL_TIMEOUT_OSS="${DRILL_TIMEOUT_OSS:-180}"
OSS_S3_ENDPOINT="${OSS_S3_ENDPOINT:-http://batch-oss.oss.svc.cluster.local:9000}"
OSS_S3_BUCKET="${OSS_S3_BUCKET:-batch-files}"

if [[ "$#" -gt 0 && "$1" != -* ]]; then TARGET="$1"; shift; fi
while [[ "$#" -gt 0 ]]; do
  case "$1" in
    --confirm-context)
      [[ -n "${2:-}" ]] || { echo "--confirm-context 缺少值" >&2; exit 2; }
      CONFIRM_CONTEXT="$2"; shift ;;
    --confirm-namespaces)
      [[ -n "${2:-}" ]] || { echo "--confirm-namespaces 缺少值" >&2; exit 2; }
      CONFIRM_NAMESPACES="$2"; shift ;;
    -h|--help)
      sed -n '1,10p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
  shift
done
expected_namespaces="batch-data,kafka,redis,oss"
if [[ "$CONFIRM_CONTEXT" == "" || "$CONFIRM_NAMESPACES" != "$expected_namespaces" ]]; then
  echo "拒绝执行故障注入:需传 --confirm-context <当前 context> --confirm-namespaces '$expected_namespaces'。" >&2
  exit 2
fi
context="$(kubectl config current-context)"
if [[ "$context" != "$CONFIRM_CONTEXT" ]]; then
  echo "拒绝执行故障注入:当前 context=$context，与确认值不一致。" >&2
  exit 2
fi
case "$context" in
  *prod*|*uat*)
    echo "拒绝在生产/预发布 Kubernetes context 执行故障注入: $context" >&2
    exit 2 ;;
esac
PASS=(); FAIL=()
log() { echo "[drill] $*"; }
ok()  { PASS+=("$1"); echo "  ✅ $1"; }
bad() { FAIL+=("$1"); echo "  ❌ $1"; }

# 等待条件，timeout 秒；函数/命令返回 0 即通过。
wait_until() {
  local to="$1"
  shift
  local end=$((SECONDS + to))
  until "$@"; do
    [[ "$SECONDS" -lt "$end" ]] || return 1
    sleep "$DRILL_POLL_INTERVAL"
  done
}

# 校验命名空间下指定标签的全部 Pod 均处于 Running 且 Ready=True；可选校验期望 Pod 数量。
pods_all_running_and_ready() {
  local ns="$1"
  local selector="$2"
  local expected_count="${3:-0}"
  local output
  output="$(kubectl -n "$ns" get pods -l "$selector" \
    -o jsonpath='{range .items[*]}{.metadata.name}{"\t"}{.status.phase}{"\t"}{range .status.conditions[?(@.type=="Ready")]}{.status}{end}{"\n"}{end}' 2>/dev/null)" || return 1
  local count=0
  local name phase ready
  while IFS=$'\t' read -r name phase ready; do
    [[ -n "$name" ]] || continue
    count=$((count + 1))
    if [[ "$phase" != "Running" || "$ready" != "True" ]]; then
      return 1
    fi
  done <<< "$output"
  if [[ "$count" -le 0 ]]; then
    return 1
  fi
  if [[ "$expected_count" -gt 0 && "$count" -ne "$expected_count" ]]; then
    return 1
  fi
  return 0
}

# 校验 StatefulSet 期望副本数 > 0 且 readyReplicas 与之相等，并通过外部变量返回期望副本数。
statefulset_replicas_ready() {
  local ns="$1"
  local name="$2"
  local raw desired ready
  raw="$(kubectl -n "$ns" get statefulset "$name" \
    -o jsonpath='{.spec.replicas}{"\t"}{.status.readyReplicas}{"\n"}' 2>/dev/null)" || return 1
  IFS=$'\t' read -r desired ready <<< "$raw"
  case "${desired:-}" in
    ''|*[!0-9]*) return 1 ;;
  esac
  case "${ready:-}" in
    ''|*[!0-9]*) return 1 ;;
  esac
  if [[ "$desired" -le 0 || "$ready" -ne "$desired" ]]; then
    return 1
  fi
  return 0
}

pg_new_leader_ready() {
  local ns="$1"
  local old_leader="$2"
  local new_leader
  new_leader="$(kubectl -n "$ns" get pods -l application=spilo,spilo-role=master \
    -o jsonpath='{.items[0].metadata.name}' 2>/dev/null)" || return 1
  [[ -n "$new_leader" && "$new_leader" != "$old_leader" ]]
}

redis_pod_ready() {
  local ns="$1"
  pods_all_running_and_ready "$ns" "app.kubernetes.io/component=redis"
}

oss_cluster_ready() {
  local ns="$1"
  local desired
  statefulset_replicas_ready "$ns" "batch-oss" || return 1
  desired="$(kubectl -n "$ns" get statefulset batch-oss -o jsonpath='{.spec.replicas}' 2>/dev/null)" || return 1
  pods_all_running_and_ready "$ns" "app.kubernetes.io/name=batch-oss" "$desired"
}

# 校验 RustFS S3 读写闭环：向固定探测键写入唯一时间戳载荷并读回比对，零删除、零临时文件残留。
oss_verify_s3_rw() {
  local ns="$1"
  command -v aws >/dev/null 2>&1 || {
    echo "  缺少 aws CLI，无法验证 RustFS S3 读写" >&2
    return 1
  }
  local access_key="${AWS_ACCESS_KEY_ID:-}"
  local secret_key="${AWS_SECRET_ACCESS_KEY:-}"
  local region="${AWS_DEFAULT_REGION:-us-east-1}"
  if [[ -z "$access_key" ]]; then
    access_key="$(kubectl -n "$ns" get secret batch-oss-creds -o jsonpath='{.data.RUSTFS_ACCESS_KEY}' 2>/dev/null | base64 -d 2>/dev/null)" || true
  fi
  if [[ -z "$secret_key" ]]; then
    secret_key="$(kubectl -n "$ns" get secret batch-oss-creds -o jsonpath='{.data.RUSTFS_SECRET_KEY}' 2>/dev/null | base64 -d 2>/dev/null)" || true
  fi
  if [[ -z "$access_key" || -z "$secret_key" ]]; then
    echo "  无法获取 RustFS S3 凭据（需设置 AWS_ACCESS_KEY_ID/AWS_SECRET_ACCESS_KEY 或存在 oss/batch-oss-creds）" >&2
    return 1
  fi

  local probe_ts
  probe_ts="$(date +%s)"
  local probe_uri="s3://${OSS_S3_BUCKET}/ha-drill/rustfs-failover-probe.txt"
  local expected_payload="rustfs-failover-drill-${probe_ts}-$$"

  printf '%s' "$expected_payload" | \
    AWS_ACCESS_KEY_ID="$access_key" \
    AWS_SECRET_ACCESS_KEY="$secret_key" \
    AWS_DEFAULT_REGION="$region" \
    aws --endpoint-url "$OSS_S3_ENDPOINT" s3 cp - "$probe_uri" >/dev/null || return 1

  local fetched_payload
  fetched_payload="$(
    AWS_ACCESS_KEY_ID="$access_key" \
    AWS_SECRET_ACCESS_KEY="$secret_key" \
    AWS_DEFAULT_REGION="$region" \
    aws --endpoint-url "$OSS_S3_ENDPOINT" s3 cp "$probe_uri" -
  )" || return 1

  if [[ "$fetched_payload" != "$expected_payload" ]]; then
    echo "  RustFS S3 读回内容与写入不一致" >&2
    return 1
  fi
  return 0
}

drill_pg() {
  log "PG:kill 当前 leader,期望 operator 30-60s 内 promote replica"
  local ns=batch-data
  local leader
  leader=$(kubectl -n "$ns" get pods -l application=spilo,spilo-role=master -o jsonpath='{.items[0].metadata.name}' 2>/dev/null) || true
  [[ -n "${leader:-}" ]] || { bad "PG 找不到 leader(标签按 operator 实际调整)"; return; }
  log "  当前 leader=$leader,删除之"
  kubectl -n "$ns" delete pod "$leader" --wait=false
  if wait_until "$DRILL_TIMEOUT_PG" pg_new_leader_ready "$ns" "$leader"; then
    ok "PG failover:新 leader 已选出(≤${DRILL_TIMEOUT_PG}s)"
  else
    bad "PG failover:${DRILL_TIMEOUT_PG}s 内未选出新 leader"
  fi
}

drill_kafka() {
  log "Kafka:滚动重启 1 broker,期望 ISR 恢复、生产消费不断"
  local ns=kafka
  local pod
  pod=$(kubectl -n "$ns" get pods -l strimzi.io/cluster=batch-kafka -o jsonpath='{.items[0].metadata.name}' 2>/dev/null) || true
  [[ -n "${pod:-}" ]] || { bad "Kafka 找不到 broker pod"; return; }
  kubectl -n "$ns" delete pod "$pod" --wait=false
  if wait_until "$DRILL_TIMEOUT_KAFKA" pods_all_running_and_ready "$ns" "strimzi.io/cluster=batch-kafka"; then
    ok "Kafka:broker 重启后全 Running 且 Ready(ISR 需手工 kafka-topics --describe 复核=3)"
  else
    bad "Kafka:broker 未在 ${DRILL_TIMEOUT_KAFKA}s 内全部 Running 且 Ready"
  fi
}

drill_redis() {
  log "Redis:删 master,期望 Sentinel 选新 master"
  local ns=redis
  # spotahome:master 由 redis pod 承载,sentinel 选主;简化为删一个 redis pod 看自愈
  local pod
  pod=$(kubectl -n "$ns" get pods -l app.kubernetes.io/component=redis -o jsonpath='{.items[0].metadata.name}' 2>/dev/null) || true
  [[ -n "${pod:-}" ]] || { bad "Redis 找不到 redis pod"; return; }
  kubectl -n "$ns" delete pod "$pod" --wait=false
  if wait_until "$DRILL_TIMEOUT_REDIS" redis_pod_ready "$ns"; then
    ok "Redis:pod 自愈 Running 且 Ready(Sentinel 选主需 redis-cli sentinel masters 复核)"
  else
    bad "Redis:${DRILL_TIMEOUT_REDIS}s 内未恢复 Running 且 Ready"
  fi
}

drill_oss() {
  log "OSS(RustFS):删 1 个 server pod,期望纠删码读写不中断、StatefulSet 副本与 Ready 全部恢复"
  local ns=oss
  local pod
  pod=$(kubectl -n "$ns" get pods -l app.kubernetes.io/name=batch-oss -o jsonpath='{.items[0].metadata.name}' 2>/dev/null) || true
  [[ -n "${pod:-}" ]] || { bad "OSS 找不到 server pod"; return; }
  kubectl -n "$ns" delete pod "$pod" --wait=false
  if ! wait_until "$DRILL_TIMEOUT_OSS" oss_cluster_ready "$ns"; then
    bad "OSS(RustFS):${DRILL_TIMEOUT_OSS}s 内 StatefulSet 副本或 Pod Ready 未恢复"
    return
  fi
  if oss_verify_s3_rw "$ns"; then
    ok "OSS(RustFS):server 副本与 Ready 自愈且 S3 读写探测通过"
  else
    bad "OSS(RustFS):副本已恢复但 S3 读写探测失败"
  fi
}

case "$TARGET" in
  pg) drill_pg ;;
  kafka) drill_kafka ;;
  redis) drill_redis ;;
  oss) drill_oss ;;
  all) drill_pg; drill_kafka; drill_redis; drill_oss ;;
  *) echo "用法: $0 [pg|kafka|redis|oss|all]"; exit 1 ;;
esac

echo ""; echo "===== 演练结果 ====="
printf '通过 %d:%s\n' "${#PASS[@]}" "${PASS[*]:-}"
printf '失败 %d:%s\n' "${#FAIL[@]}" "${FAIL[*]:-}"
[[ ${#FAIL[@]} -eq 0 ]] || { echo "有失败项,HA 未达标"; exit 1; }
echo "全部通过。注:应用侧零中断需配合真实流量观测(本脚本只验基础件自愈与 S3 读写闭环)。"
