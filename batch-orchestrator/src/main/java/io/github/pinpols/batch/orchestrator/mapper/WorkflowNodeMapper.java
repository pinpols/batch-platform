package io.github.pinpols.batch.orchestrator.mapper;

import java.util.Collection;
import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.orchestrator.domain.entity.WorkflowNodeEntity;

public interface WorkflowNodeMapper {

    WorkflowNodeEntity selectByWorkflowDefinitionIdAndNodeCode(
            @Param("workflowDefinitionId") Long workflowDefinitionId, @Param("nodeCode") String nodeCode);

    List<WorkflowNodeEntity> selectByWorkflowDefinitionId(@Param("workflowDefinitionId") Long workflowDefinitionId);

    /** 读取完整节点定义（含 enabled=false），供图准入校验与完整冻结快照使用。 */
    List<WorkflowNodeEntity> selectAllByWorkflowDefinitionId(@Param("workflowDefinitionId") Long workflowDefinitionId);

    /**
     * S3 / R3-P1-1：批量查询多个 nodeCode 对应的节点定义，消除 resolveNextNodes 在 outgoing edges 循环里的 N+1。
     * 调用方应优先短路空集合；直接传 null/空集合时由 Mapper 零命中兜底，集合含 null/空白元素时拒绝。
     */
    List<WorkflowNodeEntity> selectByWorkflowDefinitionIdAndNodeCodesIn(
            @Param("workflowDefinitionId") Long workflowDefinitionId, @Param("nodeCodes") Collection<String> nodeCodes);
}
