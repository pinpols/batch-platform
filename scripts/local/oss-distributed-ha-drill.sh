#!/usr/bin/env bash
# 用途：在独立本地 Compose 项目中演练对象存储（RustFS 1.1.0）分布式故障恢复。
# 用法：在仓库根目录执行 bash scripts/local/oss-distributed-ha-drill.sh；参数与前置环境见下方说明及所属 README。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENV_FILE="${COMPOSE_ENV_FILE:-$ROOT/.env.local}"
PROJECT="bfs-oss-ha-drill-$(date -u +%Y%m%d%H%M%S)-$$"
export COMPOSE_PROJECT_NAME="$PROJECT"
BUCKET="ha-drill-$(date -u +%Y%m%d%H%M%S)-$$"
OBJECT="failover/continuity.txt"
BEFORE_MARKER="before-$PROJECT"
AFTER_MARKER="after-$PROJECT"
# shellcheck source=../lib/destructive-ops.sh
source "$ROOT/scripts/lib/destructive-ops.sh"

[[ -f "$ENV_FILE" ]] || { echo "Compose env 文件不存在: $ENV_FILE" >&2; exit 2; }
[[ "$PROJECT" == bfs-oss-ha-drill-* ]] || { echo "拒绝使用非隔离 Compose project" >&2; exit 2; }
batch_require_local_docker_context

compose() {
  docker compose --project-name "$PROJECT" --env-file "$ENV_FILE" \
    -f "$ROOT/docker-compose.oss-ha.yml" "$@"
}

cleanup() {
  local status=$?
  trap - EXIT
  if ((status != 0)); then
    compose logs --no-color >&2 || true
  fi
  compose down --volumes --remove-orphans
  exit "$status"
}
trap cleanup EXIT

ACTIVE_ENDPOINT="http://oss-ha-1:9000"

init_client_config() {
  compose exec -T oss-ha-client sh -ec '
    cat > /tmp/aws-config <<EOF
[default]
region = us-east-1
s3 =
    addressing_style = path
EOF
  '
}

set_endpoint() {
  ACTIVE_ENDPOINT="http://${1}:9000"
}

oss_aws() {
  compose exec -T \
    -e AWS_CONFIG_FILE=/tmp/aws-config \
    -e AWS_SHARED_CREDENTIALS_FILE=/tmp/aws-credentials-empty \
    oss-ha-client aws --endpoint-url "$ACTIVE_ENDPOINT" "$@"
}

wait_for_node() {
  local node="$1" timeout_seconds="$2"
  local deadline=$((SECONDS + timeout_seconds))
  until compose exec -T oss-ha-client curl -fsS \
      "http://${node}:9000/health" >/dev/null 2>&1; do
    ((SECONDS < deadline)) || return 1
    sleep 3
  done
}

wait_for_cluster() {
  local timeout_seconds="$1"
  local deadline=$((SECONDS + timeout_seconds))
  until oss_aws s3api list-buckets >/dev/null 2>&1; do
    ((SECONDS < deadline)) || return 1
    sleep 3
  done
}

write_object() {
  local marker="$1"
  printf '%s' "$marker" | compose exec -T \
    -e AWS_CONFIG_FILE=/tmp/aws-config \
    -e AWS_SHARED_CREDENTIALS_FILE=/tmp/aws-credentials-empty \
    oss-ha-client aws --endpoint-url "$ACTIVE_ENDPOINT" \
      s3 cp - "s3://$BUCKET/$OBJECT" >/dev/null
}

read_object() {
  oss_aws s3 cp "s3://$BUCKET/$OBJECT" - | tr -d '\r'
}

echo "启动隔离 OSS（RustFS）分布式纠删码演练栈: $PROJECT"
compose up -d oss-ha-1 oss-ha-2 oss-ha-3 oss-ha-4 oss-ha-client
init_client_config
wait_for_node oss-ha-1 180 || {
  echo "OSS 初始节点未在 180 秒内就绪" >&2
  exit 1
}
set_endpoint oss-ha-1
wait_for_cluster 180 || {
  echo "OSS 分布式集群未在 180 秒内达到读写 quorum" >&2
  exit 1
}

oss_aws s3api head-bucket --bucket "$BUCKET" >/dev/null 2>&1 \
  || oss_aws s3api create-bucket --bucket "$BUCKET" >/dev/null
write_object "$BEFORE_MARKER"
observed="$(read_object)"
[[ "$observed" == "$BEFORE_MARKER" ]] || {
  echo "节点故障前对象校验失败" >&2
  exit 1
}
echo "4 节点集群已就绪，故障前对象写入与读取通过。停止 oss-ha-1。"

compose stop oss-ha-1 >/dev/null
wait_for_node oss-ha-2 60 || {
  echo "存活节点 oss-ha-2 不可用" >&2
  exit 1
}
set_endpoint oss-ha-2
wait_for_cluster 120 || {
  echo "损失 1 个节点后 OSS 未在 120 秒内恢复读写 quorum" >&2
  exit 1
}
observed="$(read_object)"
[[ "$observed" == "$BEFORE_MARKER" ]] || {
  echo "单节点故障期间原对象不可读或内容不一致" >&2
  exit 1
}
write_object "$AFTER_MARKER"
observed="$(read_object)"
[[ "$observed" == "$AFTER_MARKER" ]] || {
  echo "单节点故障期间新对象写入校验失败" >&2
  exit 1
}
echo "单节点故障期间通过存活节点读写和内容校验。恢复 oss-ha-1。"

compose start oss-ha-1 >/dev/null
wait_for_node oss-ha-1 180 || {
  echo "恢复节点 oss-ha-1 未在 180 秒内重新就绪" >&2
  exit 1
}
set_endpoint oss-ha-1
wait_for_cluster 180 || {
  echo "恢复节点后 OSS 未在 180 秒内恢复读写 quorum" >&2
  exit 1
}
observed="$(read_object)"
[[ "$observed" == "$AFTER_MARKER" ]] || {
  echo "节点恢复后对象内容不一致" >&2
  exit 1
}
write_object "rejoined-$PROJECT"
echo "PASS: OSS 4 节点 EC:2 单节点故障期间读写成功，节点恢复后对象一致且可写。"
echo "演练 project 和专用卷将在退出时删除；project: $PROJECT"
