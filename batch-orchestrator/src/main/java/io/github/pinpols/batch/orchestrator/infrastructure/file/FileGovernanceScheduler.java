package io.github.pinpols.batch.orchestrator.infrastructure.file;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.AuditLogConstants;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.config.FileGovernanceProperties;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileArrivalGroupDecisionPolicy.ArrivalGroupEvaluation;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileArrivalGroupDecisionPolicy.ArrivalGroupKey;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileArrivalGroupDecisionPolicy.BundleLaunchTransition;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.FileGovernanceMetricsCacheService;
import io.micrometer.core.instrument.MeterRegistry;

import jakarta.annotation.PostConstruct;

@Slf4j
@Service
/** 共享文件治理实现。具体的 @Scheduled 包装类委托到此处， 使每个任务可以独立演进，避免将无关的扫描耦合到同一个调度器 Bean 中。 */
public class FileGovernanceScheduler {

    // ── duplicate literal constants ─────────────────────────────────────────
    private static final String SCHEDULER_NAME = "file-governance-scheduler";
    private static final String STATUS_TIMEOUT = FileArrivalGroupDecisionPolicy.STATUS_TIMEOUT;
    private static final String STATUS_TRIGGERED = FileArrivalGroupDecisionPolicy.STATUS_TRIGGERED;
    private static final String STATUS_WAITING_ARRIVAL = FileArrivalGroupDecisionPolicy.STATUS_WAITING_ARRIVAL;
    private static final String STATUS_WAITING_MANUAL_CONFIRM =
            FileArrivalGroupDecisionPolicy.STATUS_WAITING_MANUAL_CONFIRM;

    private record ArrivalGroupUpdateState(String arrivalState, String reason, Instant now) {}

    private record ArrivalGroupUpdateFiles(
            List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles,
            Set<String> requiredFiles,
            Set<String> missingFiles) {}

    private record ArrivalGroupUpdateContext(
            ArrivalGroupKey key, ArrivalGroupUpdateState state, ArrivalGroupUpdateFiles files) {}

    private final FileGovernanceRepository fileGovernanceRepository;
    private final FileGovernanceProperties properties;
    private final FileGovernanceMetricsCacheService metricsCacheService;
    private final MeterRegistry meterRegistry;

    /** ADR-046:到达组满足条件时,若该组是文件束则发起 BUNDLE_* launch。 */
    private final BundleArrivalLauncher bundleArrivalLauncher;

    private final FileGovernanceStorageMaintenance storageMaintenance;

    private final AtomicLong arrivalDelayViolations = new AtomicLong();
    private final AtomicLong arrivalDelayMaxSeconds = new AtomicLong();
    private final AtomicLong arrivalGroupWaitingCount = new AtomicLong();
    private final AtomicLong arrivalGroupOldestWaitSeconds = new AtomicLong();
    private final AtomicLong arrivalGroupTriggeredCount = new AtomicLong();
    private final AtomicLong arrivalGroupTimeoutCount = new AtomicLong();
    private final AtomicLong processingDelayViolations = new AtomicLong();
    private final AtomicLong processingDelayMaxSeconds = new AtomicLong();

    public FileGovernanceScheduler(
            FileGovernanceRepository fileGovernanceRepository,
            S3GovernanceStorage s3GovernanceStorage,
            FileGovernanceProperties properties,
            FileGovernanceMetricsCacheService metricsCacheService,
            MeterRegistry meterRegistry,
            BundleArrivalLauncher bundleArrivalLauncher) {
        this.fileGovernanceRepository = fileGovernanceRepository;
        this.properties = properties;
        this.metricsCacheService = metricsCacheService;
        this.meterRegistry = meterRegistry;
        this.bundleArrivalLauncher = bundleArrivalLauncher;
        this.storageMaintenance =
                new FileGovernanceStorageMaintenance(fileGovernanceRepository, s3GovernanceStorage, properties);
    }

    @PostConstruct
    void initializeMeters() {
        meterRegistry.gauge("batch.file.arrival.delay.violations", arrivalDelayViolations);
        meterRegistry.gauge("batch.file.arrival.delay.max.seconds", arrivalDelayMaxSeconds);
        meterRegistry.gauge("batch.file.arrival.group.waiting.count", arrivalGroupWaitingCount);
        meterRegistry.gauge("batch.file.arrival.group.oldest_wait.seconds", arrivalGroupOldestWaitSeconds);
        meterRegistry.gauge("batch.file.arrival.group.triggered.count", arrivalGroupTriggeredCount);
        meterRegistry.gauge("batch.file.arrival.group.timeout.count", arrivalGroupTimeoutCount);
        meterRegistry.gauge("batch.pipeline.processing.delay.violations", processingDelayViolations);
        meterRegistry.gauge("batch.pipeline.processing.delay.max.seconds", processingDelayMaxSeconds);
    }

