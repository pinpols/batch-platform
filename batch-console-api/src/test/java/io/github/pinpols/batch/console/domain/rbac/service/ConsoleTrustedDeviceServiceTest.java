package io.github.pinpols.batch.console.domain.rbac.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.console.config.ConsoleSecurityProperties;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleTrustedDeviceResponses;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserAccountEntity;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserTrustedDeviceEntity;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleTrustedDeviceMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.rbac.param.ConsoleTrustedDeviceOverflowRevokeParam;
import io.github.pinpols.batch.console.domain.rbac.param.ConsoleTrustedDeviceTokenLookupParam;
import io.github.pinpols.batch.console.domain.rbac.param.ConsoleTrustedDeviceTouchParam;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleRoles;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleUserAccount;

@ExtendWith(MockitoExtension.class)
@DisplayName("可信浏览器设备服务：资格策略、签发配额与撤销")
class ConsoleTrustedDeviceServiceTest {

    @Mock
    private ConsoleTrustedDeviceMapper trustedDeviceMapper;

    @Mock
    private ConsoleUserAccountMapper userAccountMapper;

    private ConsoleSecurityProperties securityProperties;
    private ConsoleTrustedDeviceService service;

    @BeforeEach
    void setUp() {
        securityProperties = new ConsoleSecurityProperties();
        securityProperties.getAuthCapabilities().setTrustedDeviceEnabled(true);
        service = new ConsoleTrustedDeviceService(trustedDeviceMapper, userAccountMapper, securityProperties);
    }

    private ConsoleUserAccount account(Set<String> roles) {
        return new ConsoleUserAccount("t-1", "alice", "Alice", "hash", roles, true, false);
    }

    private ConsoleUserAccountEntity accountEntity(String authoritiesCsv) {
        ConsoleUserAccountEntity acc = new ConsoleUserAccountEntity();
        acc.setId(10L);
        acc.setTenantId("t-1");
        acc.setUsername("alice");
        acc.setEnabled(true);
        acc.setAuthoritiesCsv(authoritiesCsv);
        return acc;
    }

    @Test
    @DisplayName("默认禁止管理员签发可信设备并允许普通用户，放开开关后允许管理员")
    void shouldBlockAdminsByDefaultAndAllowStandardUsersForEligibility() {
        assertThat(service.isAccountEligible(account(Set.of(ConsoleRoles.TENANT_USER))))
                .isTrue();
        assertThat(service.isAccountEligible(account(Set.of(ConsoleRoles.AUDITOR))))
                .isTrue();
        assertThat(service.isAccountEligible(account(Set.of(ConsoleRoles.ADMIN))))
                .isFalse();
        assertThat(service.isAccountEligible(account(Set.of(ConsoleRoles.TENANT_ADMIN))))
                .isFalse();

        securityProperties.getAuthCapabilities().setTrustedDeviceAllowAdmin(true);
        assertThat(service.isAccountEligible(account(Set.of(ConsoleRoles.ADMIN))))
                .isTrue();
    }

