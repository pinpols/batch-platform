package io.github.pinpols.batch.orchestrator.application.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.orchestrator.application.service.governance.CompensationDecisionPolicy.PriorApprovalAction;
import io.github.pinpols.batch.orchestrator.domain.command.CompensationSubmitCommand;

@DisplayName("补偿命令准入、冲突目标与幂等审批重入纯策略真值表")
class CompensationDecisionPolicyTest {

    @ParameterizedTest(name = "type={0}, targetId={1}, relatedFileId={2} -> {3}")
    @CsvSource({
        "JOB, 100, 200, 100",
        "WORKFLOW_NODE, 101, , 101",
        "STEP, 102, , 102",
        "PARTITION, 103, , 103",
        "DLQ, 104, , 104",
        "FILE, 105, 205, 205",
        "FILE, 105, , 105",
        "BATCH, 106, 206, "
    })
    @DisplayName("按补偿类型推导运行中冲突目标 ID")
    void shouldResolveConflictTargetId(String type, Long targetId, Long relatedFileId, Long expected) {
        assertThat(CompensationDecisionPolicy.resolveConflictTargetId(type, targetId, relatedFileId))
                .isEqualTo(expected);
    }

    @ParameterizedTest(name = "priorFp={0}, reqFp={1}, status={2} -> {3}")
    @CsvSource({
        "fp-1, fp-1, SUCCESS, REUSE_EXISTING_SUCCESS",
        "fp-1, fp-1, RUNNING, REJECT_ALREADY_SUBMITTED",
        "fp-1, fp-1, FAILED, REJECT_ALREADY_SUBMITTED",
        "fp-1, fp-2, SUCCESS, REJECT_FINGERPRINT_MISMATCH",
        " , fp-1, SUCCESS, REJECT_FINGERPRINT_MISMATCH"
    })
    @DisplayName("已审批补偿命令幂等重入裁定真值表")
    void shouldEvaluatePriorApprovedCommand(String priorFp, String reqFp, String status, PriorApprovalAction expected) {
        assertThat(CompensationDecisionPolicy.evaluatePriorApprovedCommand(priorFp, reqFp, status))
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("WORKFLOW_NODE 缺少来源绑定或操作人原因时拒绝，字段完整时放行")
    void shouldValidateWorkflowNodeCommandFields() {
        CompensationSubmitCommand missingTenant =
                CompensationSubmitCommand.builder().compensationType("JOB").build();
        assertThatThrownBy(() -> CompensationDecisionPolicy.validateCommandFields(missingTenant))
                .isInstanceOf(BizException.class);

        CompensationSubmitCommand mismatchTarget = CompensationSubmitCommand.builder()
                .tenantId("t1")
                .compensationType("workflow_node")
                .targetId(10L)
                .sourceWorkflowRunId(1L)
                .sourceWorkflowNodeRunId(11L)
                .replayOperationId(2L)
                .operatorId("op1")
                .reason("retry")
                .build();
        assertThatThrownBy(() -> CompensationDecisionPolicy.validateCommandFields(mismatchTarget))
                .isInstanceOf(BizException.class);

        CompensationSubmitCommand missingReason = CompensationSubmitCommand.builder()
                .tenantId("t1")
                .compensationType("WORKFLOW_NODE")
                .targetId(10L)
                .sourceWorkflowRunId(1L)
                .sourceWorkflowNodeRunId(10L)
                .replayOperationId(2L)
                .operatorId("op1")
                .reason(" ")
                .build();
        assertThatThrownBy(() -> CompensationDecisionPolicy.validateCommandFields(missingReason))
                .isInstanceOf(BizException.class);

        CompensationSubmitCommand valid = CompensationSubmitCommand.builder()
                .tenantId("t1")
                .compensationType(" workflow_node ")
                .targetId(10L)
                .sourceWorkflowRunId(1L)
                .sourceWorkflowNodeRunId(10L)
                .replayOperationId(2L)
                .operatorId("op1")
                .reason("verified")
                .build();
        CompensationDecisionPolicy.validateCommandFields(valid);
        assertThat(CompensationDecisionPolicy.normalizeType(valid.compensationType()))
                .isEqualTo("WORKFLOW_NODE");
    }
}
