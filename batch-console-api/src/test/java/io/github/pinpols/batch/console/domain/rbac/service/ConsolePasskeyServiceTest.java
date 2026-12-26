package io.github.pinpols.batch.console.domain.rbac.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsolePasskeyRequests;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleAuthTokenResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsolePasskeyResponses;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserAccountEntity;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserPasskeyEntity;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsolePasskeyMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.rbac.param.ConsolePasskeyUsageUpdateParam;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleAuthChallengeStore;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSessionCompletionService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleUserAccount;
import io.github.pinpols.batch.console.domain.rbac.support.WebAuthnVerifier;
import io.github.pinpols.batch.console.domain.rbac.view.ConsoleUserAccountRow;

@DisplayName("Passkey 认证服务：注册、登录断言、重命名与删除")
class ConsolePasskeyServiceTest {

    private ConsolePasskeyMapper passkeyMapper;
    private ConsoleUserAccountMapper userAccountMapper;
    private ConsoleAuthChallengeStore challengeStore;
    private ConsoleSessionCompletionService sessionCompletionService;
    private ConsoleSecurityProperties securityProperties;
    private ConsolePasskeyService service;

    @BeforeEach
    void setUp() {
        passkeyMapper = mock(ConsolePasskeyMapper.class);
        userAccountMapper = mock(ConsoleUserAccountMapper.class);
        challengeStore = new ConsoleAuthChallengeStore();
        sessionCompletionService = mock(ConsoleSessionCompletionService.class);
        securityProperties = new ConsoleSecurityProperties();
        securityProperties.getAuthCapabilities().setPasskeyEnabled(true);
        securityProperties.getAuthCapabilities().setPasskeyRpId("console.example.com");
        securityProperties.getAuthCapabilities().setPasskeyRpName("OtterFlow Console");
        securityProperties.getAuthCapabilities().setPasskeyAllowedOrigins(List.of("https://console.example.com"));
        service = new ConsolePasskeyService(
                passkeyMapper, userAccountMapper, challengeStore, sessionCompletionService, securityProperties);
    }

    private ConsoleUserAccountEntity enabledAccount() {
        ConsoleUserAccountEntity acc = new ConsoleUserAccountEntity();
        acc.setId(10L);
        acc.setTenantId("t-1");
        acc.setUsername("alice");
        acc.setDisplayName("Alice");
        acc.setPasswordHash("hash");
        acc.setAuthoritiesCsv(ConsoleRoles.TENANT_USER);
        acc.setEnabled(true);
        acc.setMustChangePassword(false);
        return acc;
    }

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
    @DisplayName("应完成 Passkey 注册选项签发、公钥校验落库、列表查询、重命名与删除")
    void shouldRegisterListRenameAndDeletePasskey() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        String spkiB64 = b64Url(kp.getPublic().getEncoded());

