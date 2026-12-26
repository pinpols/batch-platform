package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TOTP 编解码与恢复码哈希")
class TotpCodecTest {

    @Test
    @DisplayName("应生成合法密钥、校验动态码并防同时间步重放")
    void shouldGenerateSecretAndVerifyCodeWithReplayProtection() {
        String secret = TotpCodec.generateSecretBase32();
        assertThat(secret).hasSize(32).matches("[A-Z2-7]+");

        String uri = TotpCodec.buildOtpAuthUri("OtterFlow", "alice", secret);
        assertThat(uri).startsWith("otpauth://totp/OtterFlow:alice?secret=" + secret);

        Instant now = Instant.ofEpochSecond(1_766_700_000L);
        String code = TotpCodec.generateCodeAt(secret, now);
        assertThat(code).hasSize(6).matches("\\d{6}");

        OptionalLong firstStep = TotpCodec.verifyCode(secret, code, now, null);
        assertThat(firstStep).isPresent();

        // 相同时间步重放必须被拒绝
        OptionalLong replayed = TotpCodec.verifyCode(secret, code, now, firstStep.getAsLong());
        assertThat(replayed).isEmpty();

        // 下一个时间步的新动态码应通过
        Instant nextWindow = now.plusSeconds(30);
        String nextCode = TotpCodec.generateCodeAt(secret, nextWindow);
        OptionalLong nextStep = TotpCodec.verifyCode(secret, nextCode, nextWindow, firstStep.getAsLong());
        assertThat(nextStep).isPresent();
        assertThat(nextStep.getAsLong()).isGreaterThan(firstStep.getAsLong());
    }

    @Test
    @DisplayName("应生成格式化恢复码并做大小写与连字符归一化哈希")
    void shouldGenerateFormattedRecoveryCodesAndNormalizeHash() {
        List<String> codes = TotpCodec.generateRecoveryCodes(10);
        assertThat(codes).hasSize(10);
        assertThat(codes).allSatisfy(c -> assertThat(c).matches("[A-Z2-9]{4}-[A-Z2-9]{4}"));

        String hashWithDash = TotpCodec.hashRecoveryCode("t-1", 42L, codes.get(0));
        String hashWithoutDash = TotpCodec.hashRecoveryCode(
                "t-1", 42L, codes.get(0).replace("-", "").toLowerCase());
        assertThat(hashWithDash).isEqualTo(hashWithoutDash).hasSize(64);
        assertThat(hashWithDash).isNotEqualTo(TotpCodec.hashRecoveryCode("t-2", 42L, codes.get(0)));
    }
}
