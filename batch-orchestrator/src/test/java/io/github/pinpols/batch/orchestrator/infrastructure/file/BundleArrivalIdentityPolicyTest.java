package io.github.pinpols.batch.orchestrator.infrastructure.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PGobject;

import io.github.pinpols.batch.orchestrator.domain.view.FileGovernanceViews;
import io.github.pinpols.batch.orchestrator.infrastructure.file.BundleArrivalIdentityPolicy.BundleLaunchCandidate;

@DisplayName("束文件到达纯函数身份与投递契约策略,验证请求标识确定性,多目标隔离与冲突反例拦截")
class BundleArrivalIdentityPolicyTest {

    @Test
    @DisplayName("投递请求标识严格保留租户,工作流定义,文件组与业务日四元组契约并支持超长哈希回退")
    void shouldPreserveFourTupleDeliveryRequestIdAndSha256Fallback() {
        LocalDate dayOne = LocalDate.of(2026, 6, 21);
        LocalDate dayTwo = LocalDate.of(2026, 6, 22);

        String targetA = BundleArrivalIdentityPolicy.deliveryRequestId("t1", 901L, "bundle-daily", dayOne);
        String targetB = BundleArrivalIdentityPolicy.deliveryRequestId("t1", 902L, "bundle-daily", dayOne);
        String nextDay = BundleArrivalIdentityPolicy.deliveryRequestId("t1", 901L, "bundle-daily", dayTwo);

        assertThat(targetA).isEqualTo("bundle-arrival-t1-901-bundle-daily-2026-06-21");
        assertThat(targetB).isEqualTo("bundle-arrival-t1-902-bundle-daily-2026-06-21");
        assertThat(nextDay).isEqualTo("bundle-arrival-t1-901-bundle-daily-2026-06-22");
        assertThat(targetA).isNotEqualTo(targetB).isNotEqualTo(nextDay);

        String longGroup = "group-" + "x".repeat(120);
        String hashedOne = BundleArrivalIdentityPolicy.deliveryRequestId("tenant-long", 901L, longGroup, dayOne);
        String hashedAgain = BundleArrivalIdentityPolicy.deliveryRequestId("tenant-long", 901L, longGroup, dayOne);
        String hashedOtherTarget =
                BundleArrivalIdentityPolicy.deliveryRequestId("tenant-long", 902L, longGroup, dayOne);

        assertThat(hashedOne)
                .startsWith("bundle-arrival-sha256-")
                .hasSize(86)
                .isEqualTo(hashedAgain)
                .isNotEqualTo(hashedOtherTarget);
    }

    @Test
    @DisplayName("支持导入束,分发束与导出清单束的成员绑定解析并兼容驱动对象元数据")
    void shouldCollectImportDispatchAndExportManifestCandidates() throws Exception {
        PGobject pgImport = new PGobject();
        pgImport.setType("jsonb");
        pgImport.setValue("{\"bundleWorkflowCode\":\"WF_IMP\",\"bundleTemplateCode\":\"TPL_A\"}");

        BundleLaunchCandidate importCandidate = BundleArrivalIdentityPolicy.collectCandidate(
                "t1",
                "g-imp",
                List.of(
                        candidate(101L, LocalDate.of(2026, 6, 21), pgImport),
                        candidate(
                                102L,
                                LocalDate.of(2026, 6, 21),
                                "{\"bundleWorkflowCode\":\"WF_IMP\",\"bundleTargetRef\":\"CH_SFTP\"}")));
        BundleArrivalIdentityPolicy.validateCandidate("t1", "g-imp", importCandidate);

        assertThat(importCandidate.bundleWorkflowCode()).isEqualTo("WF_IMP");
        assertThat(importCandidate.bizDate()).isEqualTo(LocalDate.of(2026, 6, 21));
        assertThat(importCandidate.bundleFiles()).hasSize(2);
        assertThat(importCandidate.bundleFiles().get(0))
                .containsEntry("sourceFileId", 101L)
                .containsEntry("templateCode", "TPL_A");
        assertThat(importCandidate.bundleFiles().get(1))
                .containsEntry("sourceFileId", 102L)
                .containsEntry("targetRef", "CH_SFTP");

        BundleLaunchCandidate exportCandidate = BundleArrivalIdentityPolicy.collectCandidate(
                "t1",
                "g-exp",
                List.of(candidate(
                        201L,
                        LocalDate.of(2026, 6, 21),
                        "{\"bundleWorkflowCode\":\"WF_EXP\",\"bundleExportTemplates\":[\"TPL_1\",\"TPL_2\"]}")));
        BundleArrivalIdentityPolicy.validateCandidate("t1", "g-exp", exportCandidate);

        assertThat(exportCandidate.bundleFiles()).hasSize(2);
        assertThat(exportCandidate.bundleFiles().get(0))
                .containsEntry("templateCode", "TPL_1")
                .doesNotContainKey("sourceFileId");
        assertThat(exportCandidate.bundleFiles().get(1))
                .containsEntry("templateCode", "TPL_2")
                .doesNotContainKey("sourceFileId");
    }

