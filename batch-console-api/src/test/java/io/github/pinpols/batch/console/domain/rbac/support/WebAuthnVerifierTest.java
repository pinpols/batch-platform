package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.exception.BizException;

@DisplayName("WebAuthn 断言验证与一次性挑战存储")
class WebAuthnVerifierTest {

    private static String b64Url(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    private static byte[] buildAuthData(String rpId, int flags, long signCount) {
        byte[] rpIdHash = WebAuthnVerifier.sha256(rpId.getBytes(StandardCharsets.UTF_8));
        ByteBuffer buf = ByteBuffer.allocate(37);
        buf.put(rpIdHash);
        buf.put((byte) flags);
        buf.putInt((int) signCount);
        return buf.array();
    }

    @Test
    @DisplayName("应验证真实 ES256 断言并拒绝篡改 Origin、缺少 UV 或未配置白名单")
    void shouldVerifyRealEs256AssertionAndRejectTamperedOriginOrMissingUv() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        String spkiB64 = b64Url(kp.getPublic().getEncoded());

        String challenge = "random-challenge-xyz";
        String origin = "https://console.example.com";
        String rpId = "console.example.com";
        String clientJson =
                "{\"type\":\"webauthn.get\",\"challenge\":\"" + challenge + "\",\"origin\":\"" + origin + "\"}";
        byte[] clientBytes = clientJson.getBytes(StandardCharsets.UTF_8);
        byte[] authData = buildAuthData(rpId, 0x01 | 0x04 | 0x08 | 0x10, 5L);

        byte[] clientHash = WebAuthnVerifier.sha256(clientBytes);
        byte[] signedPayload = new byte[authData.length + clientHash.length];
        System.arraycopy(authData, 0, signedPayload, 0, authData.length);
        System.arraycopy(clientHash, 0, signedPayload, authData.length, clientHash.length);

        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(kp.getPrivate());
        sig.update(signedPayload);
        byte[] sigBytes = sig.sign();

        WebAuthnVerifier.VerificationContext ctx =
                new WebAuthnVerifier.VerificationContext("webauthn.get", challenge, rpId, List.of(origin), true);
        WebAuthnVerifier.ParsedAuthData parsed = WebAuthnVerifier.verifyAssertion(
                b64Url(clientBytes), b64Url(authData), b64Url(sigBytes), spkiB64, "ES256", ctx);

        assertThat(parsed.userPresent()).isTrue();
        assertThat(parsed.userVerified()).isTrue();
        assertThat(parsed.backupEligible()).isTrue();
        assertThat(parsed.backupState()).isTrue();
        assertThat(parsed.signCount()).isEqualTo(5L);

        // 错误 Origin 必须拒绝
        WebAuthnVerifier.VerificationContext badOriginCtx = new WebAuthnVerifier.VerificationContext(
                "webauthn.get", challenge, rpId, List.of("https://evil.example.com"), true);
        assertThatThrownBy(() -> WebAuthnVerifier.verifyAssertion(
                        b64Url(clientBytes), b64Url(authData), b64Url(sigBytes), spkiB64, "ES256", badOriginCtx))
                .isInstanceOf(BizException.class);

        // 未设置 UV 标志时拒绝
        byte[] noUvAuthData = buildAuthData(rpId, 0x01, 6L);
        assertThatThrownBy(() -> WebAuthnVerifier.verifyAssertion(
                        b64Url(clientBytes), b64Url(noUvAuthData), b64Url(sigBytes), spkiB64, "ES256", ctx))
                .isInstanceOf(BizException.class);

        // 非 localhost 域名未显式配置 allowedOrigins 时必须 Fail-Closed 拒绝
        WebAuthnVerifier.VerificationContext emptyOriginsProdCtx =
                new WebAuthnVerifier.VerificationContext("webauthn.get", challenge, rpId, List.of(), true);
        assertThatThrownBy(() -> WebAuthnVerifier.verifyAssertion(
                        b64Url(clientBytes), b64Url(authData), b64Url(sigBytes), spkiB64, "ES256", emptyOriginsProdCtx))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("挑战存储应按用途隔离并原子消费防止重放")
    void shouldConsumeChallengeAtomicallyAndIsolatePurpose() {
        ConsoleAuthChallengeStore store = new ConsoleAuthChallengeStore();
        ConsoleAuthChallengeStore.StoredChallenge created =
                store.create(ConsoleAuthChallengeStore.Purpose.MFA_LOGIN, "val", "alice", "t1", 1L, null);

        // 错误用途不能消费，且消费后原挑战已清除防探测
        assertThat(store.consume(created.challengeId(), ConsoleAuthChallengeStore.Purpose.PASSKEY_LOGIN))
                .isEmpty();

        ConsoleAuthChallengeStore.StoredChallenge second =
                store.create(ConsoleAuthChallengeStore.Purpose.MFA_LOGIN, "val2", "alice", "t1", 1L, null);
        assertThat(store.consume(second.challengeId(), ConsoleAuthChallengeStore.Purpose.MFA_LOGIN))
                .isPresent();
        // 二次重放必须为空
        assertThat(store.consume(second.challengeId(), ConsoleAuthChallengeStore.Purpose.MFA_LOGIN))
                .isEmpty();
    }
}
