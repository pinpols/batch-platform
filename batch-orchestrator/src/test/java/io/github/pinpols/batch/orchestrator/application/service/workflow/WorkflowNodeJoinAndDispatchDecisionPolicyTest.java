package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.pinpols.batch.common.enums.WorkflowJoinMode;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowNodeJoinAndDispatchDecisionPolicy.DispatchRoute;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowNodeJoinAndDispatchDecisionPolicy.JoinRule;

@DisplayName("工作流节点 Join 与派发分流纯策略真值表")
class WorkflowNodeJoinAndDispatchDecisionPolicyTest {

    @ParameterizedTest(name = "mode={0}, threshold={1}, incoming={2} -> {3}/{4}")
    @CsvSource({
        "ALL, , 3, ALL, 3",
        "ALL, 2, 0, ALL, 1",
        "ANY, 3, 4, ANY, 1",
        "N_OF, 2, 4, N_OF, 2",
        "N_OF, 0, 3, N_OF, 3",
        "N_OF, -1, 3, N_OF, 3",
        "N_OF, 9, 3, N_OF, 3",
        " , 2, 3, ALL, 3"
    })
    @DisplayName("JoinRule 归一化：边界阈值、零入边与空模式回退")
    void shouldNormalizeJoinRule(
            String modeCode,
            Integer parsedThreshold,
            int incoming,
            WorkflowJoinMode expectedMode,
            int expectedThreshold) {
        JoinRule rule = WorkflowNodeJoinAndDispatchDecisionPolicy.resolveJoinRule(modeCode, parsedThreshold, incoming);
        assertThat(rule.joinMode()).isEqualTo(expectedMode);
        assertThat(rule.joinThreshold()).isEqualTo(expectedThreshold);
    }

    @ParameterizedTest(
            name =
                    "mode={0}, threshold={1}, terminal={2}, matched={3}, incoming={4} -> satisfied={5}, canNeverFire={6}")
    @CsvSource({
        "ALL, 3, 3, 3, 3, true, false",
        "ALL, 3, 2, 2, 3, false, false",
        "ALL, 3, 3, 2, 3, false, true",
        "ANY, 1, 1, 1, 3, true, false",
        "ANY, 1, 2, 0, 3, false, false",
        "ANY, 1, 3, 0, 3, false, true",
        "N_OF, 2, 2, 2, 3, true, false",
        "N_OF, 2, 2, 1, 3, false, false",
        "N_OF, 2, 3, 1, 3, false, true",
        "ALL, 1, 0, 0, 0, true, false"
    })
    @DisplayName("Join 满足性与下游 SKIP 不可达判定真值表")
    void shouldEvaluateJoinSatisfactionAndCanNeverFire(
            WorkflowJoinMode mode,
            int threshold,
            int terminalCount,
            int matchedCount,
            int incomingEdgeCount,
            boolean expectedSatisfied,
            boolean expectedCanNeverFire) {
        JoinRule rule = new JoinRule(mode, threshold);
        assertThat(WorkflowNodeJoinAndDispatchDecisionPolicy.isJoinSatisfied(rule, matchedCount, incomingEdgeCount))
                .isEqualTo(expectedSatisfied);
        assertThat(WorkflowNodeJoinAndDispatchDecisionPolicy.canNeverFire(
                        rule, terminalCount, matchedCount, incomingEdgeCount))
                .isEqualTo(expectedCanNeverFire);
    }

    @ParameterizedTest(name = "nodeType={0} -> {1}")
    @CsvSource({
        "END, END_TERMINAL",
        "GATEWAY, GATEWAY",
        "START, GATEWAY",
        "JOB, JOB",
        "WAIT, WAIT",
        "TASK, LEGACY_TASK",
        "' ', LEGACY_TASK"
    })
    @DisplayName("节点类型派发分流真值表（控制节点、作业节点、等待节点与遗留任务节点）")
    void shouldResolveDispatchRoute(String nodeType, DispatchRoute expectedRoute) {
        assertThat(WorkflowNodeJoinAndDispatchDecisionPolicy.resolveDispatchRoute(nodeType))
                .isEqualTo(expectedRoute);
    }
}
