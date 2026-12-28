package io.github.pinpols.batch.console.domain.job.web;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.console.domain.job.application.ConsoleCompensationCommandQueryService;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleCompensationCommandStatusResponse;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

import jakarta.validation.constraints.NotBlank;

/**
 * 补偿/重跑命令状态只读查询端点。
 */
@RestController
@Validated
@RequestMapping("/api/console/jobs/compensations")
@PreAuthorize("isAuthenticated()")
@RequiredArgsConstructor
public class ConsoleCompensationCommandQueryController {

    private final ConsoleCompensationCommandQueryService queryService;
    private final ConsoleResponseFactory responseFactory;

    /** 按命令号查询补偿/重跑命令执行状态与新生成的作业实例。 */
    @GetMapping("/{commandNo}")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_TENANT_ADMIN_OR_AUDITOR)
    public CommonResponse<ConsoleCompensationCommandStatusResponse> getByCommandNo(
            @PathVariable @NotBlank String commandNo,
            @RequestParam(value = "tenantId", required = false) String tenantId) {
        return responseFactory.success(queryService.getByCommandNo(tenantId, commandNo));
    }
}
