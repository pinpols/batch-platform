package io.github.pinpols.batch.console.domain.audit.web;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleLoginHistoryItemResponse;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleLoginHistoryService;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

/** 查询当前登录用户本人的近期认证活动（默认最近 10 次，供个人中心展示）。 */
@RestController
@RequestMapping("/api/console/auth")
@RequiredArgsConstructor
public class ConsoleLoginHistoryController {

    private final ConsoleLoginHistoryService loginHistoryService;
    private final ConsoleResponseFactory responseFactory;

    @GetMapping("/login-history")
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<List<ConsoleLoginHistoryItemResponse>> listRecent(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof ConsolePrincipal principal)) {
            return responseFactory.success(List.of());
        }
        List<ConsoleLoginHistoryItemResponse> items =
                loginHistoryService.listRecentForUser(principal.tenantId(), principal.username());
        return responseFactory.success(items);
    }
}
