package io.github.pinpols.batch.console.domain.rbac.support.captcha;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.security.CryptoAlgorithms;
import io.github.pinpols.batch.common.utils.Hashes;

/**
 * 验证码 provider 共用的低层工具：SHA-256 / HMAC-SHA256 / hex / 日志净化。
 *
 * <p>抽出避免 Tencent(TC3)/Aliyun(ACS3)/Cloudflare 各自重复实现同一套密码学原语与日志净化；provider 各自的 canonicalRequest /
 * stringToSign / Authorization 组装仍留在各 verifier(签名协议不同)。
 */
final class CaptchaCrypto {

    private static final String HMAC_SHA256 = CryptoAlgorithms.HMAC_SHA256;

    private CaptchaCrypto() {}

    /** 字节数组转小写 hex。 */
    static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    /** hex(sha256(utf8(data)))。 */
    static String sha256Hex(String data) {
        return Hashes.sha256Hex(data);
    }

    /** HMAC-SHA256，原始字节密钥 → 原始字节(用于多段派生，如 TC3)。 */
    static byte[] hmacSha256(byte[] key, String message) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            SecretKeySpec signingKey = new SecretKeySpec(key, HMAC_SHA256);
            mac.init(signingKey);
            byte[] encodedMessage = message.getBytes(StandardCharsets.UTF_8);
            return mac.doFinal(encodedMessage);
        } catch (Exception ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }

    /** hex(HMAC-SHA256(utf8(key), utf8(data)))。 */
    static String hmacSha256Hex(String key, String data) {
        byte[] encodedKey = key.getBytes(StandardCharsets.UTF_8);
        byte[] signature = hmacSha256(encodedKey, data);
        return hex(signature);
    }

    /** 委派共享换行净化规则;保留验证码日志既有的 null 归空串语义。 */
    static String sanitizeForLog(String value) {
        return value == null ? "" : LogSanitizer.value(value);
    }
}