    @Test
    @DisplayName("签发可信设备时加账号锁、仅存令牌哈希并裁剪超出配额的旧记录")
    void shouldLockAccountStoreHashAndEnforceQuotaOnIssue() {
        ConsoleUserAccount user = account(Set.of(ConsoleRoles.TENANT_USER));
        when(userAccountMapper.findByUsernameIgnoreCase("alice"))
                .thenReturn(Optional.of(accountEntity(ConsoleRoles.TENANT_USER)));
        when(trustedDeviceMapper.lockAccountForDeviceQuota("t-1", 10L)).thenReturn(10L);
        when(trustedDeviceMapper.insert(any())).thenAnswer(inv -> {
            ConsoleUserTrustedDeviceEntity entity = inv.getArgument(0);
            entity.setId(99L);
            return 1;
        });

        Optional<ConsoleTrustedDeviceService.IssuedDevice> issued = service.issueTrustedDevice(
                user,
                null,
                "10.0.0.1",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/130.0.0.0 Safari/537.36");

        assertThat(issued).isPresent();
        assertThat(issued.get().id()).isEqualTo(99L);
        assertThat(issued.get().rawToken()).isNotBlank();

        ArgumentCaptor<ConsoleUserTrustedDeviceEntity> captor =
                ArgumentCaptor.forClass(ConsoleUserTrustedDeviceEntity.class);
        verify(trustedDeviceMapper).insert(captor.capture());
        ConsoleUserTrustedDeviceEntity saved = captor.getValue();
        assertThat(saved.getDeviceTokenHash())
                .isEqualTo(ConsoleTrustedDeviceService.hashToken(issued.get().rawToken()));
        assertThat(saved.getDeviceTokenHash()).isNotEqualTo(issued.get().rawToken());
        assertThat(saved.getDeviceName()).isEqualTo("macOS · Chrome");

        ArgumentCaptor<ConsoleTrustedDeviceOverflowRevokeParam> overflowCaptor =
                ArgumentCaptor.forClass(ConsoleTrustedDeviceOverflowRevokeParam.class);
        verify(trustedDeviceMapper).revokeOldestOverflow(overflowCaptor.capture());
        assertThat(overflowCaptor.getValue().tenantId()).isEqualTo("t-1");
        assertThat(overflowCaptor.getValue().accountId()).isEqualTo(10L);
        assertThat(overflowCaptor.getValue().keepCount()).isEqualTo(10);
    }

    @Test
    @DisplayName("不具资格的管理员校验可信设备时直接拒绝且不查库")
    void shouldRejectIneligibleAdminWithoutQueryingDbOnVerify() {
        ConsoleUserAccount admin = account(Set.of(ConsoleRoles.ADMIN));
        boolean verified = service.verifyAndTouchTrustedDevice(admin, "raw-token", "10.0.0.1", "Safari");

        assertThat(verified).isFalse();
        verify(trustedDeviceMapper, never()).findActiveByTokenHash(any(ConsoleTrustedDeviceTokenLookupParam.class));
    }

    @Test
    @DisplayName("令牌哈希匹配时校验通过并更新最近使用时间")
    void shouldSucceedAndTouchRowWhenTrustedDeviceHashMatches() {
        ConsoleUserAccount user = account(Set.of(ConsoleRoles.TENANT_USER));
        String raw = "sample-device-token";
        ConsoleUserTrustedDeviceEntity row = new ConsoleUserTrustedDeviceEntity();
        row.setId(42L);
        row.setTenantId("t-1");
        row.setAccountId(10L);
        row.setDeviceTokenHash(ConsoleTrustedDeviceService.hashToken(raw));

        when(userAccountMapper.findByUsernameIgnoreCase("alice"))
                .thenReturn(Optional.of(accountEntity(ConsoleRoles.TENANT_USER)));
        when(trustedDeviceMapper.findActiveByTokenHash(any(ConsoleTrustedDeviceTokenLookupParam.class)))
                .thenReturn(Optional.of(row));
        when(trustedDeviceMapper.touchLastUsed(any(ConsoleTrustedDeviceTouchParam.class)))
                .thenReturn(1);

        assertThat(service.verifyAndTouchTrustedDevice(user, raw, "10.0.0.2", "UA"))
                .isTrue();

        ArgumentCaptor<ConsoleTrustedDeviceTokenLookupParam> lookupCaptor =
                ArgumentCaptor.forClass(ConsoleTrustedDeviceTokenLookupParam.class);
        verify(trustedDeviceMapper).findActiveByTokenHash(lookupCaptor.capture());
        assertThat(lookupCaptor.getValue().tokenHash()).isEqualTo(ConsoleTrustedDeviceService.hashToken(raw));
        assertThat(lookupCaptor.getValue().tenantId()).isEqualTo("t-1");
        assertThat(lookupCaptor.getValue().accountId()).isEqualTo(10L);

        ArgumentCaptor<ConsoleTrustedDeviceTouchParam> touchCaptor =
                ArgumentCaptor.forClass(ConsoleTrustedDeviceTouchParam.class);
        verify(trustedDeviceMapper).touchLastUsed(touchCaptor.capture());
        assertThat(touchCaptor.getValue().id()).isEqualTo(42L);
        assertThat(touchCaptor.getValue().lastIp()).isEqualTo("10.0.0.2");
        assertThat(touchCaptor.getValue().userAgent()).isEqualTo("UA");
    }

    @Test
    @DisplayName("仅撤销当前设备时通知清理浏览器 Cookie")
    void shouldClearCookieOnlyWhenRevokingCurrentDevice() {
        ConsoleUserAccountEntity acc = accountEntity(ConsoleRoles.TENANT_USER);

        String currentRaw = "current-token";
        ConsoleUserTrustedDeviceEntity currentRow = new ConsoleUserTrustedDeviceEntity();
        currentRow.setId(5L);
        currentRow.setTenantId("t-1");
        currentRow.setAccountId(10L);
        currentRow.setDeviceTokenHash(ConsoleTrustedDeviceService.hashToken(currentRaw));
        currentRow.setDeviceName("macOS · Chrome");
        currentRow.setCreatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        currentRow.setLastUsedAt(OffsetDateTime.now(ZoneOffset.UTC));
        currentRow.setExpiresAt(OffsetDateTime.now(ZoneOffset.UTC).plusDays(30));

        ConsoleUserTrustedDeviceEntity otherRow = new ConsoleUserTrustedDeviceEntity();
        otherRow.setId(6L);
        otherRow.setTenantId("t-1");
        otherRow.setAccountId(10L);
        otherRow.setDeviceTokenHash(ConsoleTrustedDeviceService.hashToken("other-token"));

        when(userAccountMapper.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(acc));
        when(trustedDeviceMapper.findByIdAndAccount(5L, "t-1", 10L)).thenReturn(Optional.of(currentRow));
        when(trustedDeviceMapper.findByIdAndAccount(6L, "t-1", 10L)).thenReturn(Optional.of(otherRow));
        when(trustedDeviceMapper.revokeOne(anyLong(), eq("t-1"), eq(10L), any()))
                .thenReturn(1);
        when(trustedDeviceMapper.listActiveByAccount(eq("t-1"), eq(10L), any(), any()))
                .thenReturn(List.of(currentRow));

        ConsoleTrustedDeviceResponses.DeviceList list = service.listDevices("alice", currentRaw);
        assertThat(list.eligible()).isTrue();
        assertThat(list.items()).hasSize(1);
        assertThat(list.items().get(0).currentDevice()).isTrue();

        ConsoleTrustedDeviceResponses.RevokeResult revokedOther = service.revokeDevice("alice", 6L, currentRaw);
        assertThat(revokedOther.revokedCount()).isEqualTo(1);
        assertThat(revokedOther.currentDeviceCleared()).isFalse();

        ConsoleTrustedDeviceResponses.RevokeResult revokedCurrent = service.revokeDevice("alice", 5L, currentRaw);
        assertThat(revokedCurrent.revokedCount()).isEqualTo(1);
        assertThat(revokedCurrent.currentDeviceCleared()).isTrue();
    }
}
