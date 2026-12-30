package io.github.pinpols.batch.console.domain.ops.query;

import java.util.List;

import lombok.Builder;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.utils.EmptyValues;

/** Outbox 事件主表只读分页查询参数（严格租户隔离）。 */
@Builder
public record OutboxEventQuery(
        String tenantId,
        Long eventId,
        String publishStatus,
        List<String> publishStatuses,
        String eventType,
        String eventKey,
        String aggregateType,
        Long aggregateId,
        String traceId,
        String keyword,
        Boolean hasRetryRecord,
        PageRequest pageRequest,
        Long cursorId) {

    public OutboxEventQuery {
        if (EmptyValues.isBlank(tenantId)) {
            throw BizException.of(ResultCode.INVALID_ARGUMENT, ResultCode.INVALID_ARGUMENT.detailKey());
        }
    }
}
