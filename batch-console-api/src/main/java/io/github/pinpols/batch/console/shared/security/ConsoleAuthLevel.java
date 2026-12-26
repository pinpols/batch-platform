package io.github.pinpols.batch.console.shared.security;

import java.util.Set;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 后端根据认证证据判定的会话认证强度等级。
 *
 * <ul>
 *   <li>{@link #STRONG}：Passkey，或密码/OIDC 叠加 TOTP/恢复码等多因素认证。
 *   <li>{@link #STANDARD}：单因子密码或无额外强因子的企业 OIDC 登录。
 *   <li>{@link #UNKNOWN}：旧版令牌缺少认证因子声明（不伪造为密码登录）。
 * </ul>
 */
public enum ConsoleAuthLevel {
    STRONG,
    STANDARD,
    UNKNOWN;

    public static ConsoleAuthLevel fromAuthMethods(Set<String> authMethods) {
        if (EmptyValues.isEmpty(authMethods)) {
            return UNKNOWN;
        }
        if (authMethods.contains(ConsoleAuthMethod.PASSKEY.amr())) {
            return STRONG;
        }
        boolean hasSecondFactor = authMethods.contains(ConsoleAuthMethod.TOTP.amr())
                || authMethods.contains(ConsoleAuthMethod.RECOVERY_CODE.amr());
        boolean hasPrimaryFactor = authMethods.contains(ConsoleAuthMethod.PASSWORD.amr())
                || authMethods.contains(ConsoleAuthMethod.OIDC.amr());
        if (hasPrimaryFactor && hasSecondFactor) {
            return STRONG;
        }
        return STANDARD;
    }
}