    @Test
    @DisplayName("混用工作流编码,混用业务日或缺少绑定与业务日时拒绝放行")
    void shouldRejectConflictingOrIncompleteBundleCandidates() {
        List<FileGovernanceArrivalViews.ArrivalCandidateView> mixedWorkflow = List.of(
                candidate(
                        1L,
                        LocalDate.of(2026, 6, 21),
                        "{\"bundleWorkflowCode\":\"WF_A\",\"bundleTemplateCode\":\"T1\"}"),
                candidate(
                        2L,
                        LocalDate.of(2026, 6, 21),
                        "{\"bundleWorkflowCode\":\"WF_B\",\"bundleTemplateCode\":\"T2\"}"));
        assertThatThrownBy(() -> BundleArrivalIdentityPolicy.collectCandidate("t1", "g1", mixedWorkflow))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mixes bundleWorkflowCode");

        List<FileGovernanceArrivalViews.ArrivalCandidateView> mixedBizDate = List.of(
                candidate(
                        1L,
                        LocalDate.of(2026, 6, 21),
                        "{\"bundleWorkflowCode\":\"WF_A\",\"bundleTemplateCode\":\"T1\"}"),
                candidate(
                        2L,
                        LocalDate.of(2026, 6, 22),
                        "{\"bundleWorkflowCode\":\"WF_A\",\"bundleTemplateCode\":\"T2\"}"));
        assertThatThrownBy(() -> BundleArrivalIdentityPolicy.collectCandidate("t1", "g1", mixedBizDate))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mixes bizDate");

        BundleLaunchCandidate missingWorkflowCode = BundleArrivalIdentityPolicy.collectCandidate(
                "t1",
                "g1",
                List.of(
                        candidate(
                                1L,
                                LocalDate.of(2026, 6, 21),
                                "{\"bundleWorkflowCode\":\"WF_A\",\"bundleTemplateCode\":\"T1\"}"),
                        candidate(2L, LocalDate.of(2026, 6, 21), "{\"bundleTemplateCode\":\"T2\"}")));
        assertThatThrownBy(() -> BundleArrivalIdentityPolicy.validateCandidate("t1", "g1", missingWorkflowCode))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("binding without bundleWorkflowCode");

        BundleLaunchCandidate missingBinding = BundleArrivalIdentityPolicy.collectCandidate(
                "t1", "g1", List.of(candidate(1L, LocalDate.of(2026, 6, 21), "{\"bundleWorkflowCode\":\"WF_A\"}")));
        assertThatThrownBy(() -> BundleArrivalIdentityPolicy.validateCandidate("t1", "g1", missingBinding))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without usable binding");

        BundleLaunchCandidate missingBizDate = BundleArrivalIdentityPolicy.collectCandidate(
                "t1",
                "g1",
                List.of(candidate(1L, null, "{\"bundleWorkflowCode\":\"WF_A\",\"bundleTemplateCode\":\"T1\"}")));
        assertThatThrownBy(() -> BundleArrivalIdentityPolicy.validateCandidate("t1", "g1", missingBizDate))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing bizDate");
    }

    @Test
    @DisplayName("持久化触发请求状态与批次日终态映射保持既有语义")
    void shouldMapPersistedTriggerRequestAndBatchDayTerminalStatuses() {
        assertThat(BundleArrivalIdentityPolicy.mapPersistedTriggerStatus("WAITING"))
                .isEqualTo(BundleArrivalLauncher.LaunchOutcome.WAITING);
        assertThat(BundleArrivalIdentityPolicy.mapPersistedTriggerStatus("LAUNCHED"))
                .isEqualTo(BundleArrivalLauncher.LaunchOutcome.LAUNCHED);
        assertThat(BundleArrivalIdentityPolicy.mapPersistedTriggerStatus("REJECTED"))
                .isEqualTo(BundleArrivalLauncher.LaunchOutcome.REJECTED);
        assertThat(BundleArrivalIdentityPolicy.mapPersistedTriggerStatus("GIVE_UP"))
                .isEqualTo(BundleArrivalLauncher.LaunchOutcome.REJECTED);
        assertThat(BundleArrivalIdentityPolicy.mapPersistedTriggerStatus("DUPLICATE"))
                .isEqualTo(BundleArrivalLauncher.LaunchOutcome.REJECTED);
        assertThat(BundleArrivalIdentityPolicy.mapPersistedTriggerStatus("ACCEPTED"))
                .isNull();
        assertThat(BundleArrivalIdentityPolicy.mapPersistedTriggerStatus(null)).isNull();

        assertThat(BundleArrivalIdentityPolicy.isTerminalBatchDayStatus("SETTLED"))
                .isTrue();
        assertThat(BundleArrivalIdentityPolicy.isTerminalBatchDayStatus("FAILED"))
                .isTrue();
        assertThat(BundleArrivalIdentityPolicy.isTerminalBatchDayStatus("SKIPPED"))
                .isTrue();
        assertThat(BundleArrivalIdentityPolicy.isTerminalBatchDayStatus("MANUAL_RELEASED"))
                .isTrue();
        assertThat(BundleArrivalIdentityPolicy.isTerminalBatchDayStatus("OPEN")).isFalse();
        assertThat(BundleArrivalIdentityPolicy.isTerminalBatchDayStatus(null)).isFalse();
    }

    private static FileGovernanceArrivalViews.ArrivalCandidateView candidate(
            long id, LocalDate bizDate, Object metadataJson) {
        return FileGovernanceArrivalViews.arrivalCandidate(new FileGovernanceViews.ArrivalCandidateRow(
                id,
                "t1",
                null,
                null,
                bizDate,
                null,
                null,
                null,
                metadataJson,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null));
    }
}
