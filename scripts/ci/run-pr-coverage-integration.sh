#!/usr/bin/env bash
# 用途：按 PR 并行分片运行已验证的业务集成测试并追加覆盖数据。
# 用法：bash scripts/ci/run-pr-coverage-integration.sh <a|a-extra|b1|b2-workers|b2-console|b2-console-extra> [--list]。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"
shard="${1:?需要指定覆盖率分片}"
mode="${2:-}"
if [[ -n "$mode" && "$mode" != "--list" ]]; then
  echo "不支持的参数: $mode" >&2
  exit 2
fi

scheduled_tests=""

run_group() {
  local module="$1" tests="$2"
  if [[ -n "$scheduled_tests" ]]; then
    scheduled_tests="${scheduled_tests},${tests}"
  else
    scheduled_tests="$tests"
  fi
  if [[ "$mode" == "--list" ]]; then
    printf '%s\t%s\n' "$module" "$tests"
    return
  fi
  bash "$ROOT/scripts/ci/run-maven-with-resolution-retry.sh" -- \
    ./mvnw -ntp test -pl "$module" "-Dtest=$tests" -DskipITs=true \
    -Djacoco.append=true -Dspotless.check.skip=true -Dpmd.skip=true -B
}

case "$shard" in
  a)
    run_group batch-orchestrator 'WaitingLaunchIdentityIntegrationTest,JobLaunchToFinishLifecycleIntegrationTest,PartitionJoinPromotionIntegrationTest,WorkflowRunResumeRecoveryIntegrationTest'
    run_group batch-orchestrator 'FileGovernanceStaleSweepIntegrationTest,WorkflowFrozenPartitionPlanIntegrationTest,CrossDayDependencyReconcilerIntegrationTest,JobTypeOutboxChainIntegrationTest,ConcurrentTaskFinishIntegrationTest,WorkflowReplayApprovalDecisionIntegrationTest'
    run_group batch-worker/core 'PlatformFileRecordRepositoryIntegrationTest'
    ;;
  a-extra)
    run_group batch-orchestrator 'JobNodeDispatchIntegrationTest,LocalFlywayPlatformMigrationsIntegrationTest'
    run_group batch-orchestrator 'JobRetryFlowIntegrationTest,ConcurrentTaskClaimIntegrationTest,TriggerLaunchRecoveryIdentityIntegrationTest,CompensationFailureRecoveryIntegrationTest'
    run_group batch-orchestrator 'ArchiveColdStorageIntegrationTest,JobMonitoringAlertEmissionRecoveryIntegrationTest,FileErrorRecordIntegrationTest,JobTerminalOutboxIntegrationTest,BatchDayWaitingLaunchReferenceIntegrationTest'
    run_group batch-orchestrator 'CountContinuityOutboxIntegrationTest,JobSlaSchedulerRecoveryIntegrationTest,FileTemplateSnapshotCaptureIntegrationTest,OutboxPublishIntegrationTest,FileArrivalGroupBacklogIntegrationTest,FileGovernanceIntegrationTest#shouldProtectIngressAndManifestWithoutStarvingOrdinaryOrphans+shouldRetryFailedReconcilePageBeforeAdvancing+shouldRevisitEarlierOrphansWhileObjectsKeepArriving,FileArrivalPatternIntegrationTest#shouldWaitForScannerAcceptanceOfExistingReconciledFileInOwnedScope+shouldMatchTrustedChannelWithinTenant+shouldRejectUnverifiedSourceTypeWhenChannelCodeSpecified'
    ;;
  b1)
    run_group batch-trigger 'ScheduledOccurrenceMapperIntegrationTest,QuartzMisfireRecoveryIntegrationTest,TriggerServiceIntegrationTest,ExternalEventApiKeyHttpIntegrationTest,TriggerAsyncLaunchIntegrationTest'
    run_group batch-trigger 'QuartzMisfireApplicationRestartIntegrationTest,TriggerDedupRequiresNewIntegrationTest,QuartzLaunchJobIntegrationTest,MisfireHandlerIntegrationTest,TriggerRequestSettlementFenceMapperIntegrationTest,TriggerOutboxClaimFenceMapperIntegrationTest'
    run_group batch-worker/process 'SqlTransformComputePluginIntegrationTest,ProcessStagingMapperIntegrationTest,PlatformProcessInvocationFenceIntegrationTest,ProcessStagingCrossDatabaseCleanupRecoveryIntegrationTest,ProcessStageSkipCrashResumeIntegrationTest'
    run_group batch-worker/dispatch 'DispatchChannelHealthServiceIntegrationTest'
    run_group batch-worker/dispatch 'DispatchExternalChannelIntegrationTest,FileDispatchMapperTenantReferenceIntegrationTest,DispatchSecretVersionMapperIntegrationTest'
    ;;
  b2-workers)
    run_group batch-worker/import 'ImportIngressScannerIntegrationTest,JdbcMappedImportCopyIntegrationTest,JdbcMappedImportCompensatorIntegrationTest,ImportDryRunBadRecordIntegrationTest,PreprocessStepObjectLoadIntegrationTest,LoadStepCheckpointCrashResumeIntegrationTest'
    run_group batch-worker/export 'ExportPartitionMixedFallbackIntegrationTest,GenerateDryRunSqlIntegrationTest'
    run_group batch-worker/export 'ExportKeysetRangeIT,ExportPartitionSliceIT'
    run_group batch-worker/atomic 'BatchWorkerAtomicApplicationIntegrationTest'
    ;;
  b2-console)
    run_group batch-console-api 'WorkflowDefinitionWriteContractIntegrationTest,WorkflowCreateVersionSnapshotIntegrationTest'
    run_group batch-console-api 'ConsoleBatchDayCatchUpHttpIntegrationTest,BatchDayCatchUpOperationSchemaIntegrationTest,ConsolePendingCatchUpQueryIntegrationTest,PendingCatchUpApprovalPagingIntegrationTest,ApprovalCommandQueryIntegrationTest'
    run_group batch-console-api 'JobPushDeliveryIntegrationTest,JobPushIntakeIntegrationTest,TerminalNotificationRecoveryIntegrationTest,WorkflowTerminalNotificationIntegrationTest,JobWorkflowSlaAlertDeliveryIntegrationTest,TerminalNotificationArchiveIntegrationTest'
    ;;
  b2-console-extra)
    run_group batch-console-api 'ConsoleFileRecordDetailSecurityIntegrationTest,FileJobAssociationQueryIntegrationTest,JobInstanceQueryIntegrationTest,ConsoleRetryScheduleQueryIntegrationTest,DeadLetterQueryIntegrationTest,FileBusinessDateQueryIntegrationTest,OpsCursorOrderIntegrationTest'
    run_group batch-console-api 'AuditLogEndToEndIntegrationTest,OperationAuditCursorHttpIntegrationTest,ConfigSyncAuditRecoveryIntegrationTest,ConsoleAiAuditServiceIntegrationTest,WorkflowConfigApprovalHttpIntegrationTest,ConsoleRealtimeReplayStoreIntegrationTest,WorkflowSensorErrorReadIntegrationTest,NotificationDeliveryTypedMapperIntegrationTest'
    run_group batch-console-api 'OutboxDeliveryTopicFilterIntegrationTest,OutboxRetryEventTypeIntegrationTest,OutboxDeliveryErrorRedactionIntegrationTest,AlertEventActionIntegrationTest,AlertEventIntegrationTest,BatchDayMapperIntegrationTest,DailyProgressMapperIntegrationTest,ExecutionCursorOrderIntegrationTest,ConsoleAtomicTaskConfigMutationIntegrationTest'
    ;;
  *)
    echo "未知的覆盖率分片: $shard" >&2
    exit 2
    ;;
