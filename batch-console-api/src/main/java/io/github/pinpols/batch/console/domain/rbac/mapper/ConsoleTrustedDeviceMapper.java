package io.github.pinpols.batch.console.domain.rbac.mapper;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.rbac.entity.ConsoleUserTrustedDeviceEntity;

/** 可信设备持久化访问，所有查询与写操作均按 (tenantId, accountId) 严格隔离。 */
public interface ConsoleTrustedDeviceMapper {

    /** 行锁账号记录，串行化同一账号的可信设备签发与配额裁剪。 */
    Long lockAccountForDeviceQuota(@Param("tenantId") String tenantId, @Param("accountId") long accountId);

    List<ConsoleUserTrustedDeviceEntity> listActiveByAccount(
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("now") OffsetDateTime now,
            @Param("idleCutoff") OffsetDateTime idleCutoff);

    Optional<ConsoleUserTrustedDeviceEntity> findByIdAndAccount(
            @Param("id") long id, @Param("tenantId") String tenantId, @Param("accountId") long accountId);

    Optional<ConsoleUserTrustedDeviceEntity> findActiveByTokenHash(
            @Param("tokenHash") String tokenHash,
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("now") OffsetDateTime now,
            @Param("idleCutoff") OffsetDateTime idleCutoff);

    int insert(ConsoleUserTrustedDeviceEntity entity);

    /** 原子刷新可信设备最近活跃时间，仅当设备仍未撤销、未过期且未超出空闲超时时生效。 */
    int touchLastUsed(
            @Param("id") long id,
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("lastIp") String lastIp,
            @Param("userAgent") String userAgent,
            @Param("now") OffsetDateTime now,
            @Param("idleCutoff") OffsetDateTime idleCutoff);

    int revokeOne(
            @Param("id") long id,
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("now") OffsetDateTime now);

    int revokeAllByAccount(
            @Param("tenantId") String tenantId, @Param("accountId") long accountId, @Param("now") OffsetDateTime now);

    /** 撤销超出配额上限的最旧活跃可信设备，确保单账号活跃设备数不超过 maxDevices。 */
    int revokeOldestOverflow(
            @Param("tenantId") String tenantId,
            @Param("accountId") long accountId,
            @Param("keepCount") int keepCount,
            @Param("now") OffsetDateTime now,
            @Param("idleCutoff") OffsetDateTime idleCutoff);
}
