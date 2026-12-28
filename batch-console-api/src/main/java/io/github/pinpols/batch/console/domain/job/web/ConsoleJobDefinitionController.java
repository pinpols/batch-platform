package io.github.pinpols.batch.console.domain.job.web;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.console.domain.job.application.ConsoleJobDefinitionApplicationService;
import io.github.pinpols.batch.console.domain.job.application.contract.request.BatchEnabledPatchRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionCopyRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionCreateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionRollbackRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionUpdateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobDefinitionResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDetailResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDiffResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionSummaryResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.shared.audit.AuditAction;
import io.github.pinpols.batch.console.shared.command.EnabledPatchRequest;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.Idempotent;

import jakarta.validation.Valid;

@RestController
@Validated
@RequestMapping("/api/console/job-definitions")
@PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN)
@RequiredArgsConstructor
@Idempotent
public class ConsoleJobDefinitionController {

    private final ConsoleJobDefinitionApplicationService jobDefinitionApplicationService;
    private final ConsoleResponseFactory responseFactory;

    @GetMapping("/{id}")
    @PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
    public CommonResponse<ConsoleJobDefinitionResponse> detail(
            @PathVariable Long id, @RequestParam("tenantId") String tenantId) {
        return responseFactory.success(jobDefinitionApplicationService.detail(id, tenantId));
    }

    @PostMapping
    @AuditAction(
            action = "jobDefinition.create",
            aggregateType = "job_definition",
            targetTenantParam = "#request.tenantId")
    public CommonResponse<ConsoleJobDefinitionResponse> create(@Valid @RequestBody JobDefinitionCreateRequest request) {
        return responseFactory.success(jobDefinitionApplicationService.create(request));
    }

    @PutMapping("/{id}")
    @AuditAction(
            action = "jobDefinition.update",
            aggregateType = "job_definition",
            aggregateId = "#id",
            targetTenantParam = "#request.tenantId")
    public CommonResponse<ConsoleJobDefinitionResponse> update(
            @PathVariable Long id, @Valid @RequestBody JobDefinitionUpdateRequest request) {
        return responseFactory.success(jobDefinitionApplicationService.update(id, request));
    }

    /** 启用/禁用作业定义。 */
    @PatchMapping("/{id}")
    @AuditAction(
            action = "jobDefinition.patch",
            aggregateType = "job_definition",
            aggregateId = "#id",
            targetTenantParam = "#request.tenantId")
    public CommonResponse<Void> patch(@PathVariable Long id, @Valid @RequestBody EnabledPatchRequest request) {
        jobDefinitionApplicationService.toggle(id, request.getTenantId(), request.getEnabled());
        return responseFactory.success(null);
    }

    /** 批量启用/禁用作业定义。 */
    @PatchMapping("/batch")
    @AuditAction(
            action = "jobDefinition.batchPatch",
            aggregateType = "job_definition",
            targetTenantParam = "#request.tenantId")
    public CommonResponse<Integer> batchPatch(@Valid @RequestBody BatchEnabledPatchRequest request) {
        int updatedCount = jobDefinitionApplicationService.batchToggle(
                request.getTenantId(), request.getIds(), request.getEnabled());
        return responseFactory.success(updatedCount);
    }

    @PostMapping("/{id}/copy")
    @AuditAction(
            action = "jobDefinition.copy",
            aggregateType = "job_definition",
            aggregateId = "#id",
            targetTenantParam = "#tenantId")
    public CommonResponse<ConsoleJobDefinitionResponse> copy(
            @PathVariable Long id,
            @RequestParam("tenantId") String tenantId,
            @RequestParam("newJobCode") String newJobCode) {
        return responseFactory.success(jobDefinitionApplicationService.copy(id, tenantId, newJobCode));
    }

    /** 克隆作业定义并可选覆盖字段（脚手架模式）。 */
    @PostMapping("/{id}/clone")
    @AuditAction(
            action = "jobDefinition.clone",
            aggregateType = "job_definition",
            aggregateId = "#id",
            targetTenantParam = "#request.tenantId")
    public CommonResponse<ConsoleJobDefinitionResponse> clone(
            @PathVariable Long id, @Valid @RequestBody JobDefinitionCopyRequest request) {
        return responseFactory.success(jobDefinitionApplicationService.copyWithOverrides(id, request));
    }

    /** 查询作业定义版本历史摘要列表。 */
    @GetMapping("/{id}/versions")
    @PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
    public CommonResponse<List<JobDefinitionVersionSummaryResponse>> listVersions(
            @PathVariable Long id, @RequestParam("tenantId") String tenantId) {
        return responseFactory.success(jobDefinitionApplicationService.listVersions(id, tenantId));
    }

    /** 查询作业定义指定版本快照详情。 */
    @GetMapping("/{id}/versions/{version}")
    @PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
    public CommonResponse<JobDefinitionVersionDetailResponse> getVersion(
            @PathVariable Long id, @PathVariable Integer version, @RequestParam("tenantId") String tenantId) {
        return responseFactory.success(jobDefinitionApplicationService.getVersion(id, tenantId, version));
    }

    /** 对比作业定义两个版本的执行配置差异。 */
    @GetMapping("/{id}/versions/diff")
    @PreAuthorize(ConsoleSecurityExpressions.ANY_CONSOLE_ROLE)
    public CommonResponse<JobDefinitionVersionDiffResponse> diffVersions(
            @PathVariable Long id,
            @RequestParam("tenantId") String tenantId,
            @RequestParam("fromVersion") Integer fromVersion,
            @RequestParam("toVersion") Integer toVersion) {
        return responseFactory.success(
                jobDefinitionApplicationService.diffVersions(id, tenantId, fromVersion, toVersion));
    }

    /** 追加式回滚作业定义至目标历史版本（生成新版本号，不隐式改变启停状态）。 */
    @PostMapping("/{id}/versions/{targetVersion}/rollback")
    @AuditAction(
            action = "jobDefinition.rollback",
            aggregateType = "job_definition",
            aggregateId = "#id",
            targetTenantParam = "#request.tenantId")
    public CommonResponse<JobDefinitionVersionDetailResponse> rollbackVersion(
            @PathVariable Long id,
            @PathVariable Integer targetVersion,
            @Valid @RequestBody JobDefinitionRollbackRequest request) {
        return responseFactory.success(jobDefinitionApplicationService.rollbackToVersion(id, targetVersion, request));
    }
}
