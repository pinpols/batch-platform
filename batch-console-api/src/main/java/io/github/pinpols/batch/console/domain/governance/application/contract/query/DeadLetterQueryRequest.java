package io.github.pinpols.batch.console.domain.governance.application.contract.query;

import lombok.Data;
import lombok.EqualsAndHashCode;

import io.github.pinpols.batch.common.validation.ValidTenantId;
import io.github.pinpols.batch.console.application.contract.query.PageQueryRequest;

import jakarta.validation.constraints.Size;

@EqualsAndHashCode(callSuper = false)
@Data
public class DeadLetterQueryRequest extends PageQueryRequest {

    @ValidTenantId
    private String tenantId;

    @Size(max = 64, message = "sourceType too long (max 64)")
    private String sourceType;

    /** 精确来源对象 ID（数字字符串，解析失败返回 400）。 */
    @Size(max = 32, message = "sourceId too long (max 32)")
    private String sourceId;

    /** 原因、重放状态或链路 ID 的大小写不敏感子串搜索。 */
    @Size(max = 128, message = "keyword too long (max 128)")
    private String keyword;

    @Size(max = 32, message = "replayStatus too long (max 32)")
    private String replayStatus;

    @Size(max = 128, message = "traceId too long (max 128)")
    private String traceId;
}
