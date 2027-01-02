package io.github.pinpols.batch.orchestrator.application.service.governance;

import java.util.Locale;

import io.github.pinpols.batch.common.enums.CompensationCommandStatus;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.domain.command.CompensationSubmitCommand;

/**
 * 补偿命令准入校验、冲突目标归属与已审批幂等重入的无 I/O 纯策略类。
 *
 * <p>零 Spring 注解、零 Mapper/Clock/I/O；所有外层事务、实例锁、重读与审计落库均保留在 {@link DefaultCompensationService}。
 */
public final class CompensationDecisionPolicy {

    private CompensationDecisionPolicy() {}

    /** 已审批补偿命令的幂等重入裁定结果。 */
    public enum PriorApprovalAction {
        REUSE_EXISTING_SUCCESS,
        REJECT_FINGERPRINT_MISMATCH,
        REJECT_ALREADY_SUBMITTED
    }

    /** 规范化补偿类型编码（去空白并大写；空值返回 null）。 */
    public static String normalizeType(String compensationType) {
        if (compensationType == null) {
            return null;
        }
        return compensationType.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * 校验补偿命令基础字段与 WORKFLOW_NODE 重放来源/审批上下文约束（不含数据库引用查询）。
     */
    public static void validateCommandFields(CompensationSubmitCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("compensation command is required");
        }
        if (!EmptyValues.hasText(command.tenantId())) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.common.tenant_id_required");
        }
        if (!EmptyValues.hasText(command.compensationType())) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.compensation.type_required");
        }
        String normalizedCompensationType = normalizeType(command.compensationType());
        if (!"WORKFLOW_NODE".equals(normalizedCompensationType)) {
            return;
        }
        boolean sourceIncomplete = command.targetId() == null
                || command.sourceWorkflowRunId() == null
                || command.sourceWorkflowNodeRunId() == null
                || command.replayOperationId() == null
                || !command.targetId().equals(command.sourceWorkflowNodeRunId());
        if (sourceIncomplete) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.workflow.replay_source_required");
        }
        if (!EmptyValues.hasText(command.operatorId()) || !EmptyValues.hasText(command.reason())) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.workflow.replay_operator_reason_required");
        }
    }

    /** 解析运行中冲突检查的目标 ID（与原 conflictTargetResolvers 语义 1:1 对齐）。 */
    public static Long resolveConflictTargetId(String normalizedType, Long targetId, Long relatedFileId) {
        if (normalizedType == null) {
            return null;
        }
        return switch (normalizedType) {
            case "JOB", "WORKFLOW_NODE", "STEP", "PARTITION", "DLQ" -> targetId;
            case "FILE" -> relatedFileId != null ? relatedFileId : targetId;
            default -> null;
        };
    }

    /** 根据既有审批命令的指纹与状态裁定本次提交动作。 */
    public static PriorApprovalAction evaluatePriorApprovedCommand(
            String priorFingerprint, String requestFingerprint, String priorStatus) {
        if (requestFingerprint == null || !requestFingerprint.equals(priorFingerprint)) {
            return PriorApprovalAction.REJECT_FINGERPRINT_MISMATCH;
        }
        if (CompensationCommandStatus.SUCCESS.code().equals(priorStatus)) {
            return PriorApprovalAction.REUSE_EXISTING_SUCCESS;
        }
        return PriorApprovalAction.REJECT_ALREADY_SUBMITTED;
    }
}
