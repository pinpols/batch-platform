package io.github.pinpols.batch.console.domain.rbac.web;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleTotpRequests;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTotpResponses;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTotpService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTrustedDeviceCookieSupport;
import io.github.pinpols.batch.console.shared.audit.AuditAction;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/** 当前登录用户的 TOTP 身份验证器与恢复码自助管理端点。 */
@RestController
@Validated
@RequestMapping("/api/console/auth/totp")
public class ConsoleTotpController {

    private final ConsoleTotpService totpService;
    private final ConsoleResponseFactory responseFactory;
    private final ConsoleTrustedDeviceCookieSupport trustedDeviceCookieSupport;

    @Autowired
    public ConsoleTotpController(
            ConsoleTotpService totpService,
            ConsoleResponseFactory responseFactory,
            ConsoleTrustedDeviceCookieSupport trustedDeviceCookieSupport) {
        this.totpService = totpService;
        this.responseFactory = responseFactory;
        this.trustedDeviceCookieSupport = trustedDeviceCookieSupport;
    }

    /** 兼容既有 2 参数单测构造器。 */
    public ConsoleTotpController(ConsoleTotpService totpService, ConsoleResponseFactory responseFactory) {
        this(totpService, responseFactory, null);
    }

    @GetMapping("/status")
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<ConsoleTotpResponses.Status> status(Authentication authentication) {
        String username = resolveUsername(authentication);
        ConsoleTotpResponses.Status status = totpService.status(username);
        return responseFactory.success(status);
    }

    @PostMapping("/setup")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.totp.setup", aggregateType = "auth", recordParams = false)
    public CommonResponse<ConsoleTotpResponses.Setup> setup(Authentication authentication) {
        String username = resolveUsername(authentication);
        ConsoleTotpResponses.Setup setup = totpService.beginEnrollment(username);
        return responseFactory.success(setup);
    }

    @PostMapping("/confirm")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.totp.confirm", aggregateType = "auth", recordParams = false)
    public CommonResponse<ConsoleTotpResponses.RecoveryCodes> confirm(
            @Valid @RequestBody ConsoleTotpRequests.Confirm request, Authentication authentication) {
        String username = resolveUsername(authentication);
        ConsoleTotpResponses.RecoveryCodes recoveryCodes = totpService.confirmEnrollment(username, request.code());
        return responseFactory.success(recoveryCodes);
    }

    @PostMapping("/recovery-codes/regenerate")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.totp.regenerateRecovery", aggregateType = "auth", recordParams = false)
    public CommonResponse<ConsoleTotpResponses.RecoveryCodes> regenerateRecovery(
            @Valid @RequestBody ConsoleTotpRequests.RegenerateRecovery request, Authentication authentication) {
        String username = resolveUsername(authentication);
        ConsoleTotpResponses.RecoveryCodes recoveryCodes =
                totpService.regenerateRecoveryCodes(username, request.currentPassword());
        return responseFactory.success(recoveryCodes);
    }

    @PostMapping("/disable")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.totp.disable", aggregateType = "auth", recordParams = false)
    public CommonResponse<ConsoleTotpResponses.DisableResult> disable(
            @Valid @RequestBody ConsoleTotpRequests.Disable request,
            Authentication authentication,
            HttpServletResponse response) {
        String username = resolveUsername(authentication);
        ConsoleTotpResponses.DisableResult result =
                totpService.disable(username, request.currentPassword(), request.code());
        if (trustedDeviceCookieSupport != null) {
            trustedDeviceCookieSupport.clearCookie(response);
        }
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
