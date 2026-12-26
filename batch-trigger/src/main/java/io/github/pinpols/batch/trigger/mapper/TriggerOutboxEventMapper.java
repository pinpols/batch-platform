package io.github.pinpols.batch.trigger.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.common.enums.OutboxPublishStatus;
import io.github.pinpols.batch.common.persistence.entity.TriggerOutboxEventEntity;
import io.github.pinpols.batch.trigger.domain.param.TriggerOutboxEventClaimPendingBatchParam;
import io.github.pinpols.batch.trigger.domain.param.TriggerOutboxEventMarkFailedParam;

/**
 * ADR-010: {@code batch.trigger_outbox_event} 持久化接口。
 *
 * <p>调用方:
 *
 * <ul>
 *   <li>trigger 业务路径(同 trigger_request 事务):{@link #insert}
 *   <li>TriggerOutboxRelay 周期扫描:{@link #claimPendingBatch} → {@link #markPublishedBatch} / {@link
 *       #markFailed}
 * </ul>
 */
public interface TriggerOutboxEventMapper {

    /**
     * 与 trigger_request INSERT 同事务调用,落 NEW 状态行。返回受影响行数(unique 约束冲突时业务侧应拦截
     * IntegrityConstraintException 而非到这里)。
     */
    default int insert(TriggerOutboxEventEntity entity) {
        return insertWithDefaultStatus(entity, OutboxPublishStatus.NEW.code());
    }

    int insertWithDefaultStatus(
            @Param("entity") TriggerOutboxEventEntity entity, @Param("defaultStatus") String defaultStatus);

    /**
     * 原子选取并抢占一批到期候选事件:{@code publish_status IN ('NEW','FAILED') AND next_publish_at <= now()}；
     * 在单条 CTE UPDATE ... RETURNING 语句内完成锁定、推进到 PUBLISHING、写入 claimToken 并返回最新行快照，
     * 避免查询与领取分离导致旧候选绕过退避窗口或使用陈旧 publish_attempt。
     */
    List<TriggerOutboxEventEntity> claimPendingBatch(TriggerOutboxEventClaimPendingBatchParam parameters);

    /** 批量写入成功状态；状态和领取 token 均须匹配，旧投递者不能覆盖新领取。 */
    int markPublishedBatch(
            @Param("ids") List<Long> ids,
            @Param("status") String status,
            @Param("publishingStatus") String publishingStatus,
            @Param("claimToken") String claimToken);

    /**
     * 投递失败时递增次数、写入原因和退避时刻；状态与领取 token 均须匹配。
     */
    int markFailed(TriggerOutboxEventMarkFailedParam parameters);

    int resetStalePublishing(
            @Param("publishingStatus") String publishingStatus,
            @Param("failedStatus") String failedStatus,
            @Param("lastError") String lastError,
            @Param("timeoutSeconds") long timeoutSeconds);

    long countByStatuses(@Param("statuses") List<String> statuses);

    long countStalePublishing(
            @Param("publishingStatus") String publishingStatus, @Param("timeoutSeconds") long timeoutSeconds);

    /** 仅供测试 / 运维查询(按 tenant 列出)。 */
    List<TriggerOutboxEventEntity> selectByTenantAndRequest(
            @Param("tenantId") String tenantId, @Param("requestId") String requestId);
}
