package io.github.pinpols.batch.console.domain.rbac.mapper;

import java.util.List;
import java.util.Optional;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserPasskeyEntity;
import io.github.pinpols.batch.console.domain.rbac.param.ConsolePasskeyUsageUpdateParam;

/** WebAuthn Passkey 多凭证读写。 */
public interface ConsolePasskeyMapper {

    List<ConsoleUserPasskeyEntity> findByAccount(
            @Param("tenantId") String tenantId, @Param("accountId") long accountId);

    Optional<ConsoleUserPasskeyEntity> findByCredentialId(@Param("credentialId") String credentialId);

    int insert(ConsoleUserPasskeyEntity entity);

    int updateUsage(ConsolePasskeyUsageUpdateParam param);

    int rename(
            @Param("id") long id,
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("label") String label);

    int deleteByIdAndAccount(
            @Param("id") long id, @Param("tenantId") String tenantId, @Param("accountId") long accountId);
}
