package io.github.pinpols.batch.console.domain.governance.query;

import io.github.pinpols.batch.common.model.PageRequest;

public record DeadLetterTaskQuery(
        String tenantId,
        String sourceType,
        Long sourceId,
        String keyword,
        String replayStatus,
        String traceId,
        PageRequest pageRequest,
        Long cursorId) {

    public static DeadLetterTaskQuery ofTenant(String tenantId, PageRequest pageRequest) {
        return new DeadLetterTaskQuery(tenantId, null, null, null, null, null, pageRequest, null);
    }

    public static DeadLetterTaskQuery ofSourceType(String tenantId, String sourceType, PageRequest pageRequest) {
        return new DeadLetterTaskQuery(tenantId, sourceType, null, null, null, null, pageRequest, null);
    }

    public static DeadLetterTaskQuery ofSourceId(String tenantId, Long sourceId, PageRequest pageRequest) {
        return new DeadLetterTaskQuery(tenantId, null, sourceId, null, null, null, pageRequest, null);
    }

    public static DeadLetterTaskQuery ofKeyword(String tenantId, String keyword, PageRequest pageRequest) {
        return new DeadLetterTaskQuery(tenantId, null, null, keyword, null, null, pageRequest, null);
    }

    public static DeadLetterTaskQuery ofReplayStatus(String tenantId, String replayStatus, PageRequest pageRequest) {
        return new DeadLetterTaskQuery(tenantId, null, null, null, replayStatus, null, pageRequest, null);
    }

    public static DeadLetterTaskQuery ofTraceId(String tenantId, String traceId, PageRequest pageRequest) {
        return new DeadLetterTaskQuery(tenantId, null, null, null, null, traceId, pageRequest, null);
    }
}
