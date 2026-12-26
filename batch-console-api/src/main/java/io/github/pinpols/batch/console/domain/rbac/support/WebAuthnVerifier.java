package io.github.pinpols.batch.console.domain.rbac.support;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;

/**
 * W3C WebAuthn (Passkey) 核心密码学校验器（纯 JDK 实现，支持 ES256 / RS256 同步与硬件通行密钥）。
 *
 * <p>严格校验：
 *
 * <ul>
 *   <li>{@code clientDataJSON} 的 {@code type}（{@code webauthn.create} / {@code webauthn.get}）、一次性 {@code
 *       challenge} 与允许的 {@code origin}。
 *   <li>{@code authenticatorData} 的 {@code rpIdHash == SHA-256(rpId)}、User Present (UP)、User Verified
 *       (UV)、Backup Eligible (BE)、Backup State (BS) 与 {@code signCount}。
 *   <li>登录断言使用持久化公钥验签 {@code authenticatorData || SHA-256(clientDataJSON)}。
 * </ul>
 */
public final class WebAuthnVerifier {

    private static final int FLAG_UP = 0x01;
    private static final int FLAG_UV = 0x04;
    private static final int FLAG_BE = 0x08;
    private static final int FLAG_BS = 0x10;
    private static final int MIN_AUTH_DATA_LENGTH = 37;

    public record ParsedAuthData(
            byte[] rpIdHash,
            boolean userPresent,
            boolean userVerified,
            boolean backupEligible,
            boolean backupState,
            long signCount) {}

    public record VerificationContext(
            String expectedType,
            String expectedChallenge,
            String expectedRpId,
            List<String> allowedOrigins,
            boolean requireUserVerification) {}

    private WebAuthnVerifier() {}

    public static ParsedAuthData verifyClientAndAuthData(
            String clientDataJsonB64Url, String authenticatorDataB64Url, VerificationContext ctx) {
        byte[] clientDataBytes = decodeBase64Url(clientDataJsonB64Url);
        byte[] authDataBytes = decodeBase64Url(authenticatorDataB64Url);
        verifyClientData(clientDataBytes, ctx);
        return parseAndVerifyAuthData(authDataBytes, ctx);
    }

