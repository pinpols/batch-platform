package io.github.pinpols.batch.console.domain.rbac.support;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * RFC 6238 TOTP 算法与一次性恢复码编解码器（纯 JDK 实现，零三方依赖）。
 *
 * <p>安全边界：
 *
 * <ul>
 *   <li>使用 160-bit {@link SecureRandom} 种子，默认 30 秒时间步与 6 位 HMAC-SHA1 动态码。
 *   <li>校验返回命中的时间步编号，由调用方拒绝 {@code step <= lastUsedStep} 防止时间窗口内重放。
 *   <li>恢复码去除易混淆字符（0/O/1/I），持久化仅保存绑定租户与账号的 SHA-256 摘要。
 * </ul>
 */
public final class TotpCodec {

    public static final int TIME_STEP_SECONDS = 30;
    public static final int CODE_DIGITS = 6;
    private static final int ALLOWED_DRIFT_STEPS = 1;
    private static final int SECRET_BYTES = 20;
    private static final char[] BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();
    private static final char[] RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private TotpCodec() {}

    public static String generateSecretBase32() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return encodeBase32(bytes);
    }

    public static String buildOtpAuthUri(String issuer, String accountName, String base32Secret) {
        String safeIssuer = EmptyValues.isBlank(issuer) ? "OtterFlow" : issuer.trim();
        String label = urlEncode(safeIssuer) + ":" + urlEncode(accountName == null ? "" : accountName.trim());
        return "otpauth://totp/"
                + label
                + "?secret="
                + base32Secret
                + "&issuer="
                + urlEncode(safeIssuer)
                + "&algorithm=SHA1&digits="
                + CODE_DIGITS
                + "&period="
                + TIME_STEP_SECONDS;
    }

    /**
     * 校验 6 位动态码；校验通过时返回命中的时间步，供调用方执行防重放比对。
     */
    public static OptionalLong verifyCode(String base32Secret, String rawCode, Instant now, Long lastUsedStep) {
        if (base32Secret == null || rawCode == null || now == null) {
            return OptionalLong.empty();
        }
        String normalized = rawCode.trim().replaceAll("\\s+", "");
        if (normalized.length() != CODE_DIGITS || !normalized.chars().allMatch(Character::isDigit)) {
            return OptionalLong.empty();
        }
        byte[] key = decodeBase32(base32Secret);
        if (key.length == 0) { // empty-check: allow - 原始字节密钥长度校验
            return OptionalLong.empty();
        }
        long currentStep = Math.floorDiv(now.getEpochSecond(), TIME_STEP_SECONDS);
        for (long offset = -ALLOWED_DRIFT_STEPS; offset <= ALLOWED_DRIFT_STEPS; offset++) {
            long candidateStep = currentStep + offset;
            if (candidateStep < 0) {
                continue;
            }
            if (lastUsedStep != null && candidateStep <= lastUsedStep) {
                continue;
            }
            String expected = generateCodeForStep(key, candidateStep);
            if (MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.US_ASCII), normalized.getBytes(StandardCharsets.US_ASCII))) {
                return OptionalLong.of(candidateStep);
            }
        }
        return OptionalLong.empty();
    }

    public static String generateCodeAt(String base32Secret, Instant instant) {
        long step = Math.floorDiv(instant.getEpochSecond(), TIME_STEP_SECONDS);
        return generateCodeForStep(decodeBase32(base32Secret), step);
    }

    private static String generateCodeForStep(byte[] key, long step) {
        try {
            byte[] counter = ByteBuffer.allocate(8).putLong(step).array();
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hmac = mac.doFinal(counter);
            int offset = hmac[hmac.length - 1] & 0x0F;
            int binary = ((hmac[offset] & 0x7F) << 24)
                    | ((hmac[offset + 1] & 0xFF) << 16)
                    | ((hmac[offset + 2] & 0xFF) << 8)
                    | (hmac[offset + 3] & 0xFF);
            int otp = binary % 1_000_000;
            return String.format(Locale.ROOT, "%06d", otp);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to compute TOTP code", e);
        }
    }

    public static List<String> generateRecoveryCodes(int count) {
        List<String> codes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            StringBuilder sb = new StringBuilder(9);
            for (int j = 0; j < 8; j++) {
                if (j == 4) {
                    sb.append('-');
                }
                sb.append(RECOVERY_ALPHABET[RANDOM.nextInt(RECOVERY_ALPHABET.length)]);
            }
            codes.add(sb.toString());
        }
        return codes;
    }

    public static String hashRecoveryCode(String tenantId, long accountId, String rawCode) {
        String normalized =
                rawCode == null ? "" : rawCode.trim().replace("-", "").toUpperCase(Locale.ROOT);
        String payload = tenantId + ":" + accountId + ":" + normalized;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String encodeBase32(byte[] data) {
        long capacity = ((long) data.length * 8L + 4L) / 5L;
        StringBuilder out = new StringBuilder((int) Math.min(Integer.MAX_VALUE, capacity));
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                bitsLeft -= 5;
                out.append(BASE32_ALPHABET[(buffer >> bitsLeft) & 0x1F]);
            }
        }
        if (bitsLeft > 0) {
            out.append(BASE32_ALPHABET[(buffer << (5 - bitsLeft)) & 0x1F]);
        }
        return out.toString();
    }

    static byte[] decodeBase32(String input) {
        String clean = input.trim().replace("=", "").replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        long outLen = ((long) clean.length() * 5L) / 8L;
        byte[] out = new byte[(int) Math.min(Integer.MAX_VALUE, outLen)];
        int buffer = 0;
        int bitsLeft = 0;
        int index = 0;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            int val;
            if (c >= 'A' && c <= 'Z') {
                val = c - 'A';
            } else if (c >= '2' && c <= '7') {
                val = 26 + (c - '2');
            } else {
                return new byte[0];
            }
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                out[index++] = (byte) ((buffer >> bitsLeft) & 0xFF);
            }
        }
        return out;
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
