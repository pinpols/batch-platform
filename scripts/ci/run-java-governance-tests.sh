#!/usr/bin/env bash
# 用途：Java 架构与约定检查。
# 用法：在仓库根目录执行 bash scripts/ci/run-java-governance-tests.sh；参数与前置环境见下方说明及所属 README。
# Java 架构/约定守卫统一入口：供本地 pre-push 与 PR/Full/Staging Gate 共用。
set -euo pipefail

ROOT="$(git rev-parse --show-toplevel 2>/dev/null)"
cd "$ROOT"

MODULES="$(python3 scripts/ci/check-java-governance-test-coverage.py --print-modules)"
# 本地重推同一提交时复用编译产物，测试报告仍须由本轮生成。
MVN_GOALS=(clean test)
report_options=(--verify-reports)
if [[ "${BATCH_GOVERNANCE_LOCAL:-0}" == "1" ]]; then
  # 本地 pre-push 排除 E2E/容器模块；PR、Full、Staging 等在线门禁仍使用完整模块清单。
  # 若未触及公共上游模块（根 pom / batch-common / batch-test-support / batch-worker/core），
  # 仅执行本次改动命中的模块治理守卫以缩短本地 push 耗时；云端 Unit & IT / 08 始终跑全量兜底。
  # 报告校验沿用同一排除范围，避免把未执行的模块误判为漏跑。
  ALL_LOCAL_MODULES="$(printf '%s' "$MODULES" | tr ',' '\n' | grep -v '^batch-e2e-tests$' || true)"
  MODULES="$(printf '%s\n' "$ALL_LOCAL_MODULES" | paste -sd, -)"
  report_options+=(--exclude-module batch-e2e-tests)
  if [[ -n "${BATCH_GOVERNANCE_CHANGED_FILES:-}" && "${BATCH_GOVERNANCE_FULL_LOCAL:-0}" != "1" ]]; then
    CHANGED_MAVEN_MODULES="$(python3 scripts/ci/select-pre-push-maven-modules.py <<< "$BATCH_GOVERNANCE_CHANGED_FILES" || true)"
    if [[ -n "$CHANGED_MAVEN_MODULES" && "$CHANGED_MAVEN_MODULES" != "." ]] \
      && ! grep -qxE 'batch-common|batch-test-support|batch-worker/core' <<< "$CHANGED_MAVEN_MODULES"; then
      SCOPED_MODULES=""
      while IFS= read -r mod; do
        [[ -z "$mod" ]] && continue
        if grep -qxF "$mod" <<< "$CHANGED_MAVEN_MODULES"; then
          SCOPED_MODULES+="${SCOPED_MODULES:+,}$mod"
        else
          report_options+=(--exclude-module "$mod")
        fi
      done <<< "$ALL_LOCAL_MODULES"
      if [[ -z "$SCOPED_MODULES" ]]; then
        printf 'Java 治理测试（本地增量）：本次改动未命中需本地运行的治理模块（云端 Unit & IT / 08 仍全量兜底）\n'
        exit 0
      fi
      MODULES="$SCOPED_MODULES"
    fi
  fi
fi
printf 'Java 治理测试 Maven 模块：%s\n' "$MODULES"
if [[ "${BATCH_GOVERNANCE_INCREMENTAL:-0}" == "1" ]]; then
  MVN_GOALS=(test)
  report_options+=(--reports-after-ns "$(python3 -c 'import time; print(time.time_ns())')")
fi
bash scripts/ci/run-maven-with-resolution-retry.sh -- ./mvnw "${MVN_GOALS[@]}" -pl "$MODULES" -am \
  -Dtest='*ArchTest,*ConventionTest' \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dspotless.check.skip=true -Dpmd.skip=true -fae -B
python3 scripts/ci/check-java-governance-test-coverage.py "${report_options[@]}"