    public static ParsedAuthData verifyAssertion(
            String clientDataJsonB64Url,
            String authenticatorDataB64Url,
            String signatureB64Url,
            String publicKeySpkiB64Url,
            String keyAlgorithm,
            VerificationContext ctx) {
        byte[] clientDataBytes = decodeBase64Url(clientDataJsonB64Url);
        byte[] authDataBytes = decodeBase64Url(authenticatorDataB64Url);
        byte[] signatureBytes = decodeBase64Url(signatureB64Url);

        verifyClientData(clientDataBytes, ctx);
        ParsedAuthData parsed = parseAndVerifyAuthData(authDataBytes, ctx);

        byte[] clientDataHash = sha256(clientDataBytes);
        byte[] signedPayload = new byte[authDataBytes.length + clientDataHash.length];
        System.arraycopy(authDataBytes, 0, signedPayload, 0, authDataBytes.length);
        System.arraycopy(clientDataHash, 0, signedPayload, authDataBytes.length, clientDataHash.length);

        boolean valid = verifySignature(publicKeySpkiB64Url, keyAlgorithm, signedPayload, signatureBytes);
        if (!valid) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_signature_invalid");
        }
        return parsed;
    }

    /** 校验注册阶段上报的 X.509 SPKI 公钥可被正常解析，避免写入损坏公钥。 */
    public static String normalizeAndValidatePublicKey(String publicKeySpkiB64Url, Integer coseAlg) {
        byte[] spkiBytes = decodeBase64Url(publicKeySpkiB64Url);
        String keyAlgorithm = resolveAlgorithm(coseAlg);
        parsePublicKey(spkiBytes, keyAlgorithm);
        return keyAlgorithm;
    }

    private static void verifyClientData(byte[] clientDataBytes, VerificationContext ctx) {
        String json = new String(clientDataBytes, StandardCharsets.UTF_8);
        Map<String, Object> map = JsonUtils.fromJson(json, new TypeReference<Map<String, Object>>() {});
        if (map == null) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_invalid");
        }
        Object type = map.get("type");
        if (!ctx.expectedType().equals(type)) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_invalid");
        }
        Object challenge = map.get("challenge");
        if (!(challenge instanceof String actualChallenge)
                || !MessageDigest.isEqual(
                        ctx.expectedChallenge().getBytes(StandardCharsets.US_ASCII),
                        actualChallenge.getBytes(StandardCharsets.US_ASCII))) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_challenge_mismatch");
        }
        Object originObj = map.get("origin");
        if (!(originObj instanceof String origin) || EmptyValues.isBlank(origin)) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_origin_invalid");
        }
        String trimmedOrigin = origin.trim();
        if (ctx.allowedOrigins() != null && !ctx.allowedOrigins().isEmpty()) {
            boolean allowed = ctx.allowedOrigins().stream().anyMatch(o -> o.equalsIgnoreCase(trimmedOrigin));
            if (!allowed) {
                throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_origin_invalid");
            }
        } else if (!isLocalhostOriginAllowed(ctx.expectedRpId(), trimmedOrigin)) {
            // Fail-Closed：非 localhost 环境必须显式配置 passkeyAllowedOrigins 白名单，不允许跳过 Origin 校验
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_origin_invalid");
        }
    }

    private static boolean isLocalhostOriginAllowed(String rpId, String origin) {
        if (!"localhost".equalsIgnoreCase(rpId)) {
            return false;
        }
        try {
            URI uri = URI.create(origin);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            boolean validScheme = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
            boolean validHost = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host);
            return validScheme && validHost;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static ParsedAuthData parseAndVerifyAuthData(byte[] authData, VerificationContext ctx) {
        if (authData.length < MIN_AUTH_DATA_LENGTH) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_invalid");
        }
        byte[] rpIdHash = new byte[32];
        System.arraycopy(authData, 0, rpIdHash, 0, 32);
        byte[] expectedRpIdHash = sha256(ctx.expectedRpId().getBytes(StandardCharsets.UTF_8));
        if (!MessageDigest.isEqual(expectedRpIdHash, rpIdHash)) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_rpid_mismatch");
        }
        int flags = authData[32] & 0xFF;
        boolean up = (flags & FLAG_UP) != 0;
        boolean uv = (flags & FLAG_UV) != 0;
        boolean be = (flags & FLAG_BE) != 0;
        boolean bs = (flags & FLAG_BS) != 0;
        if (!up) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_user_presence_required");
        }
        if (ctx.requireUserVerification() && !uv) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_user_verification_required");
        }
        long signCount = Integer.toUnsignedLong(ByteBuffer.wrap(authData, 33, 4).getInt());
        return new ParsedAuthData(rpIdHash, up, uv, be, bs, signCount);
    }

    private static boolean verifySignature(
            String publicKeySpkiB64Url, String keyAlgorithm, byte[] payload, byte[] signatureBytes) {
        try {
            byte[] spkiBytes = decodeBase64Url(publicKeySpkiB64Url);
            PublicKey publicKey = parsePublicKey(spkiBytes, keyAlgorithm);
            String sigAlg = "RS256".equalsIgnoreCase(keyAlgorithm) ? "SHA256withRSA" : "SHA256withECDSA";
            Signature verifier = Signature.getInstance(sigAlg);
            verifier.initVerify(publicKey);
            verifier.update(payload);
            return verifier.verify(signatureBytes);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private static PublicKey parsePublicKey(byte[] spkiBytes, String keyAlgorithm) {
        try {
            String factoryAlg = "RS256".equalsIgnoreCase(keyAlgorithm) ? "RSA" : "EC";
            return KeyFactory.getInstance(factoryAlg).generatePublic(new X509EncodedKeySpec(spkiBytes));
        } catch (GeneralSecurityException e) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.auth.passkey_public_key_invalid");
        }
    }

    private static String resolveAlgorithm(Integer coseAlg) {
        if (coseAlg == null || coseAlg == -7) {
            return "ES256";
        }
        if (coseAlg == -257) {
            return "RS256";
        }
        throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.auth.passkey_algorithm_unsupported");
    }

    public static byte[] decodeBase64Url(String raw) {
        if (!EmptyValues.hasText(raw)) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_invalid");
        }
        try {
            return Base64.getUrlDecoder().decode(raw.trim());
        } catch (IllegalArgumentException e) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_invalid");
        }
    }

    public static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
