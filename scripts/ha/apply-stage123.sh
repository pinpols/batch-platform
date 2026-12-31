#!/usr/bin/env bash
# 用途：且 deploy/ha/*.yaml 的占位符(STORAGE_CLASS 等)已改。幂等:kubectl apply。
# 用法：在仓库根目录执行 bash scripts/ha/apply-stage123.sh；参数与前置环境见下方说明及所属 README。
# ③ 统一 apply 阶段 1-3 CR + 等就绪。前置:install-operators.sh + bootstrap-secrets.sh 已跑,
# 且 deploy/ha/*.yaml 的占位符(STORAGE_CLASS 等)已改。幂等:kubectl apply。
set -euo pipefail
HA_DIR=${HA_DIR:-deploy/ha}
WAIT_TIMEOUT=${WAIT_TIMEOUT:-600s}
log() { echo "[apply-stage123] $*"; }

# 占位符防呆:还残留 STORAGE_CLASS 就停
if grep -rq "STORAGE_CLASS" "$HA_DIR"/*.yaml; then
  echo "❌ $HA_DIR 仍含占位符 STORAGE_CLASS,先按真集群改完再 apply" >&2
  exit 1
fi

log "namespaces"
kubectl apply -f "$HA_DIR/00-namespaces.yaml"

# 阶段1:PG HA(含 PgBouncer)，优先等待 Zalando CRD Ready，缺失/未就绪时回退校验 StatefulSet 滚动状态
log "阶段1 PG"
kubectl apply -f "$HA_DIR/10-postgres-zalando.yaml"
if ! kubectl -n batch-data wait --for=condition=Ready --timeout="$WAIT_TIMEOUT" postgresql/batch-pg 2>/dev/null; then
  kubectl -n batch-data rollout status statefulset/batch-pg --timeout="$WAIT_TIMEOUT"
fi

# 阶段2:Kafka / Valkey / 对象存储(RustFS)，所有就绪检查均保留失败退出码
log "阶段2 Kafka"
kubectl apply -f "$HA_DIR/20-kafka-strimzi.yaml"
kubectl -n kafka wait --for=condition=Ready --timeout="$WAIT_TIMEOUT" kafka/batch-kafka
log "阶段2 Valkey"
kubectl apply -f "$HA_DIR/30-redis-failover.yaml"
log "阶段2 对象存储(RustFS)"
kubectl apply -f "$HA_DIR/40-oss-rustfs.yaml"
kubectl -n oss rollout status statefulset/batch-oss --timeout="$WAIT_TIMEOUT"

log "阶段3 备份:postgres CR 已声明 logicalBackup + WAL→独立 S3;恢复演练见 docs/runbook/backup-and-pitr.md §2"
log "全部 apply 完成。跑 scripts/ha/failover-drill.sh 验证 HA。"
