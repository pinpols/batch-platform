package io.github.pinpols.batch.console.domain.ops.web;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.console.application.ops.ConsolePlatformOverviewService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSecurityExpressions;
import io.github.pinpols.batch.console.shared.view.ConsolePlatformOverviewResponse;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

/** 平台管理员 / 审计员视角：全平台业务租户运行健康总览 REST。 */
@RestController
@RequestMapping("/api/console/ops")
@PreAuthorize(ConsoleSecurityExpressions.ADMIN_OR_AUDITOR)
@RequiredArgsConstructor
public class ConsolePlatformOverviewController {

    private final ConsolePlatformOverviewService platformOverviewService;
    private final ConsoleResponseFactory responseFactory;

    /** 全平台业务租户运行健康总览（缓存 10s，跨租户只读聚合，仅 ROLE_ADMIN / ROLE_AUDITOR）。 */
    @GetMapping("/platform-overview")
    public CommonResponse<ConsolePlatformOverviewResponse> platformOverview() {
        return responseFactory.success(platformOverviewService.overview());
    }
}
