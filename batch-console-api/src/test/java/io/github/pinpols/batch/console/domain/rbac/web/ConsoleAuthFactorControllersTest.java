package io.github.pinpols.batch.console.domain.rbac.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.audit.application.contract.response.ConsoleLoginHistoryItemResponse;
import io.github.pinpols.batch.console.domain.audit.mapper.OperationAuditMapper;
import io.github.pinpols.batch.console.domain.audit.service.ConsoleLoginHistoryService;
import io.github.pinpols.batch.console.domain.audit.web.ConsoleLoginHistoryController;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsolePasskeyRequests;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleTotpRequests;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsolePasskeyResponses;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTotpResponses;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTrustedDeviceResponses;
import io.github.pinpols.batch.console.domain.rbac.service.ConsolePasskeyService;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTotpService;
import io.github.pinpols.batch.console.domain.rbac.service.ConsoleTrustedDeviceService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTokenCookieWriter;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTrustedDeviceCookieSupport;
import io.github.pinpols.batch.console.shared.security.ConsolePrincipal;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleClientDeviceSupport;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@DisplayName("认证因子与近期登录历史控制器及服务委托")
class ConsoleAuthFactorControllersTest {

    private final ConsoleResponseFactory responseFactory =
            new ConsoleResponseFactory(new ConsoleRequestMetadataResolver(new MockHttpServletRequest()));

    private Authentication principalAuth() {
        ConsolePrincipal principal = new ConsolePrincipal("alice", "t-1", Set.of(ConsoleRoles.TENANT_USER));
        return new UsernamePasswordAuthenticationToken(principal, null, List.of());
    }

