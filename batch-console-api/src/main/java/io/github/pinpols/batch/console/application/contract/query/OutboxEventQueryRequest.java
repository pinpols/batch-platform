package io.github.pinpols.batch.console.application.contract.query;

import lombok.Data;
import lombok.EqualsAndHashCode;

import io.github.pinpols.batch.common.validation.ValidTenantId;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Outbox 事件主表（batch.outbox_event）只读查询请求，覆盖无重试记录事件与指定 ID 核对场景。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class OutboxEventQueryRequest extends PageQueryRequest {

    @ValidTenantId
    private String tenantId;

    @Positive(message = "eventId must be positive")
    private Long eventId;

    @Size(max = 32, message = "publishStatus too long (max 32)")
    private String publishStatus;

    @Size(max = 256, message = "publishStatuses too long (max 256)")
    private String publishStatuses;

    @Size(max = 64, message = "eventType too long (max 64)")
    private String eventType;

    @Size(max = 256, message = "eventKey too long (max 256)")
    private String eventKey;

    @Size(max = 64, message = "aggregateType too long (max 64)")
    private String aggregateType;

    @Positive(message = "aggregateId must be positive")
    private Long aggregateId;

    @Size(max = 128, message = "traceId too long (max 128)")
    private String traceId;

    @Size(max = 128, message = "keyword too long (max 128)")
    private String keyword;

    /** 是否存在重试日志记录：false 仅查无重试记录事件，true 仅查已有重试记录事件，null 不限制。 */
    private Boolean hasRetryRecord;
}
