package io.github.pinpols.batch.orchestrator.mapper;

import java.util.Collection;
import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;

/**
 * batch.job_definition 只读 Mapper。docs/agent-baseline.md §持久化"同一表禁双主入口":本表写入主入口在 {@code batch-console-api},orch
 * 端仅 SELECT。{@code param_schema} / {@code default_params} 走 {@code ::text + MapJsonbTypeHandler}。
 */
public interface JobDefinitionMapper {

    JobDefinitionView selectFirstByTenantAndCodeAndEnabled(
            @Param("tenantId") String tenantId, @Param("jobCode") String jobCode, @Param("enabled") Boolean enabled);

    /** 工作流图准入校验专用：按租户与作业编码集合一次批量查询，消除逐节点 N+1 查表。 */
    List<JobDefinitionView> selectByTenantAndCodesAndEnabled(
            @Param("tenantId") String tenantId,
            @Param("jobCodes") Collection<String> jobCodes,
            @Param("enabled") Boolean enabled);

    List<JobDefinitionView> selectByTenantAndEnabled(
            @Param("tenantId") String tenantId, @Param("enabled") Boolean enabled);

    JobDefinitionView selectById(@Param("id") Long id);
}
