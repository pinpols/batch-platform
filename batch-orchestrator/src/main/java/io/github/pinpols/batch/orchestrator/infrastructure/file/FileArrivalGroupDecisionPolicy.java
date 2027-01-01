package io.github.pinpols.batch.orchestrator.infrastructure.file;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.fasterxml.jackson.core.type.TypeReference;

import io.github.pinpols.batch.common.enums.FileIntegrityState;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.PostgresqlJsonbTexts;

/**
 * 文件到达分组的纯函数状态判定与分组身份策略（无 I/O、无事务、无时钟副作用）。
 *
 * <p>集中维护到达组身份键、齐套/校验/超时优先级判定、束启动回执映射以及稳态幂等跳过逻辑，
 * 供 {@link FileGovernanceScheduler} 在事务与 RLS 边界内调用，并保证兼容期所有既有 JSON 字段与状态语义不变。
 */
final class FileArrivalGroupDecisionPolicy {

    static final String STATUS_TIMEOUT = "TIMEOUT";
    static final String STATUS_TRIGGERED = "TRIGGERED";
    static final String STATUS_WAITING_ARRIVAL = "WAITING_ARRIVAL";
    static final String STATUS_WAITING_MANUAL_CONFIRM = "WAITING_MANUAL_CONFIRM";

    static final String REASON_ALL_FILES_ARRIVED = "ALL_FILES_ARRIVED";
    static final String REASON_ARRIVED_PENDING_VERIFY = "ARRIVED_PENDING_VERIFY";
    static final String REASON_WAITING_REQUIRED_FILES = "WAITING_REQUIRED_FILES";
    static final String REASON_BUNDLE_LAUNCH_WAITING = "BUNDLE_LAUNCH_WAITING";
    static final String REASON_BUNDLE_LAUNCH_REJECTED = "BUNDLE_LAUNCH_REJECTED";
    static final String REASON_TIMEOUT_WAITING_MANUAL_CONFIRM = "TIMEOUT_WAITING_MANUAL_CONFIRM";
    static final String REASON_LATEST_TOLERABLE_TIME_EXCEEDED = "LATEST_TOLERABLE_TIME_EXCEEDED";
    static final String REASON_COMPLETE_WAITING_MANUAL_CONFIRM = "COMPLETE_WAITING_MANUAL_CONFIRM";
    static final String REASON_TIMEOUT_OVERRIDE_PREFIX = "TIMEOUT_OVERRIDE_";

    private FileArrivalGroupDecisionPolicy() {}

    enum DecisionKind {
        SKIP,
        SKIP_EMPTY_REQUIRED_SET,
        TRANSITION,
        TRIGGER_BUNDLE
    }

    record ArrivalGroupEvaluation(
            DecisionKind kind,
            String targetState,
            String reason,
            Set<String> requiredFiles,
            Set<String> missingFiles,
            int arrivedFileCount) {}

    record BundleLaunchTransition(String arrivalState, String arrivalReason) {}

