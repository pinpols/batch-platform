package io.github.pinpols.batch.console.domain.rbac.web;

import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.CommonResponse;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsolePasskeyRequests;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsolePasskeyResponses;
import io.github.pinpols.batch.console.domain.rbac.service.ConsolePasskeyService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTokenCookieWriter;
import io.github.pinpols.batch.console.shared.audit.AuditAction;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/** WebAuthn Passkey 注册、多凭证管理与无密码登录 REST 接口。 */
@RestController
@Validated
@RequestMapping("/api/console/auth/passkeys")
@RequiredArgsConstructor
public class ConsolePasskeyController {

    private final ConsolePasskeyService passkeyService;
    private final ConsoleTokenCookieWriter tokenCookieWriter;
    private final ConsoleResponseFactory responseFactory;

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<List<ConsolePasskeyResponses.Summary>> list(Authentication authentication) {
        String username = resolveUsername(authentication);
        List<ConsolePasskeyResponses.Summary> items = passkeyService.listForUser(username);
        return responseFactory.success(items);
    }

    @PostMapping("/register/options")
    @PreAuthorize("isAuthenticated()")
    public CommonResponse<ConsolePasskeyResponses.RegisterOptions> registerOptions(Authentication authentication) {
        String username = resolveUsername(authentication);
        ConsolePasskeyResponses.RegisterOptions options = passkeyService.beginRegistration(username);
        return responseFactory.success(options);
    }

    @PostMapping("/register/verify")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.passkey.register", aggregateType = "auth", recordParams = false)
    public CommonResponse<ConsolePasskeyResponses.Summary> registerVerify(
            @Valid @RequestBody ConsolePasskeyRequests.RegisterVerify request, Authentication authentication) {
        String username = resolveUsername(authentication);
        ConsolePasskeyResponses.Summary summary = passkeyService.finishRegistration(username, request);
        return responseFactory.success(summary);
    }

    @PatchMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.passkey.rename", aggregateType = "auth", aggregateId = "#id", recordParams = false)
    public CommonResponse<Void> rename(
            @PathVariable long id,
            @Valid @RequestBody ConsolePasskeyRequests.Rename request,
            Authentication authentication) {
        passkeyService.rename(resolveUsername(authentication), id, request.label());
        return responseFactory.success(null);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    @AuditAction(action = "auth.passkey.delete", aggregateType = "auth", aggregateId = "#id", recordParams = false)
    public CommonResponse<Void> delete(@PathVariable long id, Authentication authentication) {
        passkeyService.delete(resolveUsername(authentication), id);
        return responseFactory.success(null);
    }

    @PostMapping("/login/options")
    public CommonResponse<ConsolePasskeyResponses.LoginOptions> loginOptions(
            @Valid @RequestBody(required = false) ConsolePasskeyRequests.LoginOptions request) {
        String username = request == null ? null : request.username();
        return responseFactory.success(passkeyService.beginLogin(username));
    }

    @PostMapping("/login/verify")
    @AuditAction(action = "auth.passkey.login", aggregateType = "auth", recordParams = false)
    public CommonResponse<ConsoleAuthTokenResponse> loginVerify(
            @Valid @RequestBody ConsolePasskeyRequests.LoginVerify request, HttpServletResponse response) {
        ConsoleAuthTokenResponse body = passkeyService.finishLogin(request);
        tokenCookieWriter.write(body, response);
        return responseFactory.success(body.withoutToken());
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