    @Test
    @DisplayName("TOTP 控制器应正确委托状态、绑定、确认、重置恢复码与关闭并清理可信设备 Cookie")
    void shouldDelegateAllTotpControllerEndpoints() {
        ConsoleTotpService totpService = mock(ConsoleTotpService.class);
        ConsoleTrustedDeviceCookieSupport cookieSupport = mock(ConsoleTrustedDeviceCookieSupport.class);
        ConsoleTotpController controller = new ConsoleTotpController(totpService, responseFactory, cookieSupport);
        Authentication auth = principalAuth();

        when(totpService.status("alice")).thenReturn(new ConsoleTotpResponses.Status(true, Instant.now(), 8));
        when(totpService.beginEnrollment("alice"))
                .thenReturn(new ConsoleTotpResponses.Setup("SEC", "otpauth://totp/x", "OtterFlow", "alice"));
        when(totpService.confirmEnrollment("alice", "123456"))
                .thenReturn(new ConsoleTotpResponses.RecoveryCodes(true, List.of("AAAA-BBBB")));
        when(totpService.regenerateRecoveryCodes("alice", "pwd"))
                .thenReturn(new ConsoleTotpResponses.RecoveryCodes(true, List.of("CCCC-DDDD")));
        when(totpService.disable("alice", "pwd", "123456"))
                .thenReturn(new ConsoleTotpResponses.DisableResult(true, true, true));

        assertThat(controller.status(auth).data().enabled()).isTrue();
        assertThat(controller.setup(auth).data().secret()).isEqualTo("SEC");
        assertThat(controller
                        .confirm(new ConsoleTotpRequests.Confirm("123456"), auth)
                        .data()
                        .recoveryCodes())
                .containsExactly("AAAA-BBBB");
        assertThat(controller
                        .regenerateRecovery(new ConsoleTotpRequests.RegenerateRecovery("pwd"), auth)
                        .data()
                        .recoveryCodes())
                .containsExactly("CCCC-DDDD");

        MockHttpServletResponse resp = new MockHttpServletResponse();
        assertThat(controller
                        .disable(new ConsoleTotpRequests.Disable("pwd", "123456"), auth, resp)
                        .data()
                        .disabled())
                .isTrue();
        verify(cookieSupport).clearCookie(resp);

        assertThatThrownBy(() -> controller.status(null)).isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("Passkey 控制器应委托列表、注册、重命名、删除与登录验证并写入会话 Cookie")
    void shouldDelegateAllPasskeyControllerEndpoints() {
        ConsolePasskeyService passkeyService = mock(ConsolePasskeyService.class);
        ConsoleTokenCookieWriter cookieWriter = mock(ConsoleTokenCookieWriter.class);
        ConsolePasskeyController controller =
                new ConsolePasskeyController(passkeyService, cookieWriter, responseFactory);
        Authentication auth = principalAuth();

        ConsolePasskeyResponses.Summary summary = new ConsolePasskeyResponses.Summary(
                1L, "Touch ID", List.of("internal"), true, true, Instant.now(), null);
        when(passkeyService.listForUser("alice")).thenReturn(List.of(summary));
        when(passkeyService.beginRegistration("alice"))
                .thenReturn(new ConsolePasskeyResponses.RegisterOptions(
                        "c1", "ch", "localhost", "OtterFlow", "uh", "alice", "Alice", List.of(), 300000L));
        ConsolePasskeyRequests.RegisterVerify regReq = new ConsolePasskeyRequests.RegisterVerify(
                "c1", "cred", "cd", "ad", "pk", -7, "Touch ID", List.of("internal"));
        when(passkeyService.finishRegistration("alice", regReq)).thenReturn(summary);
        when(passkeyService.beginLogin("alice"))
                .thenReturn(
                        new ConsolePasskeyResponses.LoginOptions("c2", "ch2", "localhost", List.of("cred"), 300000L));

        Instant now = Instant.now();
        ConsoleAuthTokenResponse token = new ConsoleAuthTokenResponse(
                "secret-jwt",
                "Bearer",
                now,
                now.plusSeconds(3600L),
                "alice",
                "t-1",
                Set.of(ConsoleRoles.TENANT_USER),
                false,
                ConsoleAuthTokenResponse.STATUS_AUTHENTICATED,
                now,
                now,
                now,
                Set.of("passkey"),
                "STRONG",
                null,
                null);
        ConsolePasskeyRequests.LoginVerify loginReq =
                new ConsolePasskeyRequests.LoginVerify("c2", "cred", "cd", "ad", "sig");
        when(passkeyService.finishLogin(loginReq)).thenReturn(token);

        assertThat(controller.list(auth).data()).hasSize(1);
        assertThat(controller.registerOptions(auth).data().challengeId()).isEqualTo("c1");
        assertThat(controller.registerVerify(regReq, auth).data().id()).isEqualTo(1L);
        controller.rename(1L, new ConsolePasskeyRequests.Rename("New Name"), auth);
        controller.delete(1L, auth);
        assertThat(controller
                        .loginOptions(new ConsolePasskeyRequests.LoginOptions("alice"))
                        .data()
                        .challengeId())
                .isEqualTo("c2");

        MockHttpServletResponse resp = new MockHttpServletResponse();
        ConsoleAuthTokenResponse returned =
                controller.loginVerify(loginReq, resp).data();
        assertThat(returned.accessToken()).isNull();
        verify(cookieWriter).write(token, resp);
    }

    @Test
    @DisplayName("可信设备控制器应按当前设备标记按需清理 Cookie 并支持全部撤销")
    void shouldDelegateTrustedDeviceControllerAndClearCookieWhenNeeded() {
        ConsoleTrustedDeviceService deviceService = mock(ConsoleTrustedDeviceService.class);
        ConsoleTrustedDeviceCookieSupport cookieSupport = mock(ConsoleTrustedDeviceCookieSupport.class);
        ConsoleTrustedDeviceController controller =
                new ConsoleTrustedDeviceController(deviceService, cookieSupport, responseFactory);
        Authentication auth = principalAuth();
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpServletResponse resp = new MockHttpServletResponse();

        when(cookieSupport.extractToken(req)).thenReturn("raw-tok");
        when(deviceService.listDevices("alice", "raw-tok"))
                .thenReturn(new ConsoleTrustedDeviceResponses.DeviceList(true, 10, 30, 14, List.of()));
        when(deviceService.revokeDevice("alice", 5L, "raw-tok"))
                .thenReturn(new ConsoleTrustedDeviceResponses.RevokeResult(1, true));
        when(deviceService.revokeAllDevices("alice"))
                .thenReturn(new ConsoleTrustedDeviceResponses.RevokeResult(2, true));

        assertThat(controller.list(auth, req).data().eligible()).isTrue();
        assertThat(controller.revokeOne(5L, auth, req, resp).data().currentDeviceCleared())
                .isTrue();
        assertThat(controller.revokeAll(auth, resp).data().revokedCount()).isEqualTo(2);
        verify(cookieSupport, times(2)).clearCookie(resp);
    }

    @Test
    @DisplayName("近期登录历史控制器与服务应解析客户端设备摘要并过滤未认证请求")
    void shouldListRecentLoginHistoryAndHandleUnauthenticatedRequests() {
        OperationAuditMapper auditMapper = mock(OperationAuditMapper.class);
        Instant now = Instant.parse("2026-12-27T00:00:00Z");
        when(auditMapper.findRecentLoginEvents("t-1", "alice", 10))
                .thenReturn(List.of(new OperationAuditMapper.AuditRow(
                        11L,
                        "t-1",
                        "auth",
                        "alice",
                        "auth.login",
                        "alice",
                        ConsoleRoles.TENANT_USER,
                        "SUCCESS",
                        null,
                        null,
                        ConsoleClientDeviceSupport.buildLoginClientMetadataJson(
                                "10.0.0.1",
                                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/126.0.0.0 Safari/537.36"),
                        "trace-1",
                        "req-1",
                        null,
                        null,
                        1,
                        now)));

        ConsoleLoginHistoryService historyService = new ConsoleLoginHistoryService(auditMapper);
        ConsoleLoginHistoryController controller = new ConsoleLoginHistoryController(historyService, responseFactory);

        assertThat(controller.listRecent(null).data()).isEmpty();
        assertThat(historyService.listRecentForUser("", "alice")).isEmpty();

        List<ConsoleLoginHistoryItemResponse> items =
                controller.listRecent(principalAuth()).data();
        assertThat(items).hasSize(1);
        assertThat(items.get(0).clientIp()).isEqualTo("10.0.0.1");
        assertThat(items.get(0).deviceLabel()).isEqualTo("macOS · Chrome");
        assertThat(items.get(0).occurredAt()).isEqualTo(now);
    }
}
