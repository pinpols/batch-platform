package io.github.pinpols.batch.common.validation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.EdgeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.NodeSpec;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.Violation;
import io.github.pinpols.batch.common.validation.WorkflowTopologyValidator.ViolationCode;

@DisplayName("工作流拓扑校验内核（WF-END-03）：单入口、单出口、度数表、网关角色与条件边契约")
class WorkflowTopologyValidatorTest {

    @Test
    @DisplayName("合法串行直连（支持小写/自定义 START 与 END nodeCode）通过")
    void shouldPass_whenLinearWithCustomBoundaryCodes() {
        List<NodeSpec> nodes = List.of(
                node("begin_1", "START"),
                node("step_a", "JOB"),
                node("wait_b", "WAIT"),
                node("legacy_c", "TASK"),
                node("finish_1", "END"));
        List<EdgeSpec> edges = List.of(
                edge(0, "begin_1", "step_a", "ALWAYS", null),
                edge(1, "step_a", "wait_b", "SUCCESS", null),
                edge(2, "wait_b", "legacy_c", "SUCCESS", null),
                edge(3, "legacy_c", "finish_1", "SUCCESS", null));

        assertThat(WorkflowTopologyValidator.validate(nodes, edges)).isEmpty();
    }

    @Test
    @DisplayName("合法显式分叉 + 显式汇聚（ALL/ANY/N_OF）通过")
    void shouldPass_whenExplicitForkAndJoinGateways() {
        for (String joinParams : List.of(
                "{\"joinMode\":\"ALL\"}", "{\"joinMode\":\"ANY\"}", "{\"joinMode\":\"N_OF\",\"joinThreshold\":2}")) {
            List<NodeSpec> nodes = List.of(
                    node("START", "START"),
                    node("FORK", "GATEWAY"),
                    node("J1", "JOB"),
                    node("J2", "JOB"),
                    node("JOIN", "GATEWAY", joinParams, true),
                    node("END", "END"));
            List<EdgeSpec> edges = List.of(
                    edge(0, "START", "FORK", "ALWAYS", null),
                    edge(1, "FORK", "J1", "CONDITION", "amount >= 100"),
                    edge(2, "FORK", "J2", "CONDITION", "amount < 100"),
                    edge(3, "J1", "JOIN", "SUCCESS", null),
                    edge(4, "J2", "JOIN", "SUCCESS", null),
                    edge(5, "JOIN", "END", "ALWAYS", null));

            assertThat(WorkflowTopologyValidator.validate(nodes, edges))
                    .as(joinParams)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("合法业务节点双分支（SUCCESS/FAILURE）经显式 ANY 汇聚进单 END 通过")
    void shouldPass_whenFailureCompensationConvergesViaAnyGateway() {
        List<NodeSpec> nodes = List.of(
                node("START", "START"),
                node("MAIN", "JOB"),
                node("FALLBACK", "JOB"),
                node("JOIN", "GATEWAY", "{\"joinMode\":\"ANY\"}", true),
                node("END", "END"));
        List<EdgeSpec> edges = List.of(
                edge(0, "START", "MAIN", "ALWAYS", null),
                edge(1, "MAIN", "JOIN", "SUCCESS", null),
                edge(2, "MAIN", "FALLBACK", "FAILURE", null),
                edge(3, "FALLBACK", "JOIN", "SUCCESS", null),
                edge(4, "JOIN", "END", "ALWAYS", null));

        assertThat(WorkflowTopologyValidator.validate(nodes, edges)).isEmpty();
    }

    @Test
    @DisplayName("0 个或 2 个 START/END 以及禁用多余 END 均被拒绝")
    void shouldReject_invalidBoundaryCountsAndDisabledBoundaries() {
        // 0 START, 0 END, 0 executable
        assertThat(codesOf(List.of(), List.of()))
                .contains(
                        ViolationCode.MISSING_START, ViolationCode.MISSING_END, ViolationCode.MISSING_EXECUTABLE_NODE);

        // 2 START
        List<NodeSpec> twoStarts =
                List.of(node("s1", "START"), node("s2", "START"), node("j1", "JOB"), node("end", "END"));
        List<EdgeSpec> twoStartEdges = List.of(
                edge(0, "s1", "j1", "ALWAYS", null),
                edge(1, "s2", "j1", "ALWAYS", null),
                edge(2, "j1", "end", "SUCCESS", null));
        assertThat(codesOf(twoStarts, twoStartEdges)).contains(ViolationCode.MULTIPLE_START);

        // 两个 END（即使第二个 END 被禁用也不能绕过唯一性校验）
        List<NodeSpec> disabledExtraEnd = List.of(
                node("START", "START"), node("J1", "JOB"), node("END1", "END"), node("END2", "END", null, false));
        List<EdgeSpec> edges = List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "END1", "SUCCESS", null));
        assertThat(codesOf(disabledExtraEnd, edges)).contains(ViolationCode.MULTIPLE_END, ViolationCode.END_DISABLED);

        // Disabled START
        List<NodeSpec> disabledStart =
                List.of(node("START", "START", null, false), node("J1", "JOB"), node("END", "END"));
        assertThat(codesOf(
                        disabledStart,
                        List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "END", "SUCCESS", null))))
                .contains(ViolationCode.START_DISABLED, ViolationCode.EDGE_FROM_DISABLED_NODE);
    }

    @Test
    @DisplayName("空白 START -> END 骨架（0 可执行节点）被拒绝")
    void shouldReject_emptyStartToEndSkeleton() {
        List<NodeSpec> nodes = List.of(node("START", "START"), node("END", "END"));
        List<EdgeSpec> edges = List.of(edge(0, "START", "END", "ALWAYS", null));

        assertThat(codesOf(nodes, edges)).containsExactly(ViolationCode.MISSING_EXECUTABLE_NODE);
    }

    @Test
    @DisplayName("生效边连接禁用节点被拒绝；禁用节点配禁用边且生效子图合法时通过")
    void shouldEnforceActiveSubgraphConsistency() {
        List<NodeSpec> nodes =
                List.of(node("START", "START"), node("J1", "JOB"), node("J2", "JOB", null, false), node("END", "END"));
        List<EdgeSpec> danglingActiveEdge = List.of(
                edge(0, "START", "J1", "ALWAYS", null),
                edge(1, "J1", "END", "SUCCESS", null),
                edge(2, "J1", "J2", "FAILURE", null, true));
        assertThat(codesOf(nodes, danglingActiveEdge)).contains(ViolationCode.EDGE_TO_DISABLED_NODE);

        List<EdgeSpec> cleanDisabledEdge = List.of(
                edge(0, "START", "J1", "ALWAYS", null),
                edge(1, "J1", "END", "SUCCESS", null),
                edge(2, "J1", "J2", "FAILURE", null, false));
        assertThat(WorkflowTopologyValidator.validate(nodes, cleanDisabledEdge)).isEmpty();
    }

    @Test
    @DisplayName("START 多出边、END 多入边、业务节点隐式汇聚均被拒绝")
    void shouldReject_degreeViolationsOnStartEndAndExecutableNodes() {
        // START out=2
        List<NodeSpec> startMultiOut = List.of(
                node("START", "START"),
                node("J1", "JOB"),
                node("J2", "JOB"),
                node("JOIN", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                node("END", "END"));
        List<EdgeSpec> startMultiOutEdges = List.of(
                edge(0, "START", "J1", "ALWAYS", null),
                edge(1, "START", "J2", "ALWAYS", null),
                edge(2, "J1", "JOIN", "SUCCESS", null),
                edge(3, "J2", "JOIN", "SUCCESS", null),
                edge(4, "JOIN", "END", "ALWAYS", null));
        assertThat(codesOf(startMultiOut, startMultiOutEdges)).contains(ViolationCode.START_OUT_DEGREE_INVALID);

        // END in=2
        List<NodeSpec> endMultiIn = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY"),
                node("J1", "JOB"),
                node("J2", "JOB"),
                node("END", "END"));
        List<EdgeSpec> endMultiInEdges = List.of(
                edge(0, "START", "FORK", "ALWAYS", null),
                edge(1, "FORK", "J1", "ALWAYS", null),
                edge(2, "FORK", "J2", "ALWAYS", null),
                edge(3, "J1", "END", "SUCCESS", null),
                edge(4, "J2", "END", "SUCCESS", null));
        assertThat(codesOf(endMultiIn, endMultiInEdges)).contains(ViolationCode.END_IN_DEGREE_INVALID);

        // JOB in=2 (implicit join)
        List<NodeSpec> jobImplicitJoin = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY"),
                node("J1", "JOB"),
                node("J2", "JOB"),
                node("MERGE", "JOB"),
                node("END", "END"));
        List<EdgeSpec> jobImplicitJoinEdges = List.of(
                edge(0, "START", "FORK", "ALWAYS", null),
                edge(1, "FORK", "J1", "ALWAYS", null),
                edge(2, "FORK", "J2", "ALWAYS", null),
                edge(3, "J1", "MERGE", "SUCCESS", null),
                edge(4, "J2", "MERGE", "SUCCESS", null),
                edge(5, "MERGE", "END", "SUCCESS", null));
        assertThat(codesOf(jobImplicitJoin, jobImplicitJoinEdges)).contains(ViolationCode.EXECUTABLE_IN_DEGREE_INVALID);
    }

    @Test
    @DisplayName("混合网关（入>=2且出>=2）与空转网关（入=1且出=1）均被拒绝")
    void shouldReject_hybridAndPassthroughGateways() {
        // Hybrid gateway
        List<NodeSpec> hybridNodes = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY"),
                node("A", "JOB"),
                node("B", "JOB"),
                node("HYBRID", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                node("C", "JOB"),
                node("D", "JOB"),
                node("JOIN", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                node("END", "END"));
        List<EdgeSpec> hybridEdges = List.of(
                edge(0, "START", "FORK", "ALWAYS", null),
                edge(1, "FORK", "A", "ALWAYS", null),
                edge(2, "FORK", "B", "ALWAYS", null),
                edge(3, "A", "HYBRID", "SUCCESS", null),
                edge(4, "B", "HYBRID", "SUCCESS", null),
                edge(5, "HYBRID", "C", "ALWAYS", null),
                edge(6, "HYBRID", "D", "ALWAYS", null),
                edge(7, "C", "JOIN", "SUCCESS", null),
                edge(8, "D", "JOIN", "SUCCESS", null),
                edge(9, "JOIN", "END", "ALWAYS", null));
        assertThat(codesOf(hybridNodes, hybridEdges)).contains(ViolationCode.GATEWAY_HYBRID_FORBIDDEN);

        // Pass-through gateway
        List<NodeSpec> passthroughNodes =
                List.of(node("START", "START"), node("GW", "GATEWAY"), node("J1", "JOB"), node("END", "END"));
        List<EdgeSpec> passthroughEdges = List.of(
                edge(0, "START", "GW", "ALWAYS", null),
                edge(1, "GW", "J1", "ALWAYS", null),
                edge(2, "J1", "END", "SUCCESS", null));
        assertThat(codesOf(passthroughNodes, passthroughEdges)).contains(ViolationCode.GATEWAY_PASSTHROUGH_FORBIDDEN);
    }

    @Test
    @DisplayName("非汇聚节点禁配 joinMode/joinThreshold；汇聚网关缺 joinMode 或 N_OF 阈值越界被拒绝")
    void shouldEnforceJoinConfigRules() {
        // 分叉网关不允许配置 joinMode
        List<NodeSpec> forkWithJoinMode = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                node("J1", "JOB"),
                node("J2", "JOB"),
                node("JOIN", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                node("END", "END"));
        List<EdgeSpec> forkJoinEdges = List.of(
                edge(0, "START", "FORK", "ALWAYS", null),
                edge(1, "FORK", "J1", "ALWAYS", null),
                edge(2, "FORK", "J2", "ALWAYS", null),
                edge(3, "J1", "JOIN", "SUCCESS", null),
                edge(4, "J2", "JOIN", "SUCCESS", null),
                edge(5, "JOIN", "END", "ALWAYS", null));
        assertThat(codesOf(forkWithJoinMode, forkJoinEdges)).contains(ViolationCode.JOIN_MODE_FORBIDDEN_ON_NON_JOIN);

        // 业务 JOB 节点不允许配置 joinThreshold
        List<NodeSpec> jobWithThreshold =
                List.of(node("START", "START"), node("J1", "JOB", "{\"joinThreshold\":1}", true), node("END", "END"));
        List<EdgeSpec> linearEdges =
                List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "END", "SUCCESS", null));
        assertThat(codesOf(jobWithThreshold, linearEdges)).contains(ViolationCode.JOIN_THRESHOLD_FORBIDDEN_ON_NON_JOIN);

        // 汇聚网关缺少 joinMode（不得静默补默认值）
        List<NodeSpec> joinMissingMode = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY"),
                node("J1", "JOB"),
                node("J2", "JOB"),
                node("JOIN", "GATEWAY", "{}", true),
                node("END", "END"));
        assertThat(codesOf(joinMissingMode, forkJoinEdges)).contains(ViolationCode.JOIN_MODE_REQUIRED);

        // 汇聚网关 N_OF 阈值超出有效入度范围
        List<NodeSpec> joinBadThreshold = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY"),
                node("J1", "JOB"),
                node("J2", "JOB"),
                node("JOIN", "GATEWAY", "{\"joinMode\":\"N_OF\",\"joinThreshold\":3}", true),
                node("END", "END"));
        assertThat(codesOf(joinBadThreshold, forkJoinEdges)).contains(ViolationCode.JOIN_THRESHOLD_INVALID);
    }

    @Test
    @DisplayName("CONDITION 边缺表达式与非 CONDITION 边携带 conditionExpr 均被拒绝")
    void shouldEnforceConditionExprRules() {
        List<NodeSpec> nodes = List.of(node("START", "START"), node("J1", "JOB"), node("END", "END"));
        List<EdgeSpec> missingExpr =
                List.of(edge(0, "START", "J1", "CONDITION", "  "), edge(1, "J1", "END", "SUCCESS", null));
        assertThat(codesOf(nodes, missingExpr)).contains(ViolationCode.CONDITION_EXPR_REQUIRED);

        List<EdgeSpec> pollutedSuccessEdge =
                List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "END", "SUCCESS", "branch_a"));
        assertThat(codesOf(nodes, pollutedSuccessEdge))
                .contains(ViolationCode.CONDITION_EXPR_FORBIDDEN_ON_NON_CONDITION);
    }

    @Test
    @DisplayName("仅可执行节点（JOB/WAIT/TASK）允许拉出 FAILURE 边，START 与 GATEWAY 出边禁止 FAILURE")
    void shouldForbidFailureEdgeFromStartAndGateway_andAllowFromExecutableNodes() {
        List<NodeSpec> linear = List.of(node("START", "START"), node("J1", "JOB"), node("END", "END"));
        assertThat(codesOf(
                        linear,
                        List.of(edge(0, "START", "J1", "FAILURE", null), edge(1, "J1", "END", "SUCCESS", null))))
                .contains(ViolationCode.FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE);
        assertThat(codesOf(
                        linear, List.of(edge(0, "START", "J1", "ALWAYS", null), edge(1, "J1", "END", "FAILURE", null))))
                .doesNotContain(ViolationCode.FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE);

        List<NodeSpec> joinGraph = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY"),
                node("J1", "JOB"),
                node("J2", "JOB"),
                node("JOIN", "GATEWAY", "{\"joinMode\":\"ALL\"}", true),
                node("SUMMARY", "JOB"),
                node("END", "END"));
        List<EdgeSpec> gatewayFailureOut = List.of(
                edge(0, "START", "FORK", "ALWAYS", null),
                edge(1, "FORK", "J1", "ALWAYS", null),
                edge(2, "FORK", "J2", "ALWAYS", null),
                edge(3, "J1", "JOIN", "SUCCESS", null),
                edge(4, "J2", "JOIN", "SUCCESS", null),
                edge(5, "JOIN", "SUMMARY", "FAILURE", null),
                edge(6, "SUMMARY", "END", "SUCCESS", null));
        assertThat(codesOf(joinGraph, gatewayFailureOut))
                .contains(ViolationCode.FAILURE_EDGE_FORBIDDEN_FROM_NON_EXECUTABLE);
    }

    @Test
    @DisplayName("多 END 存量图依然诊断无法到达任何 END 的死路节点")
    void shouldStillDiagnoseDeadEnds_onMultiEndLegacyGraph() {
        List<NodeSpec> nodes = List.of(
                node("START", "START"),
                node("FORK", "GATEWAY"),
                node("J1", "JOB"),
                node("DEAD", "JOB"),
                node("END1", "END"),
                node("END2", "END"));
        List<EdgeSpec> edges = List.of(
                edge(0, "START", "FORK", "ALWAYS", null),
                edge(1, "FORK", "J1", "ALWAYS", null),
                edge(2, "FORK", "DEAD", "ALWAYS", null),
                edge(3, "J1", "END1", "SUCCESS", null),
                edge(4, "J1", "END2", "FAILURE", null));

        List<Violation> violations = WorkflowTopologyValidator.validate(nodes, edges);
        assertThat(violations).anyMatch(v -> v.code() == ViolationCode.MULTIPLE_END);
        assertThat(violations).anyMatch(v -> v.code() == ViolationCode.CANNOT_REACH_END && "DEAD".equals(v.nodeCode()));
    }

    @Test
    @DisplayName("未知 nodeType 与未知 edgeType 均被白名单显式拒绝")
    void shouldReject_unknownNodeTypeAndEdgeType() {
        List<NodeSpec> badNodeType = List.of(node("START", "START"), node("X", "BOGUS_TYPE"), node("END", "END"));
        List<EdgeSpec> linear = List.of(edge(0, "START", "X", "ALWAYS", null), edge(1, "X", "END", "SUCCESS", null));
        assertThat(codesOf(badNodeType, linear)).contains(ViolationCode.INVALID_NODE_TYPE);

        List<NodeSpec> validNodes = List.of(node("START", "START"), node("J1", "JOB"), node("END", "END"));
        List<EdgeSpec> badEdgeType =
                List.of(edge(0, "START", "J1", "NORMAL", null), edge(1, "J1", "END", "SUCCESS", null));
        assertThat(codesOf(validNodes, badEdgeType)).contains(ViolationCode.INVALID_EDGE_TYPE);
    }

    private static List<ViolationCode> codesOf(List<NodeSpec> nodes, List<EdgeSpec> edges) {
        return WorkflowTopologyValidator.validate(nodes, edges).stream()
                .map(Violation::code)
                .toList();
    }

    private static NodeSpec node(String code, String type) {
        return new NodeSpec(code, type, null, true);
    }

    private static NodeSpec node(String code, String type, String params, boolean enabled) {
        return new NodeSpec(code, type, params, enabled);
    }

    private static EdgeSpec edge(int idx, String from, String to, String edgeType, String conditionExpr) {
        return new EdgeSpec(idx, from, to, edgeType, conditionExpr, true);
    }

    private static EdgeSpec edge(
            int idx, String from, String to, String edgeType, String conditionExpr, boolean enabled) {
        return new EdgeSpec(idx, from, to, edgeType, conditionExpr, enabled);
    }
}