esac

# L2/L3 风险升档或数据库/Mapper 变更时，按变更范围自动追加迁移与 Mapper 集成测试，防止 PR 阶段漏跑 IT。
# 必须先捕获输出并显式传递退出码（避免进程替换 `< <(...)` 吞没选择器异常退出码导致假绿）。
if [[ "${CHANGE_RISK_TIER:-}" == "L2" || "${CHANGE_RISK_TIER:-}" == "L3" || "${DB_CONTRACT_REQUIRED:-false}" == "true" ]]; then
  selector_script="${HIGH_RISK_IT_SELECTOR:-$ROOT/scripts/ci/select-high-risk-integration-tests.py}"
  extra_output="$(
    python3 "$selector_script" \
      --shard "$shard" \
      --risk-tier "${CHANGE_RISK_TIER:-}" \
      --db-contract-required "${DB_CONTRACT_REQUIRED:-false}" \
      --base "${BASE_SHA:-}" \
      --head "${HEAD_SHA:-}" \
      --already-scheduled "$scheduled_tests"
  )"
  if [[ -n "$extra_output" ]]; then
    while IFS=$'\t' read -r extra_module extra_tests; do
      [[ -n "${extra_module:-}" && -n "${extra_tests:-}" ]] || continue
      echo "[high-risk-it] shard=${shard} module=${extra_module} extra=${extra_tests}"
      run_group "$extra_module" "$extra_tests"
    done <<< "$extra_output"
  fi
fi