    /** 文件治理指标由中心定时收敛，先保证延迟可见，再谈更复杂的告警策略。 */
    public void collectLatencyMetrics() {
        if (!properties.getLatency().isEnabled()) {
            return;
        }
        String tenantId = properties.getReconcile().getDefaultTenantId();
        sweepStaleRunningPipelines(tenantId);
        FileGovernanceLatencyMetrics metrics = metricsCacheService.compute(
                tenantId,
                properties.getLatency().getArrivalDelayThresholdSeconds(),
                properties.getLatency().getProcessingDelayThresholdSeconds(),
                properties.getLatency().getProcessingDelayMaxAgeSeconds(),
                properties.getLatency().getSampleSize());
        publishLatencyMetrics(tenantId, metrics);
    }

    private void publishLatencyMetrics(String tenantId, FileGovernanceLatencyMetrics metrics) {
        long arrivalCount = metrics.arrivalDelayViolations();
        long arrivalMax = metrics.maxArrivalDelaySeconds();
        long processingCount = metrics.processingDelayViolations();
        long processingMax = metrics.maxProcessingDelaySeconds();
        arrivalDelayViolations.set(arrivalCount);
        arrivalDelayMaxSeconds.set(arrivalMax);
        processingDelayViolations.set(processingCount);
        processingDelayMaxSeconds.set(processingMax);
        metricsCacheService.write(tenantId, metrics);

        if (arrivalCount > 0) {
            List<Map<String, Object>> samples = metrics.arrivalDelaySamples();
            log.warn(
                    "file arrival delay violations detected: count={}, maxDelaySeconds={}," + " samples={}",
                    arrivalCount,
                    arrivalMax,
                    samples);
        }
        if (processingCount > 0) {
            List<Map<String, Object>> samples = metrics.processingDelaySamples();
            log.warn(
                    "pipeline processing delay violations detected: count={}, maxDelaySeconds={}," + " samples={}",
                    processingCount,
                    processingMax,
                    samples);
        }
    }

    private void sweepStaleRunningPipelines(String tenantId) {
        long staleSeconds = properties.getLatency().getStaleRunningFailSeconds();
        int limit = properties.getLatency().getStaleSweepBatchSize();
        if (staleSeconds <= 0 || limit <= 0) {
            return;
        }
        try {
            FileGovernanceRepository.StaleSweepResult result =
                    fileGovernanceRepository.markStaleRunningPipelinesAndStepsFailed(tenantId, staleSeconds, limit);
            if (result.failedPipelines() <= 0) {
                return;
            }
            log.warn(
                    "stale running pipeline sweep finalized records: tenantId={}, staleSeconds={},"
                            + " failedPipelines={}, failedSteps={}",
                    tenantId,
                    staleSeconds,
                    result.failedPipelines(),
                    result.failedSteps());
        } catch (Exception exception) {
            log.warn(
                    "stale running pipeline sweep failed: tenantId={}, staleSeconds={}",
                    tenantId,
                    staleSeconds,
                    exception);
        }
    }

    public FileGovernanceLatencyMetrics loadLatencyMetrics(String tenantId) {
        return metricsCacheService.load(
                tenantId,
                properties.getLatency().getArrivalDelayThresholdSeconds(),
                properties.getLatency().getProcessingDelayThresholdSeconds(),
                properties.getLatency().getProcessingDelayMaxAgeSeconds(),
                properties.getLatency().getSampleSize());
    }

