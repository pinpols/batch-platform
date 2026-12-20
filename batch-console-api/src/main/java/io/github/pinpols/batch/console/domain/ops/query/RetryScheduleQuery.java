package io.github.pinpols.batch.console.domain.ops.query;

import io.github.pinpols.batch.common.model.PageRequest;

public record RetryScheduleQuery(
        String tenantId,
        String relatedType,
        Long relatedId,
        String retryPolicy,
        String retryStatus,
        PageRequest pageRequest,
        Long cursorId,
        boolean cursorMode) {

    public static RetryScheduleQuery ofTenant(String tenantId, PageRequest pageRequest) {
        return new RetryScheduleQuery(tenantId, null, null, null, null, pageRequest, null, false);
    }

    public static RetryScheduleQuery ofRelatedType(String tenantId, String relatedType, PageRequest pageRequest) {
        return new RetryScheduleQuery(tenantId, relatedType, null, null, null, pageRequest, null, false);
    }

    public static RetryScheduleQuery ofRelatedId(String tenantId, Long relatedId, PageRequest pageRequest) {
        return new RetryScheduleQuery(tenantId, null, relatedId, null, null, pageRequest, null, false);
    }

    public static RetryScheduleQuery ofRetryStatus(String tenantId, String retryStatus, PageRequest pageRequest) {
        return new RetryScheduleQuery(tenantId, null, null, null, retryStatus, pageRequest, null, false);
    }

    public static RetryScheduleQuery ofRetryPolicy(String tenantId, String retryPolicy, PageRequest pageRequest) {
        return new RetryScheduleQuery(tenantId, null, null, retryPolicy, null, pageRequest, null, false);
    }
}
