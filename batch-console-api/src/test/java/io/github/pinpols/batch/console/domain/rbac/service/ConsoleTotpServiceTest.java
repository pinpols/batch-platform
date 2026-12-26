package io.github.pinpols.batch.console.domain.rbac.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.service.SecretPayloadProtector;
import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTotpResponses;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserAccountEntity;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserTotpEntity;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleTotpMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleTrustedDeviceMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.rbac.support.ConsolePasswordHasher;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSessionRegistry;
import io.github.pinpols.batch.console.domain.rbac.support.TotpCodec;
import io.github.pinpols.batch.console.shared.security.ConsoleAuthMethod;

@ExtendWith(MockitoExtension.class)
@DisplayName("TOTP 认证因子服务：绑定并发、关闭与恢复码重生成")
class ConsoleTotpServiceTest {

    @Mock
    private ConsoleTotpMapper totpMapper;

    @Mock
    private ConsoleUserAccountMapper userAccountMapper;

    @Mock
    private SecretPayloadProtector secretPayloadProtector;

    @Mock
    private ConsolePasswordHasher passwordHasher;

    @Mock
    private ConsoleSessionRegistry sessionRegistry;

    private ConsoleSecurityProperties securityProperties;
    private ConsoleTotpService service;

    @BeforeEach
    void setUp() {
        securityProperties = new ConsoleSecurityProperties();
        securityProperties.getAuthCapabilities().setTotpEnabled(true);
        service = new ConsoleTotpService(
                totpMapper,
                userAccountMapper,
                secretPayloadProtector,
                passwordHasher,
                sessionRegistry,
                securityProperties);
    }

    private ConsoleUserAccountEntity enabledAccount() {
        ConsoleUserAccountEntity acc = new ConsoleUserAccountEntity();
        acc.setId(10L);
        acc.setTenantId("t-1");
        acc.setUsername("alice");
        acc.setPasswordHash("hashed");
        acc.setEnabled(true);
        return acc;
    }

    @Test
    @DisplayName("并发激活抢先完成时重新发起绑定应返回状态冲突")
    void shouldThrowConflictWhenConcurrentActivationWinsEnrollmentRace() {
        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(enabledAccount()));
        when(totpMapper.findByAccount("t-1", 10L)).thenReturn(Optional.empty());
        when(secretPayloadProtector.protect(anyString())).thenReturn("enc-secret");
        // 并发确认恰好先于本次 upsert 完成，条件更新返回 0 行
        when(totpMapper.upsertPendingSecret("t-1", 10L, "enc-secret")).thenReturn(0);

        assertThatThrownBy(() -> service.beginEnrollment("alice"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.STATE_CONFLICT);
    }

    @Test
    @DisplayName("确认绑定遇到过期密钥时拒绝且不签发恢复码")
    void shouldRejectStaleSecretWithoutIssuingRecoveryCodesOnConfirm() {
        String secret = TotpCodec.generateSecretBase32();
        String code = TotpCodec.generateCodeAt(secret, Instant.now());
        ConsoleUserTotpEntity pending = new ConsoleUserTotpEntity();
        pending.setAccountId(10L);
        pending.setTenantId("t-1");
        pending.setSecretEncrypted("enc-A");
        pending.setEnabled(false);

        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(enabledAccount()));
        when(totpMapper.findByAccount("t-1", 10L)).thenReturn(Optional.of(pending));
        when(secretPayloadProtector.reveal("enc-A")).thenReturn(secret);
        when(totpMapper.activateTotp(eq("t-1"), eq(10L), eq("enc-A"), anyLong()))
                .thenReturn(0);

