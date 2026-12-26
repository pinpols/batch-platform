package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 登录页与个人中心共用的认证能力发现响应（公开只读，不包含任何密钥或敏感配置）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConsoleAuthCapabilitiesResponse(
        boolean passwordEnabled,
        boolean oidcEnabled,
        String oidcRegistrationId,
        boolean passkeyEnabled,
        boolean totpEnabled,
        boolean trustedDeviceEnabled) {}
