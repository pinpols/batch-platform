package io.github.pinpols.batch.console.support.web;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.utils.EmptyValues;

/** 客户端设备名解析与登录审计摘要编解码工具（只含脱敏展示字段，不含凭据或完整 User-Agent）。 */
public final class ConsoleClientDeviceSupport {

    private static final int MAX_DEVICE_NAME_LEN = 120;
    private static final int MAX_CLIENT_IP_LEN = 64;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> LOGIN_AUDIT_ACTIONS = Set.of(
            "auth.login", "auth.login.mfa_challenge", "auth.mfa.verify", "auth.passkey.login", "auth.oidc.login");
    private static final Set<String> LOOPBACK_IPV6_LITERALS = Set.of("::1", "0:0:0:0:0:0:0:1");

    /** 操作系统识别字典（按匹配优先级有序排列）。 */
    private static final List<UaRule> OS_RULES = List.of(
            UaRule.contains("iphone", "iPhone"),
            UaRule.contains("ipad", "iPad"),
            UaRule.containsAny("HarmonyOS", "harmonyos", "openharmony"),
            new UaRule(ua -> ua.contains("android") && ua.contains("mobile"), "Android"),
            UaRule.contains("android", "Android Tablet"),
            UaRule.containsAny("macOS", "mac os x", "macintosh"),
            UaRule.contains("windows", "Windows"),
            UaRule.contains("linux", "Linux"));

    /** 浏览器识别字典（Edge 须排在 Chrome/Safari 前，Chrome 须排在 Safari 前）。 */
    private static final List<UaRule> BROWSER_RULES = List.of(
            UaRule.containsAny("Edge", "edg/", "edgios/", "edga/"),
            UaRule.containsAny("Chrome", "chrome/", "crios/"),
            UaRule.containsAny("Firefox", "firefox/", "fxios/"),
            UaRule.contains("safari/", "Safari"));

    private ConsoleClientDeviceSupport() {}

    /** 判断审计动作是否属于登录认证流，用于写入只读设备与 IP 展示摘要。 */
    public static boolean isLoginAuditAction(String action) {
        return EmptyValues.isNotBlank(action) && LOGIN_AUDIT_ACTIONS.contains(action);
    }

    /** 解析人类可读设备名称（优先自定义名称，其次按 User-Agent 字典匹配操作系统与浏览器）。 */
    public static String resolveDeviceName(String requestedDeviceName, String userAgent) {
        if (!EmptyValues.isBlank(requestedDeviceName)) {
            return truncate(requestedDeviceName.trim(), MAX_DEVICE_NAME_LEN);
        }
        if (EmptyValues.isBlank(userAgent)) {
            return "Web Browser";
        }
        String ua = userAgent.toLowerCase(Locale.ROOT);
        String os = matchRule(OS_RULES, ua, "Desktop");
        String browser = matchRule(BROWSER_RULES, ua, "Browser");
        return truncate(os + " · " + browser, MAX_DEVICE_NAME_LEN);
    }

    private static String matchRule(List<UaRule> rules, String ua, String fallback) {
        for (UaRule rule : rules) {
            if (rule.matcher().test(ua)) {
                return rule.label();
            }
        }
        return fallback;
    }

    /** 规整客户端 IP 展示格式（本地 IPv6 环回统一折为 127.0.0.1，避免长串 0:0:0:0:0:0:0:1）。 */
    public static String normalizeClientIp(String rawIp) {
        if (EmptyValues.isBlank(rawIp)) {
            return "";
        }
        String trimmed = rawIp.trim();
        if (LOOPBACK_IPV6_LITERALS.contains(trimmed)) {
            return "127.0.0.1";
        }
        return truncate(trimmed, MAX_CLIENT_IP_LEN);
    }

    /** 构造登录审计 params_json 安全摘要：只含 ip 与 device，绝不包含密码或令牌。 */
    public static String buildLoginClientMetadataJson(String rawClientIp, String userAgent) {
        String ip = normalizeClientIp(rawClientIp);
        String device = EmptyValues.isBlank(userAgent) ? "" : resolveDeviceName(null, userAgent);
        if (EmptyValues.isBlank(ip) && EmptyValues.isBlank(device)) {
            return null;
        }
        Map<String, String> payload = new LinkedHashMap<>();
        if (EmptyValues.isNotBlank(ip)) {
            payload.put("ip", ip);
        }
        if (EmptyValues.isNotBlank(device)) {
            payload.put("device", device);
        }
        try {
            return JSON.writeValueAsString(payload);
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    /** 从审计行 params_json 提取登录客户端 IP 与设备摘要；历史无摘要行返回空串。 */
    public static LoginClientMetadata extractLoginClientMetadata(String paramsJson) {
        if (EmptyValues.isBlank(paramsJson)) {
            return LoginClientMetadata.EMPTY;
        }
        try {
            JsonNode root = JSON.readTree(paramsJson);
            if (root == null || !root.isObject()) {
                return LoginClientMetadata.EMPTY;
            }
            String ip = normalizeClientIp(root.path("ip").asText(""));
            String device = truncate(root.path("device").asText(""), MAX_DEVICE_NAME_LEN);
            return new LoginClientMetadata(ip, device == null ? "" : device);
        } catch (JsonProcessingException ignored) {
            return LoginClientMetadata.EMPTY;
        }
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }

    private record UaRule(Predicate<String> matcher, String label) {
        static UaRule contains(String token, String label) {
            return new UaRule(ua -> ua.contains(token), label);
        }

        static UaRule containsAny(String label, String... tokens) {
            return new UaRule(
                    ua -> {
                        for (String token : tokens) {
                            if (ua.contains(token)) {
                                return true;
                            }
                        }
                        return false;
                    },
                    label);
        }
    }

    public record LoginClientMetadata(String clientIp, String deviceLabel) {
        public static final LoginClientMetadata EMPTY = new LoginClientMetadata("", "");
    }
}
