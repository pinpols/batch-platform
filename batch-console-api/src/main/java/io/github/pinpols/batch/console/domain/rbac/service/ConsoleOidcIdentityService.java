package io.github.pinpols.batch.console.domain.rbac.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.config.ConsoleOidcProperties;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleOidcIdentityBatchBindRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.request.ConsoleOidcIdentityRequest;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleOidcIdentityBatchBindItemResult;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleOidcIdentityBatchBindResultResponse;
import io.github.pinpols.batch.console.domain.rbac.application.contract.response.ConsoleOidcIdentityResponse;
import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserAccountEntity;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleOidcIdentityMapper;
import io.github.pinpols.batch.console.domain.rbac.mapper.ConsoleUserAccountMapper;
import io.github.pinpols.batch.console.domain.rbac.param.ConsoleOidcIdentityInsertParam;
import io.github.pinpols.batch.console.domain.rbac.view.ConsoleOidcIdentityView;

/** 管理 OIDC 主体到本地账号的显式映射；IdP claims 不参与角色授予。 */
@Service
@RequiredArgsConstructor
public class ConsoleOidcIdentityService {

    /**
     * console_external_identity.subject VARCHAR(255)（V222__console_oidc_external_identity.sql），
     * 与 ConsoleOidcIdentityRequest.subject 的 @Size(max = 255) 一致。
     */
    private static final int OIDC_SUBJECT_MAX_LENGTH = 255;

    private final ConsoleOidcIdentityMapper identityMapper;
    private final ConsoleUserAccountMapper userAccountMapper;
    private final ConsoleOidcProperties properties;

    public List<ConsoleOidcIdentityResponse> list(String tenantId) {
        requireConfiguredTenant(tenantId);
        return identityMapper.findByTenant(tenantId).stream()
                .map(this::toResponse)
                .toList();
    }

    /** 查询当前登录用户本人的企业 OIDC 身份绑定记录（只读，不含任何敏感凭据）。 */
    public List<ConsoleOidcIdentityResponse> listForUser(String username) {
        if (!properties.isEnabled() || EmptyValues.isBlank(username)) {
            return List.of();
        }
        return userAccountMapper
                .findByUsernameIgnoreCase(username)
                .filter(ConsoleUserAccountEntity::isEnabled)
                .flatMap(account -> identityMapper.findByAccountAndTenant(account.getId(), account.getTenantId()))
                .map(this::toResponse)
                .map(List::of)
                .orElseGet(List::of);
    }

