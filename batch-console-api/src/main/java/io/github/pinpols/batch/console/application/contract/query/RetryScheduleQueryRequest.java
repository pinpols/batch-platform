package io.github.pinpols.batch.console.application.contract.query;

import lombok.Data;
import lombok.EqualsAndHashCode;

import io.github.pinpols.batch.common.validation.ValidTenantId;

import jakarta.validation.constraints.Size;

@Data
@EqualsAndHashCode(callSuper = true)
public class RetryScheduleQueryRequest extends PageQueryRequest {

    @ValidTenantId
    private String tenantId;

    @Size(max = 32, message = "relatedType too long (max 32)")
    private String relatedType;

    /** 精确关联对象 ID（数字字符串，解析失败返回 400）。 */
    @Size(max = 32, message = "relatedId too long (max 32)")
    private String relatedId;

    @Size(max = 32, message = "retryPolicy too long (max 32)")
    private String retryPolicy;

    @Size(max = 32, message = "retryStatus too long (max 32)")
    private String retryStatus;
}