        assertThatThrownBy(() -> service.confirmEnrollment("alice", code))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.STATE_CONFLICT);
        verify(totpMapper, never()).insertRecoveryCode(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("关闭 TOTP 按单会话策略如实回报会话撤销与重登要求")
    void shouldReportSessionRevocationAccuratelyPerSingleSessionPolicyOnDisable() {
        String secret = TotpCodec.generateSecretBase32();
        String code = TotpCodec.generateCodeAt(secret, Instant.now());
        ConsoleUserTotpEntity active = new ConsoleUserTotpEntity();
        active.setAccountId(10L);
        active.setTenantId("t-1");
        active.setSecretEncrypted("enc-A");
        active.setEnabled(true);

        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(enabledAccount()));
        when(passwordHasher.matches("secret-pwd", "hashed")).thenReturn(true);
        when(totpMapper.findByAccountForUpdate("t-1", 10L)).thenReturn(Optional.of(active));
        when(secretPayloadProtector.reveal("enc-A")).thenReturn(secret);
        when(totpMapper.updateLastUsedStep(eq("t-1"), eq(10L), anyLong())).thenReturn(1);

        // 单会话模式关闭时，不伪称旧会话已失效
        securityProperties.setSingleSessionEnabled(false);
        ConsoleTotpResponses.DisableResult keepSession = service.disable("alice", "secret-pwd", code);
        assertThat(keepSession.disabled()).isTrue();
        assertThat(keepSession.sessionsRevoked()).isFalse();
        assertThat(keepSession.reauthenticationRequired()).isFalse();
        verify(sessionRegistry, never()).nextSessionVersion(anyString(), anyString());

        // 单会话模式开启时，明确推进版本并要求重新登录
        securityProperties.setSingleSessionEnabled(true);
        ConsoleTotpResponses.DisableResult revoked = service.disable("alice", "secret-pwd", code);
        assertThat(revoked.disabled()).isTrue();
        assertThat(revoked.sessionsRevoked()).isTrue();
        assertThat(revoked.reauthenticationRequired()).isTrue();
        verify(sessionRegistry).nextSessionVersion("alice", "t-1");
    }

    @Test
    @DisplayName("重生成恢复码加行锁并在并发已关闭时拒绝写入")
    void shouldAcquireRowLockAndRejectRegenerateWhenDisabledConcurrently() {
        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(enabledAccount()));
        when(passwordHasher.matches("secret-pwd", "hashed")).thenReturn(true);
        // 并发关闭 TOTP 先释放行锁并删除记录，等待锁后返回空
        when(totpMapper.findByAccountForUpdate("t-1", 10L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.regenerateRecoveryCodes("alice", "secret-pwd"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.STATE_CONFLICT);
        verify(totpMapper).findByAccountForUpdate("t-1", 10L);
        verify(totpMapper, never()).deleteAllRecoveryCodes(anyString(), anyLong());
        verify(totpMapper, never()).insertRecoveryCode(anyString(), anyLong(), anyString());
    }

    @Test
    @DisplayName("关闭 TOTP 加行锁并在并发已关闭时拒绝重复删除")
    void shouldAcquireRowLockAndRejectDisableWhenAlreadyDisabledConcurrently() {
        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(enabledAccount()));
        when(passwordHasher.matches("secret-pwd", "hashed")).thenReturn(true);
        when(totpMapper.findByAccountForUpdate("t-1", 10L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.disable("alice", "secret-pwd", "123456"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.STATE_CONFLICT);
        verify(totpMapper).findByAccountForUpdate("t-1", 10L);
        verify(totpMapper, never()).deleteTotp(anyString(), anyLong());
        verify(sessionRegistry, never()).nextSessionVersion(anyString(), anyString());
    }

    @Test
    @DisplayName("关闭 TOTP 时撤销该账号全部可信浏览器记录")
    @SuppressWarnings("unchecked")
    void shouldRevokeAllTrustedDevicesForAccountWhenDisabled() {
        ConsoleTrustedDeviceMapper trustedDeviceMapper = mock(ConsoleTrustedDeviceMapper.class);
        ObjectProvider<ConsoleTrustedDeviceMapper> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(trustedDeviceMapper);
        ConsoleTotpService serviceWithDevices = new ConsoleTotpService(
                totpMapper,
                userAccountMapper,
                secretPayloadProtector,
                passwordHasher,
                sessionRegistry,
                securityProperties,
                provider);

        String secret = TotpCodec.generateSecretBase32();
        String code = TotpCodec.generateCodeAt(secret, Instant.now());
        ConsoleUserTotpEntity active = new ConsoleUserTotpEntity();
        active.setAccountId(10L);
        active.setTenantId("t-1");
        active.setSecretEncrypted("enc-A");
        active.setEnabled(true);

        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(enabledAccount()));
        when(passwordHasher.matches("secret-pwd", "hashed")).thenReturn(true);
        when(totpMapper.findByAccountForUpdate("t-1", 10L)).thenReturn(Optional.of(active));
        when(secretPayloadProtector.reveal("enc-A")).thenReturn(secret);
        when(totpMapper.updateLastUsedStep(eq("t-1"), eq(10L), anyLong())).thenReturn(1);

        serviceWithDevices.disable("alice", "secret-pwd", code);

        verify(trustedDeviceMapper).revokeAllByAccount(eq("t-1"), eq(10L), any());
    }

    @Test
    @DisplayName("应正常查询 TOTP 状态、发起绑定、激活确认并校验动态码与恢复码")
    void shouldHandleStatusEnrollmentConfirmAndLoginCodeVerification() {
        ConsoleUserAccountEntity acc = enabledAccount();
        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(acc));
        when(totpMapper.findByAccount("t-1", 10L)).thenReturn(Optional.empty());
        assertThat(service.status("alice").enabled()).isFalse();

        when(secretPayloadProtector.protect(anyString())).thenReturn("enc-new");
        when(totpMapper.upsertPendingSecret("t-1", 10L, "enc-new")).thenReturn(1);
        ConsoleTotpResponses.Setup setup = service.beginEnrollment("alice");
        assertThat(setup.secret()).isNotBlank();
        assertThat(setup.otpauthUri()).contains("otpauth://totp/");

        String code = TotpCodec.generateCodeAt(setup.secret(), Instant.now());
        ConsoleUserTotpEntity pending = new ConsoleUserTotpEntity();
        pending.setAccountId(10L);
        pending.setTenantId("t-1");
        pending.setSecretEncrypted("enc-new");
        pending.setEnabled(false);
        when(totpMapper.findByAccount("t-1", 10L)).thenReturn(Optional.of(pending));
        when(secretPayloadProtector.reveal("enc-new")).thenReturn(setup.secret());
        when(totpMapper.activateTotp(eq("t-1"), eq(10L), eq("enc-new"), anyLong()))
                .thenReturn(1);

        ConsoleTotpResponses.RecoveryCodes codes = service.confirmEnrollment("alice", code);
        assertThat(codes.enabled()).isTrue();
        assertThat(codes.recoveryCodes()).hasSize(10);

        pending.setEnabled(true);
        when(totpMapper.countUnusedRecoveryCodes("t-1", 10L)).thenReturn(10);
        assertThat(service.status("alice").remainingRecoveryCodes()).isEqualTo(10);

        when(totpMapper.updateLastUsedStep(eq("t-1"), eq(10L), anyLong())).thenReturn(1);
        assertThat(service.verifyFactorForLogin("alice", code)).isEqualTo(ConsoleAuthMethod.TOTP);

        when(totpMapper.consumeRecoveryCode(eq("t-1"), eq(10L), anyString())).thenReturn(1);
        assertThat(service.verifyFactorForLogin("alice", "ABCD-1234")).isEqualTo(ConsoleAuthMethod.RECOVERY_CODE);
    }
}