    /**
     * 到达组稳定身份键：固定租户、业务日、组编码与规则快照，不包含可变 {@code arrivalState}。
     */
    record ArrivalGroupKey(
            String tenantId,
            String bizDate,
            String fileGroupCode,
            String waitFileGroupMode,
            String requiredFileSet,
            String arrivalTimeoutAction) {

        static final String MISSING_BIZ_DATE = "__MISSING_BIZ_DATE__";

        static ArrivalGroupKey from(FileGovernanceArrivalViews.ArrivalCandidateView candidate) {
            if (candidate == null) {
                return null;
            }
            String tenantId = candidate.tenantId();
            String fileGroupCode = candidate.fileGroupCode();
            if (EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(fileGroupCode)) {
                return null;
            }
            String bizDate = defaultText(candidate.bizDate(), MISSING_BIZ_DATE);
            String waitFileGroupMode = defaultText(candidate.waitFileGroupMode(), "ALL_OF");
            String requiredFileSet = defaultText(candidate.requiredFileSet(), "");
            String arrivalTimeoutAction = defaultText(candidate.arrivalTimeoutAction(), "MANUAL_CONFIRM");
            return new ArrivalGroupKey(
                    tenantId, bizDate, fileGroupCode, waitFileGroupMode, requiredFileSet, arrivalTimeoutAction);
        }

        // 显式覆写与 record 默认生成逻辑一致，仅为绕过 Alibaba 插件对 record 的识别盲区。
        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ArrivalGroupKey that)) {
                return false;
            }
            return Objects.equals(tenantId, that.tenantId)
                    && Objects.equals(bizDate, that.bizDate)
                    && Objects.equals(fileGroupCode, that.fileGroupCode)
                    && Objects.equals(waitFileGroupMode, that.waitFileGroupMode)
                    && Objects.equals(requiredFileSet, that.requiredFileSet)
                    && Objects.equals(arrivalTimeoutAction, that.arrivalTimeoutAction);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    tenantId, bizDate, fileGroupCode, waitFileGroupMode, requiredFileSet, arrivalTimeoutAction);
        }
    }

    static ArrivalGroupEvaluation evaluate(
            List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles,
            Instant now,
            boolean defaultTriggerOnComplete,
            String defaultTimeoutAction,
            boolean requireVerified) {
        if (EmptyValues.isEmpty(groupFiles)) {
            return new ArrivalGroupEvaluation(DecisionKind.SKIP, null, null, Set.of(), Set.of(), 0);
        }
        FileGovernanceArrivalViews.ArrivalCandidateView firstFile = groupFiles.get(0);
        Set<String> requiredFiles = parseRequiredFileSet(firstFile.requiredFileSet());
        Set<String> arrivedFiles = collectArrivedFiles(groupFiles);
        Set<String> missingFiles = new HashSet<>(requiredFiles);
        missingFiles.removeAll(arrivedFiles);

        // 文件已齐且请求已交给批次日等待队列后，到达超时不再覆盖该请求的真实恢复结果。
        if (REASON_BUNDLE_LAUNCH_WAITING.equals(firstFile.arrivalReason())) {
            return new ArrivalGroupEvaluation(
                    DecisionKind.TRIGGER_BUNDLE,
                    null,
                    REASON_ALL_FILES_ARRIVED,
                    requiredFiles,
                    missingFiles,
                    arrivedFiles.size());
        }

        Instant latestTolerableTime = parseInstant(firstFile.latestTolerableTime());
        boolean triggerOnComplete = parseBoolean(firstFile.triggerOnComplete(), defaultTriggerOnComplete);
        String timeoutAction = defaultText(firstFile.arrivalTimeoutAction(), defaultTimeoutAction);
        boolean timedOut = latestTolerableTime != null && now.isAfter(latestTolerableTime);
        if (timedOut) {
            return evaluateTimeout(timeoutAction, requiredFiles, missingFiles, arrivedFiles.size());
        }

        boolean allRequiredFilesArrived = EmptyValues.isNotEmpty(requiredFiles) && EmptyValues.isEmpty(missingFiles);
        if (allRequiredFilesArrived) {
            return evaluateCompleteArrival(
                    groupFiles, triggerOnComplete, requireVerified, requiredFiles, missingFiles, arrivedFiles.size());
        }

        if (EmptyValues.isEmpty(requiredFiles)) {
            return new ArrivalGroupEvaluation(
                    DecisionKind.SKIP_EMPTY_REQUIRED_SET, null, null, requiredFiles, missingFiles, arrivedFiles.size());
        }

        return new ArrivalGroupEvaluation(
                DecisionKind.TRANSITION,
                STATUS_WAITING_ARRIVAL,
                REASON_WAITING_REQUIRED_FILES,
                requiredFiles,
                missingFiles,
                arrivedFiles.size());
    }

    static BundleLaunchTransition resolveBundleLaunchTransition(
            BundleArrivalLauncher.LaunchOutcome outcome, String triggerReason) {
        if (outcome == BundleArrivalLauncher.LaunchOutcome.WAITING) {
            return new BundleLaunchTransition(STATUS_WAITING_ARRIVAL, REASON_BUNDLE_LAUNCH_WAITING);
        }
        if (outcome == BundleArrivalLauncher.LaunchOutcome.REJECTED) {
            return new BundleLaunchTransition(STATUS_WAITING_MANUAL_CONFIRM, REASON_BUNDLE_LAUNCH_REJECTED);
        }
        return new BundleLaunchTransition(STATUS_TRIGGERED, triggerReason);
    }

    static boolean isGroupStateInSync(
            List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles, String targetState, String targetReason) {
        for (FileGovernanceArrivalViews.ArrivalCandidateView file : groupFiles) {
            String currentState = file.arrivalState();
            String currentReason = file.arrivalReason();
            if (!targetState.equals(currentState) || !Objects.equals(targetReason, currentReason)) {
                return false;
            }
        }
        return true;
    }

    record GroupStateSnapshot(
            String targetState,
            String targetReason,
            Instant checkedAt,
            int arrivedCount,
            Set<String> requiredFiles,
            Set<String> missingFiles) {}

    static Map<String, Object> buildGroupMetadataUpdate(ArrivalGroupKey key, GroupStateSnapshot snapshot) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("fileGroupCode", key.fileGroupCode());
        metadata.put("waitFileGroupMode", key.waitFileGroupMode());
        metadata.put("requiredFileSet", key.requiredFileSet());
        metadata.put("arrivalTimeoutAction", key.arrivalTimeoutAction());
        metadata.put("arrivalState", snapshot.targetState());
        metadata.put("arrivalReason", snapshot.targetReason());
        String arrivalCheckedAt = snapshot.checkedAt().toString();
        metadata.put("arrivalCheckedAt", arrivalCheckedAt);
        metadata.put("groupArrivedCount", snapshot.arrivedCount());
        metadata.put("groupRequiredCount", snapshot.requiredFiles().size());
        metadata.put("groupMissingFileSet", String.join(",", snapshot.missingFiles()));
        if (STATUS_TRIGGERED.equals(snapshot.targetState())) {
            metadata.put("arrivalTriggeredAt", arrivalCheckedAt);
        }
        if (STATUS_TIMEOUT.equals(snapshot.targetState())) {
            metadata.put("arrivalTimedOutAt", arrivalCheckedAt);
        }
        return metadata;
    }

    private static ArrivalGroupEvaluation evaluateTimeout(
            String timeoutAction, Set<String> requiredFiles, Set<String> missingFiles, int arrivedFileCount) {
        if ("MANUAL_CONFIRM".equalsIgnoreCase(timeoutAction)) {
            return new ArrivalGroupEvaluation(
                    DecisionKind.TRANSITION,
                    STATUS_WAITING_MANUAL_CONFIRM,
                    REASON_TIMEOUT_WAITING_MANUAL_CONFIRM,
                    requiredFiles,
                    missingFiles,
                    arrivedFileCount);
        }
        if ("BLOCK_DOWNSTREAM".equalsIgnoreCase(timeoutAction) || "BLOCK".equalsIgnoreCase(timeoutAction)) {
            return new ArrivalGroupEvaluation(
                    DecisionKind.TRANSITION,
                    STATUS_TIMEOUT,
                    REASON_LATEST_TOLERABLE_TIME_EXCEEDED,
                    requiredFiles,
                    missingFiles,
                    arrivedFileCount);
        }
        return new ArrivalGroupEvaluation(
                DecisionKind.TRIGGER_BUNDLE,
                null,
                REASON_TIMEOUT_OVERRIDE_PREFIX + timeoutAction,
                requiredFiles,
                missingFiles,
                arrivedFileCount);
    }

    private static ArrivalGroupEvaluation evaluateCompleteArrival(
            List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles,
            boolean triggerOnComplete,
            boolean requireVerified,
            Set<String> requiredFiles,
            Set<String> missingFiles,
            int arrivedFileCount) {
        if (requireVerified && !allMembersVerified(groupFiles)) {
            // 文件名虽齐，但没有完整的实际字节校验证据，超时仍走 timeoutAction。
            return new ArrivalGroupEvaluation(
                    DecisionKind.TRANSITION,
                    STATUS_WAITING_ARRIVAL,
                    REASON_ARRIVED_PENDING_VERIFY,
                    requiredFiles,
                    missingFiles,
                    arrivedFileCount);
        }
        if (triggerOnComplete) {
            return new ArrivalGroupEvaluation(
                    DecisionKind.TRIGGER_BUNDLE,
                    null,
                    REASON_ALL_FILES_ARRIVED,
                    requiredFiles,
                    missingFiles,
                    arrivedFileCount);
        }
        return new ArrivalGroupEvaluation(
                DecisionKind.TRANSITION,
                STATUS_WAITING_MANUAL_CONFIRM,
                REASON_COMPLETE_WAITING_MANUAL_CONFIRM,
                requiredFiles,
                missingFiles,
                arrivedFileCount);
    }

    static boolean allMembersVerified(List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles) {
        for (FileGovernanceArrivalViews.ArrivalCandidateView file : groupFiles) {
            if (!hasVerifiedIntegrityState(file.metadataJson())) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasVerifiedIntegrityState(Object metadataJson) {
        if (metadataJson instanceof Map<?, ?> metadata) {
            return FileIntegrityState.VERIFIED.code().equals(metadata.get("integrityState"));
        }
        String json = metadataJson instanceof String text ? text : PostgresqlJsonbTexts.tryExtract(metadataJson);
        if (EmptyValues.isBlank(json)) {
            return false;
        }
        try {
            Map<String, Object> metadata = JsonUtils.fromJson(json, new TypeReference<Map<String, Object>>() {});
            return metadata != null && FileIntegrityState.VERIFIED.code().equals(metadata.get("integrityState"));
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private static Set<String> collectArrivedFiles(List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles) {
        Set<String> arrivedFiles = new HashSet<>();
        for (FileGovernanceArrivalViews.ArrivalCandidateView file : groupFiles) {
            String fileName = file.fileName();
            if (fileName != null) {
                arrivedFiles.add(fileName);
            }
        }
        return arrivedFiles;
    }

    static Set<String> parseRequiredFileSet(String value) {
        Set<String> files = new HashSet<>();
        if (EmptyValues.isBlank(value)) {
            return files;
        }
        for (String item : value.split(",")) {
            String trimmed = item.trim();
            if (EmptyValues.isNotBlank(trimmed)) {
                files.add(trimmed);
            }
        }
        return files;
    }

    private static Instant parseInstant(String value) {
        if (EmptyValues.isBlank(value)) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (Exception exception) {
            SwallowedExceptionLogger.warn(FileArrivalGroupDecisionPolicy.class, "catch:Exception", exception);
            return null;
        }
    }

    private static boolean parseBoolean(String value, boolean fallback) {
        if (EmptyValues.isBlank(value)) {
            return fallback;
        }
        return Boolean.parseBoolean(value);
    }

    private static String defaultText(String value, String fallback) {
        return EmptyValues.isBlank(value) ? fallback : value;
    }
}
