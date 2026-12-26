package io.github.pinpols.batch.console.domain.rbac.web;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTrustedDeviceResponses;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTrustedDeviceService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTrustedDeviceCookieSupport;
import io.github.pinpols.batch.console.shared.audit.AuditAction;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** 个人可信设备（Device Verification）查询与撤销接口。 */
@RestController
@Validated
@RequestMapping("/api/console/auth/devices")
@RequiredArgsConstructor
public class ConsoleTrustedDeviceController {

    private final ConsoleTrustedDeviceService trustedDeviceService;
    private final ConsoleTrustedDeviceCookieSupport cookieSupport;
    private final ConsoleResponseFactory responseFactory;

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<ConsoleTrustedDeviceResponses.DeviceList> list(
            Authentication authentication, HttpServletRequest request) {
        String username = resolveUsername(authentication);
        String currentToken = cookieSupport.extractToken(request);
        ConsoleTrustedDeviceResponses.DeviceList deviceList = trustedDeviceService.listDevices(username, currentToken);
        return responseFactory.success(deviceList);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.trusted_device.revoke", aggregateType = "auth", aggregateId = "#id")
    public CommonResponse<ConsoleTrustedDeviceResponses.RevokeResult> revokeOne(
            @PathVariable long id,
            Authentication authentication,
            HttpServletRequest request,
            HttpServletResponse response) {
        String currentToken = cookieSupport.extractToken(request);
        ConsoleTrustedDeviceResponses.RevokeResult result =
                trustedDeviceService.revokeDevice(resolveUsername(authentication), id, currentToken);
        if (result.currentDeviceCleared()) {
            cookieSupport.clearCookie(response);
        }
        return responseFactory.success(result);
    }

    @DeleteMapping
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.trusted_device.revoke_all", aggregateType = "auth")
    public CommonResponse<ConsoleTrustedDeviceResponses.RevokeResult> revokeAll(
            Authentication authentication, HttpServletResponse response) {
        ConsoleTrustedDeviceResponses.RevokeResult result =
                trustedDeviceService.revokeAllDevices(resolveUsername(authentication));
        cookieSupport.clearCookie(response);
        return responseFactory.success(result);
    }

    private String resolveUsername(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof ConsolePrincipal principal) {
            return principal.username();
        }
        if (authentication == null || authentication.getName() == null) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.principal_missing");
        }
        return authentication.getName();
    }
}
