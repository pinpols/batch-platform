package io.github.pinpols.batch.orchestrator.mapper;

import java.time.Instant;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.orchestrator.domain.entity.ReplayOperationPreviewTokenEntity;

/** 一次性重放操作预览凭证的持久化。 */
public interface ReplayOperationPreviewTokenMapper {

    String setTenantContext(@Param("tenantId") String tenantId);

    int insert(ReplayOperationPreviewTokenEntity token);

    ReplayOperationPreviewTokenEntity selectForUpdate(
            @Param("tenantId") String tenantId, @Param("tokenHash") String tokenHash);

    int consume(@Param("tenantId") String tenantId, @Param("tokenHash") String tokenHash, @Param("now") Instant now);

    int linkOperation(
            @Param("tenantId") String tenantId,
            @Param("tokenHash") String tokenHash,
            @Param("operationId") Long operationId);

    /** 按租户有界清理已过期未消费或已消费超过保留期的预览凭证；须在租户 RLS 事务内调用。 */
    int deleteExpired(
            @Param("tenantId") String tenantId,
            @Param("now") Instant now,
            @Param("consumedBefore") Instant consumedBefore,
            @Param("limit") int limit);
}
