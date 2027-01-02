package io.github.pinpols.batch.orchestrator.application.service.workflow;

import java.util.Locale;

import io.github.pinpols.batch.common.enums.WorkflowJoinMode;
import io.github.pinpols.batch.common.enums.WorkflowNodeType;
import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 工作流节点 Join 满足性、不可达跳过判定与节点派发分流的无 I/O 纯策略类。
 *
 * <p>零 Spring 注解、零数据库/时钟/外部依赖；所有事务边界、行锁重读、CAS 更新与 Outbox 落库仍由原服务编排。
 */
public final class WorkflowNodeJoinAndDispatchDecisionPolicy {

    private WorkflowNodeJoinAndDispatchDecisionPolicy() {}

    /** 归一化后的节点 Join 规则（ALL / ANY / N_OF）。 */
    public record JoinRule(WorkflowJoinMode joinMode, int joinThreshold) {}

    /** 节点派发目标类型（与 {@link DefaultWorkflowNodeDispatchService} 原分支语义 1:1 对齐）。 */
    public enum DispatchRoute {
        END_TERMINAL,
        GATEWAY,
        JOB,
        WAIT,
        LEGACY_TASK
    }

    /**
     * 按节点配置与入边总数推导 Join 规则。
     *
     * @param joinModeCode 节点参数中的 {@code joinMode}（空或未知时回退 {@link WorkflowJoinMode#ALL}）
     * @param parsedThreshold 节点参数中的 {@code joinThreshold}（空或非正数时按入边总数处理）
     * @param incomingEdgeCount 入边总数（小于 1 时按 1 兜底）
     */
    public static JoinRule resolveJoinRule(String joinModeCode, Integer parsedThreshold, int incomingEdgeCount) {
        int minimumIncoming = Math.max(1, incomingEdgeCount);
        WorkflowJoinMode joinMode = WorkflowJoinMode.fromCode(joinModeCode);
        if (joinMode == WorkflowJoinMode.ALL) {
            return new JoinRule(joinMode, minimumIncoming);
        }
        if (joinMode == WorkflowJoinMode.ANY) {
            return new JoinRule(joinMode, 1);
        }
        int threshold = parsedThreshold == null || parsedThreshold <= 0 ? minimumIncoming : parsedThreshold;
        return new JoinRule(joinMode, Math.min(threshold, minimumIncoming));
    }

    /** 判断当前已命中入边数是否已满足 Join 规则。 */
    public static boolean isJoinSatisfied(JoinRule joinRule, int matchedCount, int incomingEdgeCount) {
        return switch (joinRule.joinMode()) {
            case ALL -> matchedCount == incomingEdgeCount;
            case ANY -> matchedCount >= 1;
            case N_OF -> matchedCount >= joinRule.joinThreshold();
        };
    }

    /**
     * 判断节点是否已注定不可触发（用于下游 SKIP 级联传播）。
     *
     * <p>只有全部入边上游均已进入终态且命中数仍不满足 Join 规则时才判定为不可触发。
     */
    public static boolean canNeverFire(JoinRule joinRule, int terminalCount, int matchedCount, int incomingEdgeCount) {
        if (incomingEdgeCount <= 0 || terminalCount != incomingEdgeCount) {
            return false;
        }
        return !isJoinSatisfied(joinRule, matchedCount, incomingEdgeCount);
    }

    /** 将节点类型编码路由为派发目标分类。 */
    public static DispatchRoute resolveDispatchRoute(String nodeType) {
        if (EmptyValues.isBlank(nodeType)) {
            return DispatchRoute.LEGACY_TASK;
        }
        String normalized = nodeType.trim().toUpperCase(Locale.ROOT);
        if (WorkflowNodeType.END.code().equals(normalized)) {
            return DispatchRoute.END_TERMINAL;
        }
        if (WorkflowNodeType.GATEWAY.code().equals(normalized)
                || WorkflowNodeType.START.code().equals(normalized)) {
            return DispatchRoute.GATEWAY;
        }
        if (WorkflowNodeType.JOB.code().equals(normalized)) {
            return DispatchRoute.JOB;
        }
        if (WorkflowNodeType.WAIT.code().equals(normalized)) {
            return DispatchRoute.WAIT;
        }
        return DispatchRoute.LEGACY_TASK;
    }
}
