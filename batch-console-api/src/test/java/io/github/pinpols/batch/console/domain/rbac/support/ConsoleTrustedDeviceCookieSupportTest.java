package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;

import jakarta.servlet.http.Cookie;

@DisplayName("可信设备 Cookie 读写支持")
class ConsoleTrustedDeviceCookieSupportTest {

    @Test
    @DisplayName("应正确提取、写入与清理限定路径的 HttpOnly 可信设备 Cookie")
    void shouldExtractWriteAndClearTrustedDeviceCookie() {
        ConsoleSecurityProperties props = new ConsoleSecurityProperties();
        props.setCookieSecure(true);
        ConsoleTrustedDeviceCookieSupport support = new ConsoleTrustedDeviceCookieSupport(props);

        assertThat(support.extractToken(null)).isNull();
        MockHttpServletRequest emptyReq = new MockHttpServletRequest();
        assertThat(support.extractToken(emptyReq)).isNull();

        MockHttpServletRequest blankReq = new MockHttpServletRequest();
        blankReq.setCookies(new Cookie("other", "1"), new Cookie(ConsoleTrustedDeviceCookieSupport.COOKIE_NAME, "   "));
        assertThat(support.extractToken(blankReq)).isNull();

        MockHttpServletRequest validReq = new MockHttpServletRequest();
        validReq.setCookies(new Cookie(ConsoleTrustedDeviceCookieSupport.COOKIE_NAME, " tok-abc "));
        assertThat(support.extractToken(validReq)).isEqualTo("tok-abc");

        MockHttpServletResponse resp = new MockHttpServletResponse();
        support.writeCookie(null, "tok", Duration.ofDays(1));
        support.writeCookie(resp, "  ", Duration.ofDays(1));
        assertThat(resp.getHeader(HttpHeaders.SET_COOKIE)).isNull();

        support.writeCookie(resp, "tok-abc", Duration.ofDays(30));
        String setCookie = resp.getHeader(HttpHeaders.SET_COOKIE);
        assertThat(setCookie)
                .contains(ConsoleTrustedDeviceCookieSupport.COOKIE_NAME + "=tok-abc")
                .contains("Path=/api/console/auth")
                .contains("HttpOnly")
                .contains("Secure")
                .contains("SameSite=Lax");

        MockHttpServletResponse clearResp = new MockHttpServletResponse();
        support.clearCookie(null);
        support.clearCookie(clearResp);
        assertThat(clearResp.getHeader(HttpHeaders.SET_COOKIE))
                .contains(ConsoleTrustedDeviceCookieSupport.COOKIE_NAME + "=")
                .contains("Max-Age=0");
    }
}
