package io.github.pinpols.batch.orchestrator.infrastructure.file;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PGobject;

import io.github.pinpols.batch.orchestrator.domain.view.FileGovernanceViews;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileArrivalGroupDecisionPolicy.ArrivalGroupEvaluation;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileArrivalGroupDecisionPolicy.ArrivalGroupKey;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileArrivalGroupDecisionPolicy.BundleLaunchTransition;
import io.github.pinpols.batch.orchestrator.infrastructure.file.FileArrivalGroupDecisionPolicy.DecisionKind;

@DisplayName("文件到达分组纯函数判定与身份键策略,验证跨业务日隔离,超时优先级,校验门禁与稳态幂等")
class FileArrivalGroupDecisionPolicyTest {

    private static final Instant NOW = Instant.parse("2026-06-21T12:00:00Z");

    @Test
    @DisplayName("同组跨业务日生成独立分组键,且可变到达状态不影响分组身份")
    void shouldIsolateArrivalGroupKeyByBizDateAndExcludeMutableArrivalState() {
        FileGovernanceArrivalViews.ArrivalCandidateView dayOneWaiting = candidate(
                1L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                "WAITING_REQUIRED_FILES",
                null,
                null,
                null,
                null);
        FileGovernanceArrivalViews.ArrivalCandidateView dayOneTriggered = candidate(
                2L,
                "t1",
                "b.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "TRIGGERED",
                "ALL_FILES_ARRIVED",
                null,
                null,
                null,
                null);
        FileGovernanceArrivalViews.ArrivalCandidateView dayTwoWaiting = candidate(
                3L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 22),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                "WAITING_REQUIRED_FILES",
                null,
                null,
                null,
                null);

        ArrivalGroupKey keyDayOneA = ArrivalGroupKey.from(dayOneWaiting);
        ArrivalGroupKey keyDayOneB = ArrivalGroupKey.from(dayOneTriggered);
        ArrivalGroupKey keyDayTwo = ArrivalGroupKey.from(dayTwoWaiting);

