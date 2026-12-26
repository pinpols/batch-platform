package io.github.pinpols.batch.console.domain.rbac.support;

import java.time.Duration;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * 可信设备独立 HttpOnly Cookie 读写器。
 *
 * <p>路径限定在 {@code /api/console/auth}，仅在认证与设备管理接口携带，避免普通业务请求暴露设备凭据。
 */
@Component
@RequiredArgsConstructor
public class ConsoleTrustedDeviceCookieSupport {

    public static final String COOKIE_NAME = "batch_console_trusted_device";
    public static final String COOKIE_PATH = "/api/console/auth";

    private final ConsoleSecurityProperties securityProperties;

    public String extractToken(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName())) {
                String value = cookie.getValue();
                return EmptyValues.isBlank(value) ? null : value.trim();
            }
        }
        return null;
    }

    public void writeCookie(HttpServletResponse response, String rawToken, Duration ttl) {
        if (response == null || EmptyValues.isBlank(rawToken)) {
            return;
        }
        long maxAgeSeconds = ttl == null || ttl.isNegative() ? 0L : ttl.getSeconds();
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, rawToken)
                .httpOnly(true)
                .secure(securityProperties.isCookieSecure())
                .sameSite("Lax")
                .path(COOKIE_PATH)
                .maxAge(maxAgeSeconds)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    public void clearCookie(HttpServletResponse response) {
        if (response == null) {
            return;
        }
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(securityProperties.isCookieSecure())
                .sameSite("Lax")
                .path(COOKIE_PATH)
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