    @Transactional
    public ConsoleOidcIdentityResponse bind(String tenantId, ConsoleOidcIdentityRequest request, String linkedBy) {
        requireConfiguredTenant(tenantId);
        if (request == null || EmptyValues.isBlank(linkedBy)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.console.oidc.identity_invalid");
        }
        String subject = request.subject();
        boolean oidcSubjectIsInvalid =
                EmptyValues.isBlank(subject) || subject.length() > OIDC_SUBJECT_MAX_LENGTH || !isAscii(subject);
        if (oidcSubjectIsInvalid) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.console.oidc.identity_invalid");
        }
        ConsoleUserAccountEntity account = userAccountMapper
                .findByUsernameIgnoreCase(request.username())
                .filter(user -> user.isEnabled() && tenantId.equals(user.getTenantId()))
                .orElseThrow(
                        () -> BizException.of(ResultCode.NOT_FOUND, "error.account.not_found", request.username()));
        try {
            ConsoleOidcIdentityInsertParam consoleOidcIdentityInsertParam = ConsoleOidcIdentityInsertParam.builder()
                    .tenantId(tenantId)
                    .accountId(account.getId())
                    .issuer(properties.getIssuerUri())
                    .subject(subject)
                    .linkedBy(linkedBy)
                    .build();
            identityMapper.insert(consoleOidcIdentityInsertParam);
        } catch (DuplicateKeyException exception) {
            throw BizException.of(ResultCode.CONFLICT, "error.console.oidc.identity_conflict");
        }
        return identityMapper
                .findByAccountAndTenant(account.getId(), tenantId)
                .map(this::toResponse)
                .orElseThrow(
                        () -> BizException.of(ResultCode.SYSTEM_ERROR, "error.console.oidc.identity_write_failed"));
    }

    /** 批量绑定本地账号与 OIDC subject；逐条校验并容错，相同绑定记为 SKIPPED，冲突或账号不存在记为 FAILED。 */
    public ConsoleOidcIdentityBatchBindResultResponse batchBind(
            String tenantId, ConsoleOidcIdentityBatchBindRequest request, String linkedBy) {
        requireConfiguredTenant(tenantId);
        if (request == null || EmptyValues.isEmpty(request.items()) || EmptyValues.isBlank(linkedBy)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, "error.console.oidc.identity_invalid");
        }
        List<ConsoleOidcIdentityBatchBindItemResult> results = new ArrayList<>();
        int succeeded = 0;
        int skipped = 0;
        int failed = 0;
        for (ConsoleOidcIdentityRequest item : request.items()) {
            ConsoleOidcIdentityBatchBindItemResult itemResult = bindBatchItem(tenantId, item, linkedBy);
            results.add(itemResult);
            if ("BOUND".equals(itemResult.status())) {
                succeeded += 1;
            } else if ("SKIPPED".equals(itemResult.status())) {
                skipped += 1;
            } else {
                failed += 1;
            }
        }
        return new ConsoleOidcIdentityBatchBindResultResponse(
                results.size(), succeeded, skipped, failed, List.copyOf(results));
    }

    private ConsoleOidcIdentityBatchBindItemResult bindBatchItem(
            String tenantId, ConsoleOidcIdentityRequest item, String linkedBy) {
        String username =
                item == null || item.username() == null ? "" : item.username().trim();
        String subject = item == null || item.subject() == null ? "" : item.subject();
        boolean invalid = EmptyValues.isBlank(username)
                || EmptyValues.isBlank(subject)
                || subject.length() > OIDC_SUBJECT_MAX_LENGTH
                || !isAscii(subject);
        if (invalid) {
            return new ConsoleOidcIdentityBatchBindItemResult(
                    username, subject, "FAILED", "error.console.oidc.identity_invalid");
        }
        ConsoleUserAccountEntity account = userAccountMapper
                .findByUsernameIgnoreCase(username)
                .filter(user -> user.isEnabled() && tenantId.equals(user.getTenantId()))
                .orElse(null);
        if (account == null) {
            return new ConsoleOidcIdentityBatchBindItemResult(username, subject, "FAILED", "error.account.not_found");
        }
        ConsoleOidcIdentityView existing =
                identityMapper.findByAccountAndTenant(account.getId(), tenantId).orElse(null);
        if (existing != null) {
            boolean sameBinding =
                    properties.getIssuerUri().equals(existing.getIssuer()) && subject.equals(existing.getSubject());
            if (sameBinding) {
                return new ConsoleOidcIdentityBatchBindItemResult(username, subject, "SKIPPED", "ALREADY_BOUND");
            }
            return new ConsoleOidcIdentityBatchBindItemResult(
                    username, subject, "FAILED", "error.console.oidc.identity_conflict");
        }
        try {
            ConsoleOidcIdentityInsertParam insertParam = ConsoleOidcIdentityInsertParam.builder()
                    .tenantId(tenantId)
                    .accountId(account.getId())
                    .issuer(properties.getIssuerUri())
                    .subject(subject)
                    .linkedBy(linkedBy)
                    .build();
            identityMapper.insert(insertParam);
            return new ConsoleOidcIdentityBatchBindItemResult(username, subject, "BOUND", "");
        } catch (DuplicateKeyException exception) {
            return new ConsoleOidcIdentityBatchBindItemResult(
                    username, subject, "FAILED", "error.console.oidc.identity_conflict");
        }
    }

    @Transactional
    public void unbind(String tenantId, long identityId) {
        requireConfiguredTenant(tenantId);
        if (identityMapper.deleteByIdAndTenant(identityId, tenantId) != 1) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.console.oidc.identity_not_found");
        }
    }

    private void requireConfiguredTenant(String tenantId) {
        boolean oidcTenantIsNotEnabled =
                !properties.isEnabled() || tenantId == null || !tenantId.equals(properties.getTenantId());
        if (oidcTenantIsNotEnabled) {
            throw BizException.of(ResultCode.NOT_FOUND, "error.console.oidc.provider_unavailable");
        }
    }

    private ConsoleOidcIdentityResponse toResponse(ConsoleOidcIdentityView entity) {
        return new ConsoleOidcIdentityResponse(
                entity.getId(),
                entity.getTenantId(),
                entity.getAccountId(),
                entity.getUsername(),
                entity.getIssuer(),
                entity.getSubject(),
                entity.getLinkedBy(),
                entity.getLinkedAt());
    }

    private static boolean isAscii(String value) {
        return value.chars().allMatch(character -> character <= 0x7f);
    }
}
