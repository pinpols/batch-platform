package io.github.pinpols.batch.console.shared.security;

/**
 * 控制台认证因子标识（对齐 RFC 8176 {@code amr} 语义），用于 JWT 声明、审计与会话强验证判断。
 */
public enum ConsoleAuthMethod {
    PASSWORD("pwd"),
    OIDC("oidc"),
    PASSKEY("passkey"),
    TOTP("totp"),
    RECOVERY_CODE("recovery_code"),
    TRUSTED_DEVICE("trusted_device");

    private final String amr;

    ConsoleAuthMethod(String amr) {
        this.amr = amr;
    }

    public String amr() {
        return amr;
    }
}
