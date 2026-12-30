#!/bin/sh
# 用途：通用应用容器启动入口。
# 用法：由对应容器的 entrypoint/init 配置调用；环境参数见容器配置与下方说明。
# =========================================================================
# entrypoint.sh — 通用应用容器启动入口
#
# 在 exec java 之前做三件事：
#   1. StatefulSet 场景：从 POD_NAME 末尾提取 ordinal，自动注入
#      BATCH_OUTBOX_SHARD_INDEX（仅当该变量未显式设置时）。
#      例：batch-orchestrator-0 → SHARD_INDEX=0
#          batch-orchestrator-1 → SHARD_INDEX=1
#   2. Deployment 场景（POD_NAME 末尾不是数字）：保留原有行为，不做注入。
#   3. JDK 25 AOT Cache（JEP 514/515）：若镜像内置 /app/app.aot 或外部挂载了
#      BATCH_AOT_CACHE_FILE（默认回退 /var/cache/app/app.aot），在未显式禁用
#      （BATCH_AOT_CACHE_ENABLED=false）且 JAVA_OPTS/JAVA_OPTS_EXTRA 未手工指定
#      AOTCache 时，自动以 -XX:AOTMode=auto -XX:AOTCache=<file> 加载（参数不匹配时
#      JVM 自动降级正常启动，不会阻断容器就绪）。
#
# 允许显式覆盖：在 Helm values 里直接设 BATCH_OUTBOX_SHARD_INDEX 即跳过
# 自动推导，兼容旧 Deployment 清单。
# =========================================================================
set -eu

# 保留双栈，同时让 JVM 在 DNS 返回多地址时优先尝试 IPv4。
# 这两个属性必须在 JVM 启动前注入；统一放在入口避免各服务的 compose/Helm 参数漂移。
JVM_NETWORK_OPTS="-Djava.net.preferIPv4Stack=false -Djava.net.preferIPv6Addresses=false"
JAVA_OPTS="${JAVA_OPTS:-} ${JVM_NETWORK_OPTS}"
export JAVA_OPTS

if [ -n "${POD_NAME:-}" ] && [ -z "${BATCH_OUTBOX_SHARD_INDEX:-}" ]; then
  ordinal="${POD_NAME##*-}"
  case "$ordinal" in
    ''|*[!0-9]*)
      # POD_NAME 末尾不是纯数字（Deployment hash 后缀场景），跳过
      :
      ;;
    *)
      export BATCH_OUTBOX_SHARD_INDEX="$ordinal"
      echo "[entrypoint] StatefulSet ordinal detected: POD_NAME=${POD_NAME}, BATCH_OUTBOX_SHARD_INDEX=${BATCH_OUTBOX_SHARD_INDEX}"
      ;;
  esac
fi

# JDK 25 AOT Cache 自动加载（只读加载，不写入根文件系统）。
AOT_OPTS=""
if [ "${BATCH_AOT_CACHE_ENABLED:-true}" = "true" ]; then
  case "${JAVA_OPTS} ${JAVA_OPTS_EXTRA:-}" in
    *-XX:AOTCache*|*-XX:AOTMode=*)
      ;;
    *)
      aot_file="${BATCH_AOT_CACHE_FILE:-}"
      if [ -z "$aot_file" ]; then
        if [ -s /app/app.aot ]; then
          aot_file="/app/app.aot"
        elif [ -s /var/cache/app/app.aot ]; then
          aot_file="/var/cache/app/app.aot"
        fi
      fi
      if [ -n "$aot_file" ] && [ -s "$aot_file" ]; then
        AOT_OPTS="-XX:AOTMode=auto -XX:AOTCache=${aot_file}"
        echo "[entrypoint] JDK 25 AOT cache detected: ${aot_file} (AOTMode=auto)"
      fi
      ;;
  esac
fi

# JAVA_OPTS:全模块共享基础(配 Helm configmap)
# JAVA_OPTS_EXTRA:per-service override(配 Helm 各 service 的 javaOptsExtra,通过
#   deployment env 注入,优先级高于 envFrom-configmap 同名)
# Spring Boot 4 的可执行 jar 通过 Manifest Class-Path 解析同目录 lib/；Dockerfile
# 已将分层 dependencies 软链接到 application/lib，保留层复用且直接遵循 JAR 启动语义。
# shellcheck disable=SC2086
exec java ${JAVA_OPTS} ${JAVA_OPTS_EXTRA:-} ${AOT_OPTS} -jar /app/app.jar
