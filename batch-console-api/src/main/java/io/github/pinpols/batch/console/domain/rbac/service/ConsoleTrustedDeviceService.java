package io.github.pinpols.batch.console.domain.rbac.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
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
import io.github.pinpols.batch.console.support.web.ConsoleClientDeviceSupport;

/**
 * 可信设备（Device Verification）领域服务。
 *
 * <p>安全设计：
 * <ul>
 *   <li>设备凭据为 256-bit 随机值，服务端仅持久化 SHA-256 哈希；</li>
 *   <li>同时受绝对有效期（{@code ttlDays}）与空闲超时（{@code idleDays}）约束；</li>
 *   <li>高权限管理员（{@code ROLE_ADMIN} / {@code ROLE_TENANT_ADMIN}）默认不可免重复 MFA，除非显式开启；</li>
 *   <li>签发新设备时行锁账号并裁剪超额最旧设备，防止并发签发突破上限。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class ConsoleTrustedDeviceService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final int TOKEN_BYTES = 32;
    private static final int MAX_USER_AGENT_LEN = 512;
    private static final int MAX_IP_LEN = 64;

    private final ConsoleTrustedDeviceMapper trustedDeviceMapper;
    private final ConsoleUserAccountMapper userAccountMapper;
    private final ConsoleSecurityProperties securityProperties;

    public record IssuedDevice(long id, String rawToken, Duration ttl, Instant expiresAt) {}

    public boolean isFeatureEnabled() {
        return securityProperties.getAuthCapabilities().isTrustedDeviceEnabled();
    }

    /** 校验账号是否符合可信设备策略（功能开启 + 角色分级策略）。 */
    public boolean isAccountEligible(ConsoleUserAccount account) {
        if (!isFeatureEnabled() || account == null || !account.enabled()) {
            return false;
        }
        return isRolesEligible(account.authorities());
    }

    public boolean isRolesEligible(Collection<String> roles) {
        if (!isFeatureEnabled()) {
            return false;
        }
        if (securityProperties.getAuthCapabilities().isTrustedDeviceAllowAdmin()) {
            return true;
        }
        if (EmptyValues.isEmpty(roles)) {
            return false;
        }
        for (String role : roles) {
            if (ConsoleRoles.ADMIN.equals(role) || ConsoleRoles.TENANT_ADMIN.equals(role)) {
                return false;
            }
        }
        return true;
    }

    /** 校验登录请求携带的可信设备凭据并原子刷新最近活跃时间；任一条件不满足返回 false。 */
    @Transactional
    public boolean verifyAndTouchTrustedDevice(
            ConsoleUserAccount account, String rawToken, String clientIp, String userAgent) {
        if (!isAccountEligible(account) || EmptyValues.isBlank(rawToken)) {
            return false;
        }
        Optional<ConsoleUserAccountEntity> entityOpt = resolveEnabledEntity(account);
        if (entityOpt.isEmpty()) { // empty-check: allow - Optional 判空
            return false;
        }
        ConsoleUserAccountEntity accountEntity = entityOpt.get();
        String tokenHash = hashToken(rawToken);
        OffsetDateTime now = utcNowOffset();
        OffsetDateTime idleCutoff = now.minusDays(effectiveIdleDays());
        ConsoleTrustedDeviceTokenLookupParam lookupParam = ConsoleTrustedDeviceTokenLookupParam.builder()
                .tokenHash(tokenHash)
                .tenantId(accountEntity.getTenantId())
                .accountId(accountEntity.getId())
                .now(now)
                .idleCutoff(idleCutoff)
                .build();
        Optional<ConsoleUserTrustedDeviceEntity> found = trustedDeviceMapper.findActiveByTokenHash(lookupParam);
        if (found.isEmpty()) { // empty-check: allow - Optional 判空
            return false;
        }
        ConsoleTrustedDeviceTouchParam touchParam = ConsoleTrustedDeviceTouchParam.builder()
                .id(found.get().getId())
                .tenantId(accountEntity.getTenantId())
                .accountId(accountEntity.getId())
                .lastIp(truncate(clientIp, MAX_IP_LEN))
                .userAgent(truncate(userAgent, MAX_USER_AGENT_LEN))
                .now(now)
                .idleCutoff(idleCutoff)
                .build();
        int updated = trustedDeviceMapper.touchLastUsed(touchParam);
        return updated == 1;
    }

    /** 在 MFA 验证通过后签发可信设备凭据；返回空表示当前账号不符合策略或功能未开启。 */
    @Transactional
    public Optional<IssuedDevice> issueTrustedDevice(
            ConsoleUserAccount account, String requestedDeviceName, String clientIp, String userAgent) {
        if (!isAccountEligible(account)) {
            return Optional.empty();
        }
        Optional<ConsoleUserAccountEntity> entityOpt = resolveEnabledEntity(account);
        if (entityOpt.isEmpty()) { // empty-check: allow - Optional 判空
            return Optional.empty();
        }
        ConsoleUserAccountEntity accountEntity = entityOpt.get();
        Long lockedAccountId =
                trustedDeviceMapper.lockAccountForDeviceQuota(accountEntity.getTenantId(), accountEntity.getId());
        if (lockedAccountId == null) {
            return Optional.empty();
        }
        String rawToken = generateRawToken();
        String tokenHash = hashToken(rawToken);
        OffsetDateTime now = utcNowOffset();
        int ttlDays = effectiveTtlDays();
        OffsetDateTime expiresAt = now.plusDays(ttlDays);
        OffsetDateTime idleCutoff = now.minusDays(effectiveIdleDays());

        ConsoleUserTrustedDeviceEntity entity = new ConsoleUserTrustedDeviceEntity();
        entity.setTenantId(accountEntity.getTenantId());
        entity.setAccountId(accountEntity.getId());
        entity.setDeviceTokenHash(tokenHash);
        entity.setDeviceName(ConsoleClientDeviceSupport.resolveDeviceName(requestedDeviceName, userAgent));
        entity.setUserAgent(truncate(userAgent, MAX_USER_AGENT_LEN));
        entity.setLastIp(truncate(clientIp, MAX_IP_LEN));
        entity.setCreatedAt(now);
        entity.setLastUsedAt(now);
        entity.setExpiresAt(expiresAt);
        trustedDeviceMapper.insert(entity);

        ConsoleTrustedDeviceOverflowRevokeParam overflowParam = ConsoleTrustedDeviceOverflowRevokeParam.builder()
                .tenantId(accountEntity.getTenantId())
                .accountId(accountEntity.getId())
                .keepCount(effectiveMaxDevices())
                .now(now)
                .idleCutoff(idleCutoff)
                .build();
        trustedDeviceMapper.revokeOldestOverflow(overflowParam);
        long id = entity.getId() == null ? 0L : entity.getId();
        Duration ttl = Duration.ofDays(ttlDays);
        Instant expiresInstant = expiresAt.toInstant();
        IssuedDevice issuedDevice = new IssuedDevice(id, rawToken, ttl, expiresInstant);
        return Optional.of(issuedDevice);
    }

    @Transactional(readOnly = true)
    public ConsoleTrustedDeviceResponses.DeviceList listDevices(String username, String currentRawToken) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        boolean eligible = isRolesEligible(parseAuthorities(account.getAuthoritiesCsv()));
        OffsetDateTime now = utcNowOffset();
        OffsetDateTime idleCutoff = now.minusDays(effectiveIdleDays());
        String currentHash = EmptyValues.isBlank(currentRawToken) ? null : hashToken(currentRawToken);
        List<ConsoleTrustedDeviceResponses.DeviceSummary> items =
                trustedDeviceMapper
                        .listActiveByAccount(account.getTenantId(), account.getId(), now, idleCutoff)
                        .stream()
                        .map(row -> new ConsoleTrustedDeviceResponses.DeviceSummary(
                                row.getId(),
                                row.getDeviceName(),
                                row.getLastIp(),
                                row.getCreatedAt() == null
                                        ? null
                                        : row.getCreatedAt().toInstant(),
                                row.getLastUsedAt() == null
                                        ? null
                                        : row.getLastUsedAt().toInstant(),
                                row.getExpiresAt() == null
                                        ? null
                                        : row.getExpiresAt().toInstant(),
                                currentHash != null && currentHash.equals(row.getDeviceTokenHash())))
                        .toList();
        return new ConsoleTrustedDeviceResponses.DeviceList(
                eligible, effectiveMaxDevices(), effectiveTtlDays(), effectiveIdleDays(), items);
    }

    @Transactional
    public ConsoleTrustedDeviceResponses.RevokeResult revokeDevice(
            String username, long deviceId, String currentRawToken) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        ConsoleUserTrustedDeviceEntity existing = trustedDeviceMapper
                .findByIdAndAccount(deviceId, account.getTenantId(), account.getId())
                .orElseThrow(() -> BizException.of(ResultCode.NOT_FOUND, "error.auth.trusted_device_not_found"));
        String currentHash = EmptyValues.isBlank(currentRawToken) ? null : hashToken(currentRawToken);
        boolean isCurrent = currentHash != null && currentHash.equals(existing.getDeviceTokenHash());
        int revoked = trustedDeviceMapper.revokeOne(deviceId, account.getTenantId(), account.getId(), utcNowOffset());
        return new ConsoleTrustedDeviceResponses.RevokeResult(revoked, isCurrent);
    }

    @Transactional
    public ConsoleTrustedDeviceResponses.RevokeResult revokeAllDevices(String username) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        int revoked = trustedDeviceMapper.revokeAllByAccount(account.getTenantId(), account.getId(), utcNowOffset());
        return new ConsoleTrustedDeviceResponses.RevokeResult(revoked, true);
    }

    private Optional<ConsoleUserAccountEntity> resolveEnabledEntity(ConsoleUserAccount account) {
        return userAccountMapper
                .findByUsernameIgnoreCase(account.username())
                .filter(ConsoleUserAccountEntity::isEnabled)
                .filter(e -> account.tenantId().equals(e.getTenantId()));
    }

    private void requireFeatureEnabled() {
        if (!isFeatureEnabled()) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.auth.trusted_device_disabled");
        }
    }

    private ConsoleUserAccountEntity requireEnabledAccount(String username) {
        return userAccountMapper
                .findByUsernameIgnoreCase(username)
                .filter(ConsoleUserAccountEntity::isEnabled)
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials"));
    }

    private int effectiveTtlDays() {
        int raw = securityProperties.getAuthCapabilities().getTrustedDeviceTtlDays();
        return Math.max(1, Math.min(raw, 90));
    }

    private int effectiveIdleDays() {
        int raw = securityProperties.getAuthCapabilities().getTrustedDeviceIdleDays();
        int maxIdleDays = effectiveTtlDays();
        int bounded = Math.min(raw, maxIdleDays);
        return Math.max(1, bounded);
    }

    private int effectiveMaxDevices() {
        int raw = securityProperties.getAuthCapabilities().getTrustedDeviceMaxPerAccount();
        return Math.max(1, Math.min(raw, 50));
    }

    private OffsetDateTime utcNowOffset() {
        Instant now = BatchDateTimeSupport.utcNow();
        return now.atOffset(ZoneOffset.UTC);
    }

    private List<String> parseAuthorities(String authoritiesCsv) {
        if (EmptyValues.isBlank(authoritiesCsv)) {
            return List.of();
        }
        return List.of(authoritiesCsv.split(",")).stream()
                .map(String::trim)
                .filter(EmptyValues::isNotBlank)
                .toList();
    }

    static String hashToken(String rawToken) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(rawToken.trim().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String generateRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }
}
