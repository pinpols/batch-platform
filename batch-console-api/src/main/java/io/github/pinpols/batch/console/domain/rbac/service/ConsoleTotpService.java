package io.github.pinpols.batch.console.domain.rbac.service;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.service.SecretPayloadProtector;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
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

/**
 * TOTP (RFC 6238) 身份验证器与一次性恢复码管理服务。
 *
 * <p>安全边界：种子经 {@link SecretPayloadProtector} 加密后落库；未通过首次动态码验证前 {@code enabled=false}；
 * 动态码按时间步防重放；恢复码仅展示一次、落库仅存摘要、消费原子核销；禁用后立即递增单会话版本撤销旧会话并清空可信设备。
 */
@Service
public class ConsoleTotpService {

    private static final int RECOVERY_CODE_COUNT = 10;
    private static final String DEFAULT_ISSUER = "OtterFlow";

    private final ConsoleTotpMapper totpMapper;
    private final ConsoleUserAccountMapper userAccountMapper;
    private final SecretPayloadProtector secretPayloadProtector;
    private final ConsolePasswordHasher passwordHasher;
    private final ConsoleSessionRegistry sessionRegistry;
    private final ConsoleSecurityProperties securityProperties;
    private final ObjectProvider<ConsoleTrustedDeviceMapper> trustedDeviceMapperProvider;

    @Autowired
    public ConsoleTotpService(
            ConsoleTotpMapper totpMapper,
            ConsoleUserAccountMapper userAccountMapper,
            SecretPayloadProtector secretPayloadProtector,
            ConsolePasswordHasher passwordHasher,
            ConsoleSessionRegistry sessionRegistry,
            ConsoleSecurityProperties securityProperties,
            ObjectProvider<ConsoleTrustedDeviceMapper> trustedDeviceMapperProvider) {
        this.totpMapper = totpMapper;
        this.userAccountMapper = userAccountMapper;
        this.secretPayloadProtector = secretPayloadProtector;
        this.passwordHasher = passwordHasher;
        this.sessionRegistry = sessionRegistry;
        this.securityProperties = securityProperties;
        this.trustedDeviceMapperProvider = trustedDeviceMapperProvider;
    }

    /** 兼容既有 6 参数单测构造器。 */
    public ConsoleTotpService(
            ConsoleTotpMapper totpMapper,
            ConsoleUserAccountMapper userAccountMapper,
            SecretPayloadProtector secretPayloadProtector,
            ConsolePasswordHasher passwordHasher,
            ConsoleSessionRegistry sessionRegistry,
            ConsoleSecurityProperties securityProperties) {
        this(
                totpMapper,
                userAccountMapper,
                secretPayloadProtector,
                passwordHasher,
                sessionRegistry,
                securityProperties,
                null);
    }

    public boolean isFeatureEnabled() {
        return securityProperties.getAuthCapabilities() != null
                && securityProperties.getAuthCapabilities().isTotpEnabled();
    }

    public boolean isEnabledForUsername(String username) {
        if (!isFeatureEnabled()) {
            return false;
        }
        return userAccountMapper
                .findByUsernameIgnoreCase(username)
                .filter(ConsoleUserAccountEntity::isEnabled)
                .flatMap(acc -> totpMapper.findByAccount(acc.getTenantId(), acc.getId()))
                .map(ConsoleUserTotpEntity::isEnabled)
                .orElse(false);
    }

    public ConsoleTotpResponses.Status status(String username) {
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        Optional<ConsoleUserTotpEntity> totp = totpMapper.findByAccount(account.getTenantId(), account.getId());
        boolean enabled = totp.map(ConsoleUserTotpEntity::isEnabled).orElse(false);
        int remaining = enabled ? totpMapper.countUnusedRecoveryCodes(account.getTenantId(), account.getId()) : 0;
        return new ConsoleTotpResponses.Status(
                enabled, totp.map(ConsoleUserTotpEntity::getEnrolledAt).orElse(null), remaining);
    }

