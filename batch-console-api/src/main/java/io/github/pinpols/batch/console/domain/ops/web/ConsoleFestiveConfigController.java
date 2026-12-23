package io.github.pinpols.batch.console.domain.ops.web;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.console.application.contract.request.system.UpdateFestiveConfigRequest;
import io.github.pinpols.batch.console.application.contract.response.FestiveConfigResponse;
import io.github.pinpols.batch.console.application.observability.ConsoleFestiveConfigService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.shared.audit.AuditAction;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.Idempotent;

import jakarta.validation.Valid;

/**
 * 平台全站节日氛围总开关端点。
 *
 * <p>{@code GET /api/console/system/festive-config} 为公开只读端点（permitAll），供登录页与全站首屏拉取；
 * {@code PUT /api/console/admin/system/festive-config} 仅限 {@code ROLE_ADMIN} 操作并记录审计日志。
 */
@RestController
@RequestMapping("/api/console")
@RequiredArgsConstructor
public class ConsoleFestiveConfigController {

    private final ConsoleFestiveConfigService festiveConfigService;
    private final ConsoleResponseFactory responseFactory;

    @GetMapping("/system/festive-config")
    public CommonResponse<FestiveConfigResponse> get() {
        return responseFactory.success(festiveConfigService.current());
    }

    @PutMapping("/admin/system/festive-config")
    @PreAuthorize(ConsoleSecurityExpressions.ADMIN_ONLY)
    @Idempotent
    @AuditAction(action = "system.festive.update", aggregateType = "system", aggregateId = "'festive-config'")
    public CommonResponse<FestiveConfigResponse> update(@Valid @RequestBody UpdateFestiveConfigRequest request) {
        return responseFactory.success(festiveConfigService.update(request));
    }
}