    public void manageFileArrivalGroups() {
        if (!properties.getArrival().isEnabled()) {
            return;
        }
        List<FileGovernanceArrivalViews.ArrivalCandidateView> candidates =
                fileGovernanceRepository.selectArrivalGovernanceCandidates(
                        properties.getArrival().getBatchSize());
        Map<ArrivalGroupKey, List<FileGovernanceArrivalViews.ArrivalCandidateView>> grouped = new HashMap<>();
        if (EmptyValues.isEmpty(candidates)) {
            arrivalGroupTriggeredCount.set(0L);
            arrivalGroupTimeoutCount.set(0L);
            refreshArrivalGroupBacklogMetrics();
            return;
        }
        for (FileGovernanceArrivalViews.ArrivalCandidateView candidate : candidates) {
            ArrivalGroupKey key = ArrivalGroupKey.from(candidate);
            if (key == null) {
                continue;
            }
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(candidate);
        }
        long triggeredGroups = 0L;
        long timeoutGroups = 0L;
        Instant now = BatchDateTimeSupport.utcNow();
        for (Map.Entry<ArrivalGroupKey, List<FileGovernanceArrivalViews.ArrivalCandidateView>> entry :
                grouped.entrySet()) {
            ArrivalGroupKey key = entry.getKey();
            ArrivalGroupDecision decision = RlsTenantContextHolder.runWithTenant(
                    key.tenantId(), () -> evaluateArrivalGroup(key, entry.getValue(), now));
            if (decision == null || decision.state() == null) {
                continue;
            }
            switch (decision.state()) {
                case STATUS_WAITING_ARRIVAL, "WAITING_FILE_GROUP", STATUS_WAITING_MANUAL_CONFIRM -> {}
                case STATUS_TRIGGERED -> triggeredGroups++;
                case STATUS_TIMEOUT -> timeoutGroups++;
                default -> {}
            }
        }
        arrivalGroupTriggeredCount.set(triggeredGroups);
        arrivalGroupTimeoutCount.set(timeoutGroups);
        refreshArrivalGroupBacklogMetrics();
    }

    private void refreshArrivalGroupBacklogMetrics() {
        try {
            FileGovernanceArrivalViews.ArrivalGroupBacklogView backlog =
                    fileGovernanceRepository.selectArrivalGroupBacklogMetrics();
            long waitingGroups = valueOrZero(backlog.waitingGroups());
            long oldestWaitSeconds = valueOrZero(backlog.oldestWaitSeconds());
            arrivalGroupWaitingCount.set(Math.max(0L, waitingGroups));
            arrivalGroupOldestWaitSeconds.set(Math.max(0L, oldestWaitSeconds));
        } catch (RuntimeException failure) {
            log.warn(
                    "file arrival group backlog metrics refresh failed: {}", SwallowedExceptionLogger.summary(failure));
        }
    }

    private long valueOrZero(Long value) {
        return value == null ? 0L : value;
    }

    public void cleanupArchivedFiles() {
        storageMaintenance.cleanupArchivedFiles();
    }

    /**
     * 托管上传会话孤儿清理（#440）：{@code createUploadSession} 写入的占位 file_record（RECEIVED + APP_MANAGED +
     * WAITING_ARRIVAL），前端既不上传也不调 confirmFileArrival 时会永久滞留—— 到达组调度不处理（无 fileGroupCode）、归档清理不清（非
     * ARCHIVED）、对账不清（S3 对象不存在）。 超过 TTL 且对象存储确认无对象的占位行在此置为 DELETED 终态；对象已存在（用户上传了但没 confirm）则跳过并记日志。
     */
    public void cleanupOrphanUploadSessions() {
        storageMaintenance.cleanupOrphanUploadSessions();
    }

    public void reconcileObjectStorage() {
        storageMaintenance.reconcileObjectStorage();
    }

    private ArrivalGroupDecision evaluateArrivalGroup(
            ArrivalGroupKey key, List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles, Instant now) {
        ArrivalGroupEvaluation evaluation = FileArrivalGroupDecisionPolicy.evaluate(
                groupFiles,
                now,
                properties.getArrival().isTriggerOnComplete(),
                properties.getArrival().getDefaultTimeoutAction(),
                properties.getArrival().isRequireVerified());
        ArrivalGroupUpdateFiles files =
                new ArrivalGroupUpdateFiles(groupFiles, evaluation.requiredFiles(), evaluation.missingFiles());
        return switch (evaluation.kind()) {
            case SKIP -> new ArrivalGroupDecision(null);
            case SKIP_EMPTY_REQUIRED_SET -> {
                // 配置不全守卫:有 fileGroupCode 但 requiredFileSet 为空 → 既不能判定"完成"也不能判定"等"。
                // 改为静默跳过，等业务方补全 metadata 或数据治理手工置终态，避免每轮 tick 抖动 updated_at 与日志。
                log.warn(
                        "skip arrival group with empty requiredFileSet: tenantId={}, fileGroupCode={},"
                                + " arrivedCount={} - metadata is incomplete, so the trigger condition cannot be determined; add requiredFileSet or set a terminal state",
                        key.tenantId(),
                        key.fileGroupCode(),
                        evaluation.arrivedFileCount());
                yield new ArrivalGroupDecision(null);
            }
            case TRANSITION -> transitionArrivalGroup(key, files, evaluation.targetState(), evaluation.reason(), now);
            case TRIGGER_BUNDLE -> triggerArrivalGroup(key, files, evaluation.reason(), now);
        };
    }

