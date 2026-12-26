package io.github.pinpols.batch.console.domain.rbac.service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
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
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleSessionCompletionService;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleUserAccount;
import io.github.pinpols.batch.console.domain.rbac.support.WebAuthnVerifier;
import io.github.pinpols.batch.console.domain.rbac.view.ConsoleUserAccountRow;
import io.github.pinpols.batch.console.shared.security.ConsoleAuthMethod;

/**
 * WebAuthn Passkey 注册、多凭证管理与无密码登录服务。
 *
 * <p>安全边界：使用稳定不透明 {@code userHandle}；严格校验一次性 challenge、RP ID、允许的 Origin、UP/UV 标志与公钥签名；
 * 支持同步凭证（{@code signCount == 0}），发现非零计数器回退记录风险告警；登录完成走 {@link ConsoleSessionCompletionService}
 * 生成 {@code STRONG} 等级会话。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConsolePasskeyService {

    private static final int CHALLENGE_BYTES = 32;
    private static final int USER_HANDLE_BYTES = 32;
    private static final long TIMEOUT_MS = 300_000L;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ConsolePasskeyMapper passkeyMapper;
    private final ConsoleUserAccountMapper userAccountMapper;
    private final ConsoleAuthChallengeStore challengeStore;
    private final ConsoleSessionCompletionService sessionCompletionService;
    private final ConsoleSecurityProperties securityProperties;

    public List<ConsolePasskeyResponses.Summary> listForUser(String username) {
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        return passkeyMapper.findByAccount(account.getTenantId(), account.getId()).stream()
                .map(this::toSummary)
                .toList();
    }

    public ConsolePasskeyResponses.RegisterOptions beginRegistration(String username) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        List<ConsoleUserPasskeyEntity> existing = passkeyMapper.findByAccount(account.getTenantId(), account.getId());
        String userHandle = EmptyValues.isEmpty(existing)
                ? randomBase64Url(USER_HANDLE_BYTES)
                : existing.get(0).getUserHandle();
        String challengeValue = randomBase64Url(CHALLENGE_BYTES);
        ConsoleAuthChallengeStore.StoredChallenge stored = challengeStore.create(
                ConsoleAuthChallengeStore.Purpose.PASSKEY_REGISTER,
                challengeValue,
                account.getUsername(),
                account.getTenantId(),
                account.getId(),
                userHandle);
        List<String> excludeIds =
                existing.stream().map(ConsoleUserPasskeyEntity::getCredentialId).toList();
        String displayName =
                EmptyValues.hasText(account.getDisplayName()) ? account.getDisplayName() : account.getUsername();
        return new ConsolePasskeyResponses.RegisterOptions(
                stored.challengeId(),
                challengeValue,
                resolveRpId(),
                resolveRpName(),
                userHandle,
                account.getUsername(),
                displayName,
                excludeIds,
                TIMEOUT_MS);
    }

    @Transactional
    public ConsolePasskeyResponses.Summary finishRegistration(
            String username, ConsolePasskeyRequests.RegisterVerify request) {
        requireFeatureEnabled();
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        ConsoleAuthChallengeStore.StoredChallenge challenge = challengeStore
                .consume(request.challengeId(), ConsoleAuthChallengeStore.Purpose.PASSKEY_REGISTER)
                .filter(c -> account.getUsername().equals(c.username())
                        && account.getTenantId().equals(c.tenantId()))
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_challenge_expired"));

        WebAuthnVerifier.VerificationContext ctx = new WebAuthnVerifier.VerificationContext(
                "webauthn.create", challenge.challengeValue(), resolveRpId(), resolveAllowedOrigins(), true);
        WebAuthnVerifier.ParsedAuthData authData =
                WebAuthnVerifier.verifyClientAndAuthData(request.clientDataJson(), request.authenticatorData(), ctx);
        String keyAlgorithm =
                WebAuthnVerifier.normalizeAndValidatePublicKey(request.publicKeySpki(), request.publicKeyAlgorithm());

        if (passkeyMapper.findByCredentialId(request.credentialId().trim()).isPresent()) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.auth.passkey_already_registered");
        }

        ConsoleUserPasskeyEntity entity = new ConsoleUserPasskeyEntity();
        entity.setTenantId(account.getTenantId());
        entity.setAccountId(account.getId());
        entity.setUserHandle(challenge.userHandle());
        entity.setCredentialId(request.credentialId().trim());
        entity.setPublicKeySpki(request.publicKeySpki().trim());
        entity.setKeyAlgorithm(keyAlgorithm);
        entity.setSignCount(authData.signCount());
        entity.setLabel(request.label().trim());
        entity.setTransports(joinTransports(request.transports()));
        entity.setBackupEligible(authData.backupEligible());
        entity.setBackupState(authData.backupState());
        passkeyMapper.insert(entity);
        entity.setCreatedAt(BatchDateTimeSupport.utcNow());
        return toSummary(entity);
    }

    public ConsolePasskeyResponses.LoginOptions beginLogin(String optionalUsername) {
        requireFeatureEnabled();
        String challengeValue = randomBase64Url(CHALLENGE_BYTES);
        List<String> allowCredentialIds = List.of();
        String normalizedUsername = EmptyValues.hasText(optionalUsername) ? optionalUsername.trim() : null;
        if (normalizedUsername != null) {
            allowCredentialIds = userAccountMapper
                    .findByUsernameIgnoreCase(normalizedUsername)
                    .filter(ConsoleUserAccountEntity::isEnabled)
                    .map(acc -> passkeyMapper.findByAccount(acc.getTenantId(), acc.getId()).stream()
                            .map(ConsoleUserPasskeyEntity::getCredentialId)
                            .toList())
                    .orElse(List.of());
        }
        ConsoleAuthChallengeStore.StoredChallenge stored = challengeStore.create(
                ConsoleAuthChallengeStore.Purpose.PASSKEY_LOGIN, challengeValue, normalizedUsername, null, null, null);
        return new ConsolePasskeyResponses.LoginOptions(
                stored.challengeId(), challengeValue, resolveRpId(), allowCredentialIds, TIMEOUT_MS);
    }

    @Transactional
    public ConsoleAuthTokenResponse finishLogin(ConsolePasskeyRequests.LoginVerify request) {
        requireFeatureEnabled();
        ConsoleAuthChallengeStore.StoredChallenge challenge = challengeStore
                .consume(request.challengeId(), ConsoleAuthChallengeStore.Purpose.PASSKEY_LOGIN)
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_challenge_expired"));

        ConsoleUserPasskeyEntity passkey = passkeyMapper
                .findByCredentialId(request.credentialId().trim())
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_invalid"));

        WebAuthnVerifier.VerificationContext ctx = new WebAuthnVerifier.VerificationContext(
                "webauthn.get", challenge.challengeValue(), resolveRpId(), resolveAllowedOrigins(), true);
        WebAuthnVerifier.ParsedAuthData authData = WebAuthnVerifier.verifyAssertion(
                request.clientDataJson(),
                request.authenticatorData(),
                request.signature(),
                passkey.getPublicKeySpki(),
                passkey.getKeyAlgorithm(),
                ctx);

        // 同步通行密钥可能保持 signCount=0；非零计数器出现回退时记录风险告警
        if (passkey.getSignCount() > 0 && authData.signCount() > 0 && authData.signCount() <= passkey.getSignCount()) {
            log.warn(
                    "Passkey signCount anomaly detected: tenant={} accountId={} passkeyId={} stored={} incoming={}",
                    passkey.getTenantId(),
                    passkey.getAccountId(),
                    passkey.getId(),
                    passkey.getSignCount(),
                    authData.signCount());
        }

        ConsoleUserAccountEntity accountEntity = resolveAccountById(passkey.getAccountId(), passkey.getTenantId());
        // 若发起登录时指定了用户名，必须核对断言凭证归属账号一致，防止共享浏览器静默登进其他账号
        if (EmptyValues.hasText(challenge.username())
                && !challenge.username().equalsIgnoreCase(accountEntity.getUsername())) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.passkey_invalid");
        }
        ConsolePasskeyUsageUpdateParam usageParam = ConsolePasskeyUsageUpdateParam.builder()
                .id(passkey.getId())
                .tenantId(passkey.getTenantId())
                .accountId(passkey.getAccountId())
                .signCount(authData.signCount())
                .backupState(authData.backupState())
                .build();
        passkeyMapper.updateUsage(usageParam);

        ConsoleUserAccount account = toDomainAccount(accountEntity);
        Set<String> authMethods = Set.of(ConsoleAuthMethod.PASSKEY.amr());
        Instant authenticatedAt = BatchDateTimeSupport.utcNow();
        return sessionCompletionService.completeAuthentication(account, authMethods, authenticatedAt);
    }

    @Transactional
    public void rename(String username, long passkeyId, String label) {
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        int updated = passkeyMapper.rename(passkeyId, account.getTenantId(), account.getId(), label.trim());
        if (updated == 0) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.auth.passkey_not_found");
        }
    }

    @Transactional
    public void delete(String username, long passkeyId) {
        ConsoleUserAccountEntity account = requireEnabledAccount(username);
        int deleted = passkeyMapper.deleteByIdAndAccount(passkeyId, account.getTenantId(), account.getId());
        if (deleted == 0) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.auth.passkey_not_found");
        }
    }

    private ConsoleUserAccountEntity resolveAccountById(long accountId, String tenantId) {
        ConsoleUserAccountRow row = userAccountMapper.selectById(accountId);
        if (row == null || !row.enabled() || !tenantId.equals(row.tenantId())) {
            throw BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials");
        }
        return userAccountMapper
                .findByUsernameIgnoreCase(row.username())
                .filter(ConsoleUserAccountEntity::isEnabled)
                .filter(acc -> tenantId.equals(acc.getTenantId()))
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials"));
    }

    private ConsoleUserAccount toDomainAccount(ConsoleUserAccountEntity entity) {
        Set<String> authorities = entity.getAuthoritiesCsv() == null
                ? Set.of()
                : Arrays.stream(entity.getAuthoritiesCsv().split(","))
                        .map(String::trim)
                        .filter(EmptyValues::isNotEmpty)
                        .map(v -> v.toUpperCase(Locale.ROOT))
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        return new ConsoleUserAccount(
                entity.getTenantId(),
                entity.getUsername(),
                entity.getDisplayName(),
                entity.getPasswordHash(),
                authorities,
                entity.isEnabled(),
                entity.isMustChangePassword());
    }

    private ConsolePasskeyResponses.Summary toSummary(ConsoleUserPasskeyEntity entity) {
        List<String> transports = EmptyValues.hasText(entity.getTransports())
                ? Arrays.stream(entity.getTransports().split(","))
                        .map(String::trim)
                        .filter(EmptyValues::isNotEmpty)
                        .toList()
                : List.of();
        return new ConsolePasskeyResponses.Summary(
                entity.getId() == null ? 0L : entity.getId(),
                entity.getLabel(),
                transports,
                entity.isBackupEligible(),
                entity.isBackupState(),
                entity.getCreatedAt(),
                entity.getLastUsedAt());
    }

    private String joinTransports(List<String> transports) {
        if (EmptyValues.isEmpty(transports)) {
            return null;
        }
        return transports.stream()
                .filter(EmptyValues::hasText)
                .map(String::trim)
                .distinct()
                .collect(Collectors.joining(","));
    }

    private void requireFeatureEnabled() {
        if (securityProperties.getAuthCapabilities() == null
                || !securityProperties.getAuthCapabilities().isPasskeyEnabled()) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.auth.passkey_disabled");
        }
    }

    private ConsoleUserAccountEntity requireEnabledAccount(String username) {
        return userAccountMapper
                .findByUsernameIgnoreCase(username)
                .filter(ConsoleUserAccountEntity::isEnabled)
                .orElseThrow(() -> BizException.of(ResultCode.UNAUTHORIZED, "error.auth.invalid_credentials"));
    }

    private String resolveRpId() {
        String configured = securityProperties.getAuthCapabilities().getPasskeyRpId();
        return EmptyValues.hasText(configured) ? configured.trim() : "localhost";
    }

    private String resolveRpName() {
        String configured = securityProperties.getAuthCapabilities().getPasskeyRpName();
        return EmptyValues.hasText(configured) ? configured.trim() : "OtterFlow";
    }

    private List<String> resolveAllowedOrigins() {
        List<String> configured = securityProperties.getAuthCapabilities().getPasskeyAllowedOrigins();
        return configured == null ? List.of() : configured;
    }

    private static String randomBase64Url(int bytes) {
        byte[] buf = new byte[bytes];
        RANDOM.nextBytes(buf);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
    }
}