        assertThat(keyDayOneA).isEqualTo(keyDayOneB);
        assertThat(keyDayOneA.hashCode()).isEqualTo(keyDayOneB.hashCode());
        assertThat(keyDayOneA).isNotEqualTo(keyDayTwo);
    }

    @Test
    @DisplayName("缺租户或组编码时分组键返回空,缺业务日时使用固定占位符")
    void shouldHandleMissingKeyFieldsDeterministically() {
        FileGovernanceArrivalViews.ArrivalCandidateView blankGroup = candidate(
                1L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                " ",
                "a.csv",
                "WAITING_ARRIVAL",
                null,
                null,
                null,
                null,
                null);
        FileGovernanceArrivalViews.ArrivalCandidateView missingBizDate =
                candidate(2L, "t1", "a.csv", null, "G1", "a.csv", "WAITING_ARRIVAL", null, null, null, null, null);

        assertThat(ArrivalGroupKey.from(null)).isNull();
        assertThat(ArrivalGroupKey.from(blankGroup)).isNull();
        ArrivalGroupKey key = ArrivalGroupKey.from(missingBizDate);
        assertThat(key).isNotNull();
        assertThat(key.bizDate()).isEqualTo(ArrivalGroupKey.MISSING_BIZ_DATE);
        assertThat(key.waitFileGroupMode()).isEqualTo("ALL_OF");
        assertThat(key.arrivalTimeoutAction()).isEqualTo("MANUAL_CONFIRM");
    }

    @Test
    @DisplayName("束启动等待队列中的到达组即使超过最晚容忍时间仍优先恢复束启动")
    void shouldPrioritizeBundleLaunchWaitingOverTimeout() {
        FileGovernanceArrivalViews.ArrivalCandidateView waitingBundle = candidate(
                10L,
                "t1",
                "ready.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "ready.csv",
                "WAITING_ARRIVAL",
                "BUNDLE_LAUNCH_WAITING",
                "BLOCK_DOWNSTREAM",
                "2026-06-21T01:00:00Z",
                "true",
                null);

        ArrivalGroupEvaluation result =
                FileArrivalGroupDecisionPolicy.evaluate(List.of(waitingBundle), NOW, true, "MANUAL_CONFIRM", false);

        assertThat(result.kind()).isEqualTo(DecisionKind.TRIGGER_BUNDLE);
        assertThat(result.reason()).isEqualTo(FileArrivalGroupDecisionPolicy.REASON_ALL_FILES_ARRIVED);
    }

    @Test
    @DisplayName("到达超时按配置分别进入人工确认,超时阻断或覆盖触发")
    void shouldApplyTimeoutActionMatrixConsistently() {
        FileGovernanceArrivalViews.ArrivalCandidateView manualConfirm = candidate(
                11L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                null,
                "MANUAL_CONFIRM",
                "2026-06-21T11:00:00Z",
                null,
                null);
        FileGovernanceArrivalViews.ArrivalCandidateView blockDownstream = candidate(
                12L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                null,
                "BLOCK_DOWNSTREAM",
                "2026-06-21T11:00:00Z",
                null,
                null);
        FileGovernanceArrivalViews.ArrivalCandidateView overrideTrigger = candidate(
                13L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                null,
                "ALLOW_PARTIAL",
                "2026-06-21T11:00:00Z",
                null,
                null);

        ArrivalGroupEvaluation manualResult =
                FileArrivalGroupDecisionPolicy.evaluate(List.of(manualConfirm), NOW, true, "MANUAL_CONFIRM", false);
        ArrivalGroupEvaluation blockResult =
                FileArrivalGroupDecisionPolicy.evaluate(List.of(blockDownstream), NOW, true, "MANUAL_CONFIRM", false);
        ArrivalGroupEvaluation overrideResult =
                FileArrivalGroupDecisionPolicy.evaluate(List.of(overrideTrigger), NOW, true, "MANUAL_CONFIRM", false);

        assertThat(manualResult.kind()).isEqualTo(DecisionKind.TRANSITION);
        assertThat(manualResult.targetState()).isEqualTo(FileArrivalGroupDecisionPolicy.STATUS_WAITING_MANUAL_CONFIRM);
        assertThat(manualResult.reason())
                .isEqualTo(FileArrivalGroupDecisionPolicy.REASON_TIMEOUT_WAITING_MANUAL_CONFIRM);

        assertThat(blockResult.kind()).isEqualTo(DecisionKind.TRANSITION);
        assertThat(blockResult.targetState()).isEqualTo(FileArrivalGroupDecisionPolicy.STATUS_TIMEOUT);
        assertThat(blockResult.reason())
                .isEqualTo(FileArrivalGroupDecisionPolicy.REASON_LATEST_TOLERABLE_TIME_EXCEEDED);

        assertThat(overrideResult.kind()).isEqualTo(DecisionKind.TRIGGER_BUNDLE);
        assertThat(overrideResult.reason()).isEqualTo("TIMEOUT_OVERRIDE_ALLOW_PARTIAL");
    }

    @Test
    @DisplayName("旧格式或非法最晚到达时间不抛异常,继续按齐套条件判定")
    void shouldIgnoreMalformedLatestTolerableTimeAndContinueCompletenessCheck() {
        FileGovernanceArrivalViews.ArrivalCandidateView legacyTimestamp = candidate(
                14L,
                "t1",
                "ready.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "ready.csv",
                "WAITING_ARRIVAL",
                null,
                "BLOCK",
                "2026/06/21 09:00:00",
                "true",
                null);

        ArrivalGroupEvaluation result =
                FileArrivalGroupDecisionPolicy.evaluate(List.of(legacyTimestamp), NOW, true, "MANUAL_CONFIRM", false);

        assertThat(result.kind()).isEqualTo(DecisionKind.TRIGGER_BUNDLE);
        assertThat(result.reason()).isEqualTo(FileArrivalGroupDecisionPolicy.REASON_ALL_FILES_ARRIVED);
    }

    @Test
    @DisplayName("开启字节校验要求时仅全部成员均已验证才放行,支持字符串与驱动对象元数据")
    void shouldEnforceVerifiedIntegrityStateAcrossMetadataRepresentations() throws Exception {
        PGobject verifiedPg = new PGobject();
        verifiedPg.setType("jsonb");
        verifiedPg.setValue("{\"integrityState\":\"VERIFIED\"}");

        FileGovernanceArrivalViews.ArrivalCandidateView unverified = candidate(
                20L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                null,
                null,
                null,
                "true",
                "{broken-json");
        FileGovernanceArrivalViews.ArrivalCandidateView verifiedMap = candidate(
                21L,
                "t1",
                "b.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                null,
                null,
                null,
                "true",
                Map.of("integrityState", "VERIFIED"));
        FileGovernanceArrivalViews.ArrivalCandidateView verifiedFirst = candidate(
                22L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                null,
                null,
                null,
                "true",
                verifiedPg);

        ArrivalGroupEvaluation pendingResult = FileArrivalGroupDecisionPolicy.evaluate(
                List.of(unverified, verifiedMap), NOW, true, "MANUAL_CONFIRM", true);
        ArrivalGroupEvaluation readyResult = FileArrivalGroupDecisionPolicy.evaluate(
                List.of(verifiedFirst, verifiedMap), NOW, true, "MANUAL_CONFIRM", true);

        assertThat(pendingResult.kind()).isEqualTo(DecisionKind.TRANSITION);
        assertThat(pendingResult.targetState()).isEqualTo(FileArrivalGroupDecisionPolicy.STATUS_WAITING_ARRIVAL);
        assertThat(pendingResult.reason()).isEqualTo(FileArrivalGroupDecisionPolicy.REASON_ARRIVED_PENDING_VERIFY);

        assertThat(readyResult.kind()).isEqualTo(DecisionKind.TRIGGER_BUNDLE);
        assertThat(readyResult.reason()).isEqualTo(FileArrivalGroupDecisionPolicy.REASON_ALL_FILES_ARRIVED);
    }

    @Test
    @DisplayName("文件已齐但关闭自动触发时进入人工确认,必需文件集为空时静默跳过,缺文件时保持等待")
    void shouldHandleManualCompleteEmptyRequiredSetAndPartialArrival() {
        FileGovernanceArrivalViews.ArrivalCandidateView manualComplete = candidate(
                30L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv",
                "WAITING_ARRIVAL",
                null,
                null,
                null,
                "false",
                null);
        FileGovernanceArrivalViews.ArrivalCandidateView emptyRequired = candidate(
                31L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                " , ",
                "WAITING_ARRIVAL",
                null,
                null,
                null,
                "true",
                null);
        FileGovernanceArrivalViews.ArrivalCandidateView partial = candidate(
                32L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                null,
                null,
                null,
                "true",
                null);

        ArrivalGroupEvaluation manualResult =
                FileArrivalGroupDecisionPolicy.evaluate(List.of(manualComplete), NOW, true, "MANUAL_CONFIRM", false);
        ArrivalGroupEvaluation emptyResult =
                FileArrivalGroupDecisionPolicy.evaluate(List.of(emptyRequired), NOW, true, "MANUAL_CONFIRM", false);
        ArrivalGroupEvaluation partialResult =
                FileArrivalGroupDecisionPolicy.evaluate(List.of(partial), NOW, true, "MANUAL_CONFIRM", false);

        assertThat(manualResult.kind()).isEqualTo(DecisionKind.TRANSITION);
        assertThat(manualResult.targetState()).isEqualTo(FileArrivalGroupDecisionPolicy.STATUS_WAITING_MANUAL_CONFIRM);
        assertThat(manualResult.reason())
                .isEqualTo(FileArrivalGroupDecisionPolicy.REASON_COMPLETE_WAITING_MANUAL_CONFIRM);

        assertThat(emptyResult.kind()).isEqualTo(DecisionKind.SKIP_EMPTY_REQUIRED_SET);
        assertThat(emptyResult.arrivedFileCount()).isEqualTo(1);

        assertThat(partialResult.kind()).isEqualTo(DecisionKind.TRANSITION);
        assertThat(partialResult.targetState()).isEqualTo(FileArrivalGroupDecisionPolicy.STATUS_WAITING_ARRIVAL);
        assertThat(partialResult.reason()).isEqualTo(FileArrivalGroupDecisionPolicy.REASON_WAITING_REQUIRED_FILES);
        assertThat(partialResult.missingFiles()).containsExactly("b.csv");
    }

    @Test
    @DisplayName("束启动回执映射,稳态同步判断与元数据更新键完全保持既有契约")
    void shouldPreserveBundleTransitionSyncGuardAndMetadataContract() {
        BundleLaunchTransition waiting = FileArrivalGroupDecisionPolicy.resolveBundleLaunchTransition(
                BundleArrivalLauncher.LaunchOutcome.WAITING, "ALL_FILES_ARRIVED");
        BundleLaunchTransition rejected = FileArrivalGroupDecisionPolicy.resolveBundleLaunchTransition(
                BundleArrivalLauncher.LaunchOutcome.REJECTED, "ALL_FILES_ARRIVED");
        BundleLaunchTransition launched = FileArrivalGroupDecisionPolicy.resolveBundleLaunchTransition(
                BundleArrivalLauncher.LaunchOutcome.LAUNCHED, "ALL_FILES_ARRIVED");
        BundleLaunchTransition notBundle = FileArrivalGroupDecisionPolicy.resolveBundleLaunchTransition(
                BundleArrivalLauncher.LaunchOutcome.NOT_BUNDLE, "TIMEOUT_OVERRIDE_FORCE");

        assertThat(waiting).isEqualTo(new BundleLaunchTransition("WAITING_ARRIVAL", "BUNDLE_LAUNCH_WAITING"));
        assertThat(rejected).isEqualTo(new BundleLaunchTransition("WAITING_MANUAL_CONFIRM", "BUNDLE_LAUNCH_REJECTED"));
        assertThat(launched).isEqualTo(new BundleLaunchTransition("TRIGGERED", "ALL_FILES_ARRIVED"));
        assertThat(notBundle).isEqualTo(new BundleLaunchTransition("TRIGGERED", "TIMEOUT_OVERRIDE_FORCE"));

        FileGovernanceArrivalViews.ArrivalCandidateView inSync = candidate(
                40L,
                "t1",
                "a.csv",
                LocalDate.of(2026, 6, 21),
                "G1",
                "a.csv,b.csv",
                "WAITING_ARRIVAL",
                "WAITING_REQUIRED_FILES",
                null,
                null,
                null,
                null);
        assertThat(FileArrivalGroupDecisionPolicy.isGroupStateInSync(
                        List.of(inSync), "WAITING_ARRIVAL", "WAITING_REQUIRED_FILES"))
                .isTrue();
        assertThat(FileArrivalGroupDecisionPolicy.isGroupStateInSync(List.of(inSync), "TRIGGERED", "ALL_FILES_ARRIVED"))
                .isFalse();

        ArrivalGroupKey key = ArrivalGroupKey.from(inSync);
        Map<String, Object> triggeredMeta = FileArrivalGroupDecisionPolicy.buildGroupMetadataUpdate(
                key,
                new FileArrivalGroupDecisionPolicy.GroupStateSnapshot(
                        "TRIGGERED", "ALL_FILES_ARRIVED", NOW, 2, Set.of("a.csv", "b.csv"), Set.of()));
        assertThat(triggeredMeta)
                .containsEntry("fileGroupCode", "G1")
                .containsEntry("arrivalState", "TRIGGERED")
                .containsEntry("arrivalReason", "ALL_FILES_ARRIVED")
                .containsEntry("arrivalCheckedAt", NOW.toString())
                .containsEntry("arrivalTriggeredAt", NOW.toString())
                .containsEntry("groupArrivedCount", 2)
                .containsEntry("groupRequiredCount", 2)
                .containsEntry("groupMissingFileSet", "")
                .doesNotContainKey("arrivalTimedOutAt");

        Map<String, Object> timeoutMeta = FileArrivalGroupDecisionPolicy.buildGroupMetadataUpdate(
                key,
                new FileArrivalGroupDecisionPolicy.GroupStateSnapshot(
                        "TIMEOUT",
                        "LATEST_TOLERABLE_TIME_EXCEEDED",
                        NOW,
                        1,
                        Set.of("a.csv", "b.csv"),
                        Set.of("b.csv")));
        assertThat(timeoutMeta)
                .containsEntry("arrivalState", "TIMEOUT")
                .containsEntry("arrivalTimedOutAt", NOW.toString())
                .containsEntry("groupMissingFileSet", "b.csv")
                .doesNotContainKey("arrivalTriggeredAt");
    }

    private static FileGovernanceArrivalViews.ArrivalCandidateView candidate(
            long id,
            String tenantId,
            String fileName,
            LocalDate bizDate,
            String fileGroupCode,
            String requiredFileSet,
            String arrivalState,
            String arrivalReason,
            String timeoutAction,
            String latestTolerableTime,
            String triggerOnComplete,
            Object metadataJson) {
        return FileGovernanceArrivalViews.arrivalCandidate(new FileGovernanceViews.ArrivalCandidateRow(
                id,
                tenantId,
                "SHA-256",
                fileName,
                bizDate,
                "RECEIVED",
                null,
                null,
                metadataJson,
                fileGroupCode,
                "ALL_OF",
                requiredFileSet,
                timeoutAction,
                arrivalState,
                arrivalReason,
                null,
                latestTolerableTime,
                triggerOnComplete));
    }
}
