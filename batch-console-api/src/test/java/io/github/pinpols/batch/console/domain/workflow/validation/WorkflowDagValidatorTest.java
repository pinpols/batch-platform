package io.github.pinpols.batch.console.domain.workflow.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest.EdgeItem;
import io.github.pinpols.batch.console.domain.workflow.application.contract.request.WorkflowDefinitionSaveRequest.NodeItem;

/**
 * 纯单测 WorkflowDagValidator(no Spring),每条规则一个 case + 成功路径 + 边界。
 *
 * <p>FILE_STEP 已从 Workflow 节点契约移除，并由校验器显式拒绝。
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("编排 DAG 校验: 节点拓扑、网关汇聚与跨编排环检测")
class WorkflowDagValidatorTest {

    private static final String TENANT = "ta";

    @InjectMocks
    private WorkflowDagValidator validator;

    @Test
    @DisplayName("成功:START → JOB → END 三节点链路 + JOB 引用合法")
    void shouldPass_whenMinimalValidDag() {
        // 准备
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("start", "START"), jobNode("j1", "job_code_1"), node("end", "END")));
        req.setEdges(Arrays.asList(edge("start", "j1"), edge("j1", "end")));

        // 执行并断言
        assertThatCode(() -> validator.validate(TENANT, req)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("包含审批类型节点时保存前校验抛参数非法异常")
    void shouldReject_whenApprovalNodePresent() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(List.of(node("start", "START"), node("review", "APPROVAL"), node("end", "END")));
        req.setEdges(List.of(edge("start", "review"), edge("review", "end")));

        assertBizError(req, "error.common.invalid_argument_detail");
    }

    @Test
    @DisplayName("总节点数超安全上限 650 → VALIDATION_ERROR too_many_nodes")
    void shouldFail_whenTooManyNodes() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        List<NodeItem> nodes = new ArrayList<>();
        nodes.add(node("start", "START"));
        nodes.add(node("end", "END"));
        for (int i = 0; i < WorkflowDagValidator.MAX_NODES; i++) {
            nodes.add(node("n" + i, "GATEWAY"));
        }
        req.setNodes(nodes);
        req.setEdges(List.of(edge("start", "end")));

        assertBizError(req, "error.workflow.dag.too_many_nodes");
    }

    @Test
    @DisplayName("作业节点数恰为 300 且含控制节点放行；超 300 个作业节点拒绝 too_many_job_nodes")
    void shouldAllow300JobNodesWithControlNodes_andReject301JobNodes() {
        WorkflowDefinitionSaveRequest okReq = baseRequest();
        List<NodeItem> okNodes = new ArrayList<>();
        List<EdgeItem> okEdges = new ArrayList<>();
        okNodes.add(node("START", "START"));
        okNodes.add(node("FORK", "GATEWAY"));
        okEdges.add(edge("START", "FORK"));
        NodeItem join = node("JOIN", "GATEWAY");
        join.setNodeParams("{\"joinMode\":\"ALL\"}");
        for (int i = 0; i < WorkflowDagValidator.MAX_JOB_NODES; i++) {
            NodeItem job = node("J" + i, "JOB");
            job.setRelatedJobCode("JOB_" + i);
            okNodes.add(job);
            okEdges.add(edge("FORK", "J" + i));
            okEdges.add(edge("J" + i, "JOIN"));
        }
        okNodes.add(join);
        okNodes.add(node("END", "END"));
        okEdges.add(edge("JOIN", "END"));
        okReq.setNodes(okNodes);
        okReq.setEdges(okEdges);
        validator.validate("t1", okReq);

        NodeItem extraJob = node("J300", "JOB");
        extraJob.setRelatedJobCode("JOB_300");
        okNodes.add(extraJob);
        assertBizError(okReq, "error.workflow.dag.too_many_job_nodes");
    }

    @Test
    @DisplayName("nodeCode 重复 → duplicate_node_code")
    void shouldFail_whenDuplicateNodeCode() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("start", "START"), node("dup", "TASK"), node("dup", "END")));
        req.setEdges(Arrays.asList(edge("start", "dup")));

        assertBizError(req, "error.workflow.dag.duplicate_node_code");
    }

    @Test
    @DisplayName("缺 START → start_count_invalid")
    void shouldFail_whenMissingStart() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("a", "TASK"), node("end", "END")));
        req.setEdges(List.of(edge("a", "end")));

        assertBizError(req, "error.workflow.dag.start_count_invalid");
    }

    @Test
    @DisplayName("多个 START → start_count_invalid")
    void shouldFail_whenMultipleStarts() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("s1", "START"), node("s2", "START"), node("end", "END")));
        req.setEdges(Arrays.asList(edge("s1", "end"), edge("s2", "end")));

        assertBizError(req, "error.workflow.dag.start_count_invalid");
    }

    @Test
    @DisplayName("缺 END → missing_end")
    void shouldFail_whenMissingEnd() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("start", "START"), node("a", "TASK")));
        req.setEdges(List.of(edge("start", "a")));

        assertBizError(req, "error.workflow.dag.missing_end");
    }

    @Test
    @DisplayName("边引用未知 from 节点 → edge_from_unknown")
    void shouldFail_whenEdgeFromUnknown() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("start", "START"), node("end", "END")));
        req.setEdges(List.of(edge("ghost", "end")));

        assertBizError(req, "error.workflow.dag.edge_from_unknown");
    }

    @Test
    @DisplayName("边引用未知 to 节点 → edge_to_unknown")
    void shouldFail_whenEdgeToUnknown() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("start", "START"), node("end", "END")));
        req.setEdges(List.of(edge("start", "ghost")));

        assertBizError(req, "error.workflow.dag.edge_to_unknown");
    }

    @Test
    @DisplayName("DAG 含环 → cycle_detected")
    void shouldFail_whenCycleDetected() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("start", "START"), node("a", "TASK"), node("b", "TASK"), node("end", "END")));
        req.setEdges(Arrays.asList(edge("start", "a"), edge("a", "b"), edge("b", "a"), edge("a", "end")));

        assertBizError(req, "error.workflow.dag.cycle_detected");
    }

    @Test
    @DisplayName("孤立节点(未从 START 可达)→ node_unreachable")
    void shouldFail_whenNodeUnreachable() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("start", "START"), node("end", "END"), node("orphan", "TASK")));
        req.setEdges(List.of(edge("start", "end")));

        assertBizError(req, "error.workflow.dag.node_unreachable");
    }

    @Test
    @DisplayName("死路节点无法到达 END → node_cannot_reach_end")
    void shouldFail_whenNodeCannotReachEnd() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(
                node("start", "START"),
                node("fork", "GATEWAY"),
                jobNode("j1", "job_a"),
                node("dead", "WAIT"),
                node("end", "END")));
        req.setEdges(Arrays.asList(edge("start", "fork"), edge("fork", "j1"), edge("fork", "dead"), edge("j1", "end")));

        assertBizError(req, "error.workflow.dag.node_cannot_reach_end");
    }

    @Test
    @DisplayName("JOB 节点 related_job_code 空 → job_related_code_missing")
    void shouldFail_whenJobRelatedCodeMissing() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        NodeItem job = node("j1", "JOB");
        // 不设置 relatedJobCode
        req.setNodes(Arrays.asList(node("start", "START"), job, node("end", "END")));
        req.setEdges(Arrays.asList(edge("start", "j1"), edge("j1", "end")));

        assertBizError(req, "error.workflow.dag.job_related_code_missing");
    }

    @Test
    @DisplayName("FILE_STEP 节点在新 Workflow 定义中已退役")
    void shouldFail_whenFileStepPipelineCodeMissing() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        NodeItem fs = node("fs", "FILE_STEP");
        req.setNodes(Arrays.asList(node("start", "START"), fs, node("end", "END")));
        req.setEdges(Arrays.asList(edge("start", "fs"), edge("fs", "end")));

        assertBizError(req, "error.workflow.dag.file_step_retired");
    }

    @Test
    @DisplayName("不含任何 JOB 节点的空 DAG(START → END) → VALIDATION_ERROR")
    void shouldReject_whenNoJobNodePresent() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(Arrays.asList(node("start", "START"), node("end", "END")));
        req.setEdges(List.of(edge("start", "end")));

        assertBizError(req, "error.common.invalid_argument_detail");
    }

    @Test
    @DisplayName("汇聚 GATEWAY 单出边 + N_OF 配置 → 通过")
    void shouldPass_whenJoinGatewayHasSingleOutgoingEdge() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        NodeItem fork = node("fork", "GATEWAY");
        NodeItem gw = node("gw", "GATEWAY");
        gw.setNodeParams("{\"joinMode\":\"N_OF\",\"joinThreshold\":2}");
        req.setNodes(Arrays.asList(
                node("start", "START"), fork, jobNode("a", "job_a"), jobNode("b", "job_b"), gw, node("end", "END")));
        req.setEdges(Arrays.asList(
                edge("start", "fork"),
                edge("fork", "a"),
                edge("fork", "b"),
                edge("a", "gw"),
                edge("b", "gw"),
                edge("gw", "end")));

        assertThatCode(() -> validator.validate(TENANT, req)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("汇聚 GATEWAY 缺 joinMode → gateway_join_mode_missing")
    void shouldFail_whenJoinModeMissing() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        NodeItem fork = node("fork", "GATEWAY");
        NodeItem gw = node("gw", "GATEWAY");
        gw.setNodeParams("{}");
        req.setNodes(Arrays.asList(
                node("start", "START"), fork, node("a", "TASK"), node("b", "TASK"), gw, node("end", "END")));
        req.setEdges(Arrays.asList(
                edge("start", "fork"),
                edge("fork", "a"),
                edge("fork", "b"),
                edge("a", "gw"),
                edge("b", "gw"),
                edge("gw", "end")));

        assertBizError(req, "error.workflow.dag.gateway_join_mode_missing");
    }

    @Test
    @DisplayName("分支 GATEWAY 无 joinMode 且出度 = 2 经显式汇聚进单 END → 通过")
    void shouldPass_whenBranchGatewayHasTwoOutgoingEdges() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        NodeItem fork = node("fork", "GATEWAY");
        fork.setNodeParams("{}");
        NodeItem join = node("join", "GATEWAY");
        join.setNodeParams("{\"joinMode\":\"ALL\"}");
        req.setNodes(Arrays.asList(
                node("start", "START"), fork, jobNode("a", "job_a"), jobNode("b", "job_b"), join, node("end", "END")));
        req.setEdges(Arrays.asList(
                edge("start", "fork"),
                edge("fork", "a"),
                edge("fork", "b"),
                edge("a", "join"),
                edge("b", "join"),
                edge("join", "end")));

        assertThatCode(() -> validator.validate(TENANT, req)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("单入边分叉网关禁止配置 joinMode")
    void shouldRejectJoinModeOnForkGateway() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        NodeItem fork = node("fork", "GATEWAY");
        fork.setNodeParams("{\"joinMode\":\"ALL\"}");
        NodeItem join = node("join", "GATEWAY");
        join.setNodeParams("{\"joinMode\":\"ALL\"}");
        req.setNodes(Arrays.asList(
                node("start", "START"), fork, node("a", "TASK"), node("b", "TASK"), join, node("end", "END")));
        req.setEdges(Arrays.asList(
                edge("start", "fork"),
                edge("fork", "a"),
                edge("fork", "b"),
                edge("a", "join"),
                edge("b", "join"),
                edge("join", "end")));
        assertBizError(req, "error.workflow.dag.join_config_forbidden_on_non_join");
    }

    @Test
    @DisplayName("汇聚 GATEWAY N_OF 阈值超过入度 → gateway_join_threshold_invalid")
    void shouldFail_whenJoinThresholdExceedsIncomingCount() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        NodeItem fork = node("fork", "GATEWAY");
        NodeItem gw = node("gw", "GATEWAY");
        gw.setNodeParams("{\"joinMode\":\"N_OF\",\"joinThreshold\":3}");
        req.setNodes(Arrays.asList(
                node("start", "START"), fork, node("a", "TASK"), node("b", "TASK"), gw, node("end", "END")));
        req.setEdges(Arrays.asList(
                edge("start", "fork"),
                edge("fork", "a"),
                edge("fork", "b"),
                edge("a", "gw"),
                edge("b", "gw"),
                edge("gw", "end")));

        assertBizError(req, "error.workflow.dag.gateway_join_threshold_invalid");
    }

    @Test
    @DisplayName("汇聚阈值的小数与溢出值不能截断成有效整数")
    void shouldRejectFractionalOrOverflowJoinThreshold() {
        for (String threshold : List.of("1.5", "4294967297")) {
            WorkflowDefinitionSaveRequest req = baseRequest();
            NodeItem fork = node("fork", "GATEWAY");
            NodeItem gw = node("gw", "GATEWAY");
            gw.setNodeParams("{\"joinMode\":\"N_OF\",\"joinThreshold\":" + threshold + "}");
            req.setNodes(Arrays.asList(
                    node("start", "START"), fork, node("a", "TASK"), node("b", "TASK"), gw, node("end", "END")));
            req.setEdges(Arrays.asList(
                    edge("start", "fork"),
                    edge("fork", "a"),
                    edge("fork", "b"),
                    edge("a", "gw"),
                    edge("b", "gw"),
                    edge("gw", "end")));
            assertBizError(req, "error.workflow.dag.gateway_join_threshold_invalid");
        }
    }

    @Test
    @DisplayName("业务节点隐式多入边或配置 joinMode/joinThreshold 均被拒绝")
    void shouldRejectImplicitJoinAndJoinConfigOnTask() {
        WorkflowDefinitionSaveRequest implicitJoin = baseRequest();
        NodeItem fork = node("fork", "GATEWAY");
        implicitJoin.setNodes(Arrays.asList(
                node("start", "START"),
                fork,
                node("a", "TASK"),
                node("b", "TASK"),
                node("join", "TASK"),
                node("end", "END")));
        implicitJoin.setEdges(Arrays.asList(
                edge("start", "fork"),
                edge("fork", "a"),
                edge("fork", "b"),
                edge("a", "join"),
                edge("b", "join"),
                edge("join", "end")));
        assertBizError(implicitJoin, "error.workflow.dag.executable_degree_invalid");

        for (String params : List.of("{\"joinMode\":\"ALL\"}", "{\"joinThreshold\":1}")) {
            WorkflowDefinitionSaveRequest req = baseRequest();
            NodeItem task = node("t1", "TASK");
            task.setNodeParams(params);
            req.setNodes(Arrays.asList(node("start", "START"), task, node("end", "END")));
            req.setEdges(Arrays.asList(edge("start", "t1"), edge("t1", "end")));
            assertBizError(req, "error.workflow.dag.join_config_forbidden_on_non_join");
        }
    }

    @Test
    @DisplayName("多个 END、混合网关、空转网关、未知枚举与非 CONDITION 边携带 conditionExpr 均被拒绝")
    void shouldReject_wfEnd03Violations() {
        // 多个 END 节点被拒绝
        WorkflowDefinitionSaveRequest multiEnd = baseRequest();
        multiEnd.setNodes(
                List.of(node("start", "START"), jobNode("j1", "job_1"), node("e1", "END"), node("e2", "END")));
        multiEnd.setEdges(List.of(edge("start", "j1"), edge("j1", "e1"), edge("j1", "e2")));
        assertBizError(multiEnd, "error.workflow.dag.multiple_end");

        // 空转网关（1 入 1 出）被拒绝
        WorkflowDefinitionSaveRequest passthrough = baseRequest();
        passthrough.setNodes(
                List.of(node("start", "START"), node("gw", "GATEWAY"), jobNode("j1", "job_1"), node("end", "END")));
        passthrough.setEdges(List.of(edge("start", "gw"), edge("gw", "j1"), edge("j1", "end")));
        assertBizError(passthrough, "error.workflow.dag.gateway_passthrough_forbidden");

        // 非 CONDITION 边禁止携带 conditionExpr
        WorkflowDefinitionSaveRequest pollutedEdge = baseRequest();
        EdgeItem e2 = edge("j1", "end");
        e2.setEdgeType("SUCCESS");
        e2.setConditionExpr("branch_label");
        pollutedEdge.setNodes(List.of(node("start", "START"), jobNode("j1", "job_1"), node("end", "END")));
        pollutedEdge.setEdges(List.of(edge("start", "j1"), e2));
        assertBizError(pollutedEdge, "error.workflow.dag.condition_expr_forbidden_on_non_condition");

        // 未知节点类型与未知边类型被白名单拒绝
        WorkflowDefinitionSaveRequest badNodeType = baseRequest();
        badNodeType.setNodes(List.of(node("start", "START"), node("x", "CUSTOM_TYPE"), node("end", "END")));
        badNodeType.setEdges(List.of(edge("start", "x"), edge("x", "end")));
        assertBizError(badNodeType, "error.workflow.dag.invalid_node_type");

        WorkflowDefinitionSaveRequest badEdgeType = baseRequest();
        EdgeItem normalEdge = edge("j1", "end");
        normalEdge.setEdgeType("NORMAL");
        badEdgeType.setNodes(List.of(node("start", "START"), jobNode("j1", "job_1"), node("end", "END")));
        badEdgeType.setEdges(List.of(edge("start", "j1"), normalEdge));
        assertBizError(badEdgeType, "error.workflow.dag.invalid_edge_type");
    }

    @Test
    @DisplayName("写入校验区分存量 TASK 保留与新建/复制新增 TASK 拒绝")
    void shouldEnforceLegacyTaskRetentionInValidateForWrite() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        req.setNodes(List.of(node("START", "START"), node("legacy_t1", "TASK"), node("END", "END")));
        req.setEdges(List.of(edge("START", "legacy_t1"), edge("legacy_t1", "END")));

        assertThatThrownBy(() -> validator.validateForWrite(TENANT, req, Set.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(ResultCode.VALIDATION_ERROR);
                    assertThat(ex.getMessageKey()).isEqualTo("error.workflow.dag.task_retired");
                });

        assertThatCode(() -> validator.validateForWrite(TENANT, req, Set.of("legacy_t1")))
                .doesNotThrowAnyException();

        WorkflowDefinitionSaveRequest dupReq = baseRequest();
        dupReq.setNodes(List.of(
                node("START", "START"), node("legacy_t1", "TASK"), node("task_dup_1", "TASK"), node("END", "END")));
        dupReq.setEdges(
                List.of(edge("START", "legacy_t1"), edge("legacy_t1", "task_dup_1"), edge("task_dup_1", "END")));
        assertThatThrownBy(() -> validator.validateForWrite(TENANT, dupReq, Set.of("legacy_t1")))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(ResultCode.VALIDATION_ERROR);
                    assertThat(ex.getMessageKey()).isEqualTo("error.workflow.dag.task_retired");
                });
    }

    @Test
    @DisplayName("MAX_NODES 与 MAX_JOB_NODES 边界:300 作业 + 控制节点恰达 MAX_NODES 链式 → 不抛")
    void shouldPass_whenExactlyMaxNodes() {
        WorkflowDefinitionSaveRequest req = baseRequest();
        int total = WorkflowDagValidator.MAX_NODES;
        List<NodeItem> nodes = new ArrayList<>();
        List<EdgeItem> edges = new ArrayList<>();
        nodes.add(node("start", "START"));
        for (int i = 0; i < total - 2; i++) {
            if (i < WorkflowDagValidator.MAX_JOB_NODES) {
                nodes.add(jobNode("t" + i, "job_" + i));
            } else {
                nodes.add(node("w" + i, "WAIT"));
            }
        }
        nodes.add(node("end", "END"));
        // 链式串起
        for (int i = 0; i < nodes.size() - 1; i++) {
            edges.add(edge(nodes.get(i).getNodeCode(), nodes.get(i + 1).getNodeCode()));
        }
        req.setNodes(nodes);
        req.setEdges(edges);

        assertThatCode(() -> validator.validate(TENANT, req)).doesNotThrowAnyException();
        assertThat(nodes).hasSize(total);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private void assertBizError(WorkflowDefinitionSaveRequest req, String expectedKey) {
        assertThatThrownBy(() -> validator.validate(TENANT, req)).isInstanceOfSatisfying(BizException.class, ex -> {
            assertThat(ex.getCode()).isEqualTo(ResultCode.VALIDATION_ERROR);
            assertThat(ex.getMessageKey()).isEqualTo(expectedKey);
        });
    }

    private static WorkflowDefinitionSaveRequest baseRequest() {
        WorkflowDefinitionSaveRequest req = new WorkflowDefinitionSaveRequest();
        req.setTenantId(TENANT);
        req.setWorkflowCode("wf_ok");
        req.setWorkflowName("wf");
        req.setWorkflowType("DAG");
        return req;
    }

    private static NodeItem node(String code, String type) {
        NodeItem n = new NodeItem();
        n.setNodeCode(code);
        n.setNodeType(type);
        return n;
    }

    private static NodeItem jobNode(String code, String jobCode) {
        NodeItem n = node(code, "JOB");
        n.setRelatedJobCode(jobCode);
        return n;
    }

    private static EdgeItem edge(String from, String to) {
        EdgeItem e = new EdgeItem();
        e.setFromNodeCode(from);
        e.setToNodeCode(to);
        return e;
    }
}