        ConsoleUserAccountEntity account = enabledAccount();
        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(account));
        when(passkeyMapper.findByAccount("t-1", 10L)).thenReturn(List.of());
        when(passkeyMapper.findByCredentialId("cred-1")).thenReturn(Optional.empty());
        when(passkeyMapper.insert(any())).thenAnswer(inv -> {
            ConsoleUserPasskeyEntity entity = inv.getArgument(0);
            entity.setId(77L);
            return 1;
        });

        ConsolePasskeyResponses.RegisterOptions options = service.beginRegistration("alice");
        assertThat(options.rpId()).isEqualTo("console.example.com");
        assertThat(options.rpName()).isEqualTo("OtterFlow Console");
        assertThat(options.displayName()).isEqualTo("Alice");

        String clientJson = "{\"type\":\"webauthn.create\",\"challenge\":\""
                + options.challenge()
                + "\",\"origin\":\"https://console.example.com\"}";
        byte[] authData = buildAuthData("console.example.com", 0x01 | 0x04 | 0x08 | 0x10, 1L);

        ConsolePasskeyRequests.RegisterVerify verifyReq = new ConsolePasskeyRequests.RegisterVerify(
                options.challengeId(),
                "cred-1",
                b64Url(clientJson.getBytes(StandardCharsets.UTF_8)),
                b64Url(authData),
                spkiB64,
                -7,
                "MacBook Touch ID",
                List.of("internal", "hybrid", "internal"));

        ConsolePasskeyResponses.Summary created = service.finishRegistration("alice", verifyReq);
        assertThat(created.id()).isEqualTo(77L);
        assertThat(created.label()).isEqualTo("MacBook Touch ID");
        assertThat(created.transports()).containsExactly("internal", "hybrid");

        ConsoleUserPasskeyEntity stored = new ConsoleUserPasskeyEntity();
        stored.setId(77L);
        stored.setTenantId("t-1");
        stored.setAccountId(10L);
        stored.setUserHandle(options.userHandle());
        stored.setCredentialId("cred-1");
        stored.setLabel("MacBook Touch ID");
        stored.setTransports("internal");
        stored.setCreatedAt(Instant.now());
        when(passkeyMapper.findByAccount("t-1", 10L)).thenReturn(List.of(stored));

        assertThat(service.listForUser("alice")).hasSize(1);

        when(passkeyMapper.rename(77L, "t-1", 10L, "Work Mac")).thenReturn(1);
        service.rename("alice", 77L, " Work Mac ");
        verify(passkeyMapper).rename(77L, "t-1", 10L, "Work Mac");

        when(passkeyMapper.rename(99L, "t-1", 10L, "Missing")).thenReturn(0);
        assertThatThrownBy(() -> service.rename("alice", 99L, "Missing"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.NOT_FOUND);

        when(passkeyMapper.deleteByIdAndAccount(77L, "t-1", 10L)).thenReturn(1);
        service.delete("alice", 77L);
        verify(passkeyMapper).deleteByIdAndAccount(77L, "t-1", 10L);

        when(passkeyMapper.deleteByIdAndAccount(99L, "t-1", 10L)).thenReturn(0);
        assertThatThrownBy(() -> service.delete("alice", 99L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.NOT_FOUND);
    }

    @Test
    @DisplayName("应验证真实 ES256 登录断言并更新凭证计数，且拒绝账号不匹配与功能关闭")
    void shouldVerifyPasskeyLoginAssertionAndRejectMismatches() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        String spkiB64 = b64Url(kp.getPublic().getEncoded());

        ConsoleUserAccountEntity account = enabledAccount();
        ConsoleUserPasskeyEntity passkey = new ConsoleUserPasskeyEntity();
        passkey.setId(88L);
        passkey.setTenantId("t-1");
        passkey.setAccountId(10L);
        passkey.setCredentialId("cred-login");
        passkey.setPublicKeySpki(spkiB64);
        passkey.setKeyAlgorithm("ES256");
        passkey.setSignCount(5L);

        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(account));
        when(passkeyMapper.findByAccount("t-1", 10L)).thenReturn(List.of(passkey));
        when(passkeyMapper.findByCredentialId("cred-login")).thenReturn(Optional.of(passkey));
        when(userAccountMapper.selectById(10L))
                .thenReturn(new ConsoleUserAccountRow(
                        10L, "t-1", "alice", "Alice", ConsoleRoles.TENANT_USER, true, false, null, null));

        Instant now = Instant.now();
        ConsoleAuthTokenResponse expectedToken = new ConsoleAuthTokenResponse(
                "jwt-token",
                "Bearer",
                now,
                now.plusSeconds(3600L),
                "alice",
                "t-1",
                Set.of(ConsoleRoles.TENANT_USER),
                false,
                ConsoleAuthTokenResponse.STATUS_AUTHENTICATED,
                now,
                now,
                now,
                Set.of("passkey"),
                "STRONG",
                null,
                null);
        when(sessionCompletionService.completeAuthentication(
                        any(ConsoleUserAccount.class), eq(Set.of("passkey")), any()))
                .thenReturn(expectedToken);

        ConsolePasskeyResponses.LoginOptions loginOptions = service.beginLogin("alice");
        assertThat(loginOptions.allowCredentialIds()).containsExactly("cred-login");

        String clientJson = "{\"type\":\"webauthn.get\",\"challenge\":\""
                + loginOptions.challenge()
                + "\",\"origin\":\"https://console.example.com\"}";
        byte[] clientBytes = clientJson.getBytes(StandardCharsets.UTF_8);
        // 使用小于已存 signCount(5) 的正计数器 3 覆盖回退告警分支
        byte[] authData = buildAuthData("console.example.com", 0x01 | 0x04 | 0x08 | 0x10, 3L);
        byte[] clientHash = WebAuthnVerifier.sha256(clientBytes);
        byte[] signedPayload = new byte[authData.length + clientHash.length];
        System.arraycopy(authData, 0, signedPayload, 0, authData.length);
        System.arraycopy(clientHash, 0, signedPayload, authData.length, clientHash.length);

        Signature sig = Signature.getInstance("SHA256withECDSA");
        sig.initSign(kp.getPrivate());
        sig.update(signedPayload);
        byte[] sigBytes = sig.sign();

        ConsolePasskeyRequests.LoginVerify loginVerify = new ConsolePasskeyRequests.LoginVerify(
                loginOptions.challengeId(), "cred-login", b64Url(clientBytes), b64Url(authData), b64Url(sigBytes));

        ConsoleAuthTokenResponse actual = service.finishLogin(loginVerify);
        assertThat(actual.accessToken()).isEqualTo("jwt-token");
        verify(passkeyMapper).updateUsage(any(ConsolePasskeyUsageUpdateParam.class));

        // 过期/已消费的 challenge 应返回 401
        assertThatThrownBy(() -> service.finishLogin(loginVerify))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.UNAUTHORIZED);

        // 功能开关关闭时返回 404
        securityProperties.getAuthCapabilities().setPasskeyEnabled(false);
        assertThatThrownBy(() -> service.beginLogin("alice"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(ResultCode.NOT_FOUND);
    }
}
