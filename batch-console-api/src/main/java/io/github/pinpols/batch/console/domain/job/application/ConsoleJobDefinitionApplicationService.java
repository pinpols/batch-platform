package io.github.pinpols.batch.console.domain.job.application;

import java.util.List;

import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionCopyRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionCreateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionRollbackRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionUpdateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobDefinitionResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDetailResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDiffResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionSummaryResponse;

/** 作业定义应用服务：管理作业定义的 CRUD 操作与不可变版本快照。 */
public interface ConsoleJobDefinitionApplicationService {

    ConsoleJobDefinitionResponse detail(Long id, String tenantId);

    ConsoleJobDefinitionResponse create(JobDefinitionCreateRequest request);

    ConsoleJobDefinitionResponse update(Long id, JobDefinitionUpdateRequest request);

    void toggle(Long id, String tenantId, Boolean enabled);

    /** 批量启停作业定义。 */
    int batchToggle(String tenantId, List<Long> ids, Boolean enabled);

    ConsoleJobDefinitionResponse copy(Long id, String tenantId, String newJobCode);

    /** 克隆作业定义并可选覆盖字段。 */
    ConsoleJobDefinitionResponse copyWithOverrides(Long id, JobDefinitionCopyRequest request);

    /** 查询作业定义版本历史摘要列表（按版本号降序）。 */
    List<JobDefinitionVersionSummaryResponse> listVersions(Long id, String tenantId);

    /** 查询作业定义指定版本快照详情。 */
    JobDefinitionVersionDetailResponse getVersion(Long id, String tenantId, Integer version);

    /** 对比作业定义两个版本之间的执行配置差异。 */
    JobDefinitionVersionDiffResponse diffVersions(Long id, String tenantId, Integer fromVersion, Integer toVersion);

    /** 追加式回滚至指定历史版本（生成新版本号，不隐式改变启停状态）。 */
    JobDefinitionVersionDetailResponse rollbackToVersion(
            Long id, Integer targetVersion, JobDefinitionRollbackRequest request);
}