    @Transactional
    public ConsoleTotpResponses.Setup beginEnrollment(String username) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        Optional<ConsoleUserTotpEntity> existing = totpMapper.findByAccount(account.getTenantId(), account.getId());
        if (existing.isPresent() && existing.get().isEnabled()) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.auth.totp_already_enabled");
        }
        String secret = TotpCodec.generateSecretBase32();
        String encrypted = secretPayloadProtector.protect(secret);
        int affected = totpMapper.upsertPendingSecret(account.getTenantId(), account.getId(), encrypted);
        if (affected != 1) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.auth.totp_already_enabled");
        }
        String otpauthUri = TotpCodec.buildOtpAuthUri(DEFAULT_ISSUER, account.getUsername(), secret);
        return new ConsoleTotpResponses.Setup(secret, otpauthUri, DEFAULT_ISSUER, account.getUsername());
    }

    @Transactional
    public ConsoleTotpResponses.RecoveryCodes confirmEnrollment(String username, String code) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        ConsoleUserTotpEntity pending = totpMapper
                .findByAccount(account.getTenantId(), account.getId())
                .orElseThrow(() -> BizException.of(ResultCode.STATE_CONFLICT, "error.auth.totp_not_initialized"));
        if (pending.isEnabled()) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.auth.totp_already_enabled");
        }
        String secret = secretPayloadProtector.reveal(pending.getSecretEncrypted());
        OptionalLong matchedStep =
                TotpCodec.verifyCode(secret, code, BatchDateTimeSupport.utcNow(), pending.getLastUsedStep());
        if (matchedStep.isEmpty()) { // empty-check: allow - OptionalLong 判空
            // 已认证用户的验证码校验失败返回 400 INVALID_ARGUMENT，与 401 会话失效严格区分
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.auth.totp_code_invalid");
        }
        int activated = totpMapper.activateTotp(
                account.getTenantId(), account.getId(), pending.getSecretEncrypted(), matchedStep.getAsLong());
        if (activated != 1) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.auth.totp_already_enabled");
        }
        List<String> recoveryCodes = replaceRecoveryCodes(account.getTenantId(), account.getId());
        return new ConsoleTotpResponses.RecoveryCodes(true, recoveryCodes);
    }

    @Transactional
    public ConsoleTotpResponses.RecoveryCodes regenerateRecoveryCodes(String username, String currentPassword) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        requireCurrentPassword(account, currentPassword);
        // 锁定绑定记录后再复核启用状态，避免并发重生成导致恢复码翻倍或与关闭 TOTP 交错残留
        ConsoleUserTotpEntity totp = totpMapper
                .findByAccountForUpdate(account.getTenantId(), account.getId())
                .filter(ConsoleUserTotpEntity::isEnabled)
                .orElseThrow(() -> BizException.of(ResultCode.STATE_CONFLICT, "error.auth.totp_not_enabled"));
        List<String> codes = replaceRecoveryCodes(totp.getTenantId(), totp.getAccountId());
        return new ConsoleTotpResponses.RecoveryCodes(true, codes);
    }

    @Transactional
    public ConsoleTotpResponses.DisableResult disable(String username, String currentPassword, String code) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        requireCurrentPassword(account, currentPassword);
        // 与 regenerateRecoveryCodes 共享同一行锁，确保关闭与恢复码替换严格互斥
        ConsoleUserTotpEntity totp = totpMapper
                .findByAccountForUpdate(account.getTenantId(), account.getId())
                .filter(ConsoleUserTotpEntity::isEnabled)
                .orElseThrow(() -> BizException.of(ResultCode.STATE_CONFLICT, "error.auth.totp_not_enabled"));
        verifyFactorWithEntity(account, totp, code, ResultCode.INVALID_ARGUMENT);
        totpMapper.deleteAllRecoveryCodes(account.getTenantId(), account.getId());
        totpMapper.deleteTotp(account.getTenantId(), account.getId());
        // 关闭 TOTP 时同步撤销该账号全部可信设备，避免后续重新绑定 TOTP 时旧浏览器静默豁免二次验证
        revokeTrustedDevicesIfAvailable(account.getTenantId(), account.getId());
        boolean sessionsRevoked = securityProperties.isSingleSessionEnabled();
        if (sessionsRevoked) {
            // 单会话模式开启时立即推进版本号，使既有会话（含当前令牌）即刻失效
            sessionRegistry.nextSessionVersion(account.getUsername(), account.getTenantId());
        }
        return new ConsoleTotpResponses.DisableResult(true, sessionsRevoked, sessionsRevoked);
    }

    /** 登录二步验证：优先校验 TOTP 动态码（带时间步防重放），其次尝试原子消费一次性恢复码。 */
    @Transactional
    public ConsoleAuthMethod verifyFactorForLogin(String username, String code) {
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        ConsoleUserTotpEntity totp = totpMapper
                .findByAccount(account.getTenantId(), account.getId())
                .filter(ConsoleUserTotpEntity::isEnabled)
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.totp_code_invalid"));
        return verifyFactorWithEntity(account, totp, code, ResultCode.UNAUTHORIZED);
    }

    private ConsoleAuthMethod verifyFactorWithEntity(
            ConsoleUserAccountEntity account, ConsoleUserTotpEntity totp, String code, ResultCode failureCode) {
        String secret = secretPayloadProtector.reveal(totp.getSecretEncrypted());
        OptionalLong matchedStep =
                TotpCodec.verifyCode(secret, code, BatchDateTimeSupport.utcNow(), totp.getLastUsedStep());
        if (matchedStep.isPresent()) {
            int updated =
                    totpMapper.updateLastUsedStep(account.getTenantId(), account.getId(), matchedStep.getAsLong());
            if (updated == 1) {
                return ConsoleAuthMethod.TOTP;
            }
            throw BizException.of(failureCode, "error.auth.totp_code_replayed");
        }
        String codeHash = TotpCodec.hashRecoveryCode(account.getTenantId(), account.getId(), code);
        int consumed = totpMapper.consumeRecoveryCode(account.getTenantId(), account.getId(), codeHash);
        if (consumed == 1) {
            return ConsoleAuthMethod.RECOVERY_CODE;
        }
        throw BizException.of(failureCode, "error.auth.totp_code_invalid");
    }

    private List<String> replaceRecoveryCodes(String tenantId, long accountId) {
        totpMapper.deleteAllRecoveryCodes(tenantId, accountId);
        List<String> plaintextCodes = TotpCodec.generateRecoveryCodes(RECOVERY_CODE_COUNT);
        for (String code : plaintextCodes) {
            String hash = TotpCodec.hashRecoveryCode(tenantId, accountId, code);
            totpMapper.insertRecoveryCode(tenantId, accountId, hash);
        }
        return plaintextCodes;
    }

    private void requireFeatureEnabled() {
        if (!isFeatureEnabled()) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.auth.totp_disabled");
        }
    }

    private ConsoleUserAccountEntity requireEnabledAccount(String username) {
        return userAccountMapper
                .findByUsernameIgnoreCase(username)
                .filter(ConsoleUserAccountEntity::isEnabled)
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials"));
    }

    private void revokeTrustedDevicesIfAvailable(String tenantId, long accountId) {
        ConsoleTrustedDeviceMapper mapper =
                trustedDeviceMapperProvider == null ? null : trustedDeviceMapperProvider.getIfAvailable();
        if (mapper != null) {
            mapper.revokeAllByAccount(
                    tenantId, accountId, BatchDateTimeSupport.utcNow().atOffset(ZoneOffset.UTC));
        }
    }

    private void requireCurrentPassword(ConsoleUserAccountEntity account, String currentPassword) {
        if (!passwordHasher.matches(currentPassword, account.getPasswordHash())) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.auth.invalid_credentials");
        }
    }
}
