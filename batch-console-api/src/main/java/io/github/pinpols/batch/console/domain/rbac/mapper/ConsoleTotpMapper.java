package io.github.pinpols.batch.console.domain.rbac.mapper;

import java.util.Optional;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserTotpEntity;

/** TOTP 绑定与一次性恢复码读写，租户一致性由复合外键与查询条件双重守护。 */
public interface ConsoleTotpMapper {

    Optional<ConsoleUserTotpEntity> findByAccount(
            @Param("tenantId") String tenantId, @Param("accountId") long accountId);

    /** 行锁查询账号 TOTP 绑定记录（FOR UPDATE），串行化恢复码重置与关闭 TOTP，防止并发残留。 */
    Optional<ConsoleUserTotpEntity> findByAccountForUpdate(
            @Param("tenantId") String tenantId, @Param("accountId") long accountId);

    int upsertPendingSecret(
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("secretEncrypted") String secretEncrypted);

    /** 条件激活待绑定 TOTP：仅当当前仍为未启用且密文版本匹配时生效，返回 1 表示激活成功。 */
    int activateTotp(
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("secretEncrypted") String secretEncrypted,
            @Param("lastUsedStep") long lastUsedStep);

    int updateLastUsedStep(
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("lastUsedStep") long lastUsedStep);

    int deleteTotp(@Param("tenantId") String tenantId, @Param("accountId") long accountId);

    int deleteAllRecoveryCodes(@Param("tenantId") String tenantId, @Param("accountId") long accountId);

    int insertRecoveryCode(
            @Param("tenantId") String tenantId, @Param("accountId") long accountId, @Param("codeHash") String codeHash);

    int countUnusedRecoveryCodes(@Param("tenantId") String tenantId, @Param("accountId") long accountId);

    /** 原子核销匹配的未使用恢复码，返回 1 表示核销成功，0 表示无效或已被消费。 */
    int consumeRecoveryCode(
            @Param("tenantId") String tenantId, @Param("accountId") long accountId, @Param("codeHash") String codeHash);
}
