package io.github.pinpols.batch.console.domain.rbac.web;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.audit.mapper.OperationAuditMapper;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleLoginHistoryItemResponse;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleClientDeviceSupport;

/** 查询当前登录用户本人的近期认证活动（默认最近 10 次，供个人中心展示）。 */
@RestController
@RequestMapping("/api/console/auth")
@RequiredArgsConstructor
public class ConsoleLoginHistoryController {

    private static final int DEFAULT_HISTORY_LIMIT = 10;

    private final OperationAuditMapper operationAuditMapper;
    private final ConsoleResponseFactory responseFactory;

    @GetMapping("/login-history")
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<List<ConsoleLoginHistoryItemResponse>> listRecent(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof ConsolePrincipal principal)) {
            return responseFactory.success(List.of());
        }
        String tenantId = principal.tenantId();
        String username = principal.username();
        if (EmptyValues.isBlank(tenantId) || EmptyValues.isBlank(username)) {
            return responseFactory.success(List.of());
        }
        List<OperationAuditMapper.AuditRow> rows =
                operationAuditMapper.findRecentLoginEvents(tenantId, username, DEFAULT_HISTORY_LIMIT);
        List<ConsoleLoginHistoryItemResponse> items = rows.stream()
                .map(row -> {
                    ConsoleClientDeviceSupport.LoginClientMetadata clientMeta =
                            ConsoleClientDeviceSupport.extractLoginClientMetadata(row.paramsJson());
                    return new ConsoleLoginHistoryItemResponse(
                            row.id(),
                            row.action(),
                            row.result(),
                            row.errorCode() == null ? "" : row.errorCode(),
                            clientMeta.clientIp(),
                            clientMeta.deviceLabel(),
                            row.createdAt());
                })
                .toList();
        return responseFactory.success(items);
    }
}