    private ArrivalGroupDecision transitionArrivalGroup(
            ArrivalGroupKey key, ArrivalGroupUpdateFiles files, String state, String reason, Instant now) {
        ArrivalGroupUpdateState updateState = new ArrivalGroupUpdateState(state, reason, now);
        ArrivalGroupUpdateContext updateContext = new ArrivalGroupUpdateContext(key, updateState, files);
        updateGroupState(updateContext);
        return new ArrivalGroupDecision(state);
    }

    private ArrivalGroupDecision triggerArrivalGroup(
            ArrivalGroupKey key, ArrivalGroupUpdateFiles files, String reason, Instant now) {
        BundleArrivalLauncher.LaunchOutcome outcome;
        try {
            outcome = bundleArrivalLauncher.launchIfBundle(key.tenantId(), key.fileGroupCode(), files.groupFiles());
        } catch (RuntimeException exception) {
            // P1-2:束 launch 失败 → 保持组 retryable(不丢触发)。但永久畸形组(混 jobCode/bizDate)会每轮
            // sweep 重试,只 ERROR 日志运维不可见 → 加 counter 供告警(瞬时故障可恢复,永久故障靠该 metric
            // 触达人工修数据;不引终态以免误丢「迟到文件可修复」的组)。
            meterRegistry.counter("batch.file.arrival.bundle.launch.failed").increment();
            log.error(
                    "file arrival group bundle launch failed, keep group retryable: tenantId={},"
                            + " fileGroupCode={}, reason={}",
                    key.tenantId(),
                    key.fileGroupCode(),
                    reason,
                    exception);
            return new ArrivalGroupDecision(STATUS_WAITING_ARRIVAL);
        }
        BundleLaunchTransition transition =
                FileArrivalGroupDecisionPolicy.resolveBundleLaunchTransition(outcome, reason);
        return transitionArrivalGroup(key, files, transition.arrivalState(), transition.arrivalReason(), now);
    }

    private void updateGroupState(ArrivalGroupUpdateContext context) {
        // 幂等跳过:group 内所有文件 arrivalState + arrivalReason 已与目标一致,跳过 update / audit / log
        // (避免 schedule tick 在稳态下反复写 updated_at 和重复 INFO 日志,2026-05-01 噪声治理)。
        String targetState = context.state().arrivalState();
        String targetReason = context.state().reason();
        if (FileArrivalGroupDecisionPolicy.isGroupStateInSync(
                context.files().groupFiles(), targetState, targetReason)) {
            return;
        }
        Map<String, Object> metadata = FileArrivalGroupDecisionPolicy.buildGroupMetadataUpdate(
                context.key(),
                new FileArrivalGroupDecisionPolicy.GroupStateSnapshot(
                        targetState,
                        targetReason,
                        context.state().now(),
                        context.files().groupFiles().size(),
                        context.files().requiredFiles(),
                        context.files().missingFiles()));
        int updatedFiles = 0;
        for (FileGovernanceArrivalViews.ArrivalCandidateView file :
                context.files().groupFiles()) {
            Long fileId = file.fileId();
            String tenantId = file.tenantId();
            if (fileId == null || tenantId == null) {
                continue;
            }
            int updated = fileGovernanceRepository.updateArrivalGroupMetadataIfNonTerminal(tenantId, fileId, metadata);
            if (updated == 0) {
                continue;
            }
            updatedFiles += updated;
            FileGovernanceRepository.FileAuditCommand auditCommand = new FileGovernanceRepository.FileAuditCommand(
                    tenantId,
                    fileId,
                    "ARRIVAL_GROUP_" + context.state().arrivalState(),
                    "SUCCESS",
                    new FileGovernanceRepository.FileAuditActor(AuditLogConstants.OPERATOR_TYPE_SYSTEM, SCHEDULER_NAME),
                    "arrival-group-" + context.key().fileGroupCode(),
                    metadata);
            fileGovernanceRepository.appendAudit(auditCommand);
        }
        if (updatedFiles == 0) {
            return;
        }
        log.info(
                "file arrival group updated: tenantId={}, fileGroupCode={}, state={}, reason={},"
                        + " arrivedCount={}, requiredCount={}, missingCount={}",
                context.key().tenantId(),
                context.key().fileGroupCode(),
                context.state().arrivalState(),
                context.state().reason(),
                context.files().groupFiles().size(),
                context.files().requiredFiles().size(),
                context.files().missingFiles().size());
    }

    private record ArrivalGroupDecision(String state) {}
}
