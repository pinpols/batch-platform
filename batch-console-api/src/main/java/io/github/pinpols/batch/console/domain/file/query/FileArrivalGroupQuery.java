package io.github.pinpols.batch.console.domain.file.query;

import java.time.Instant;
import java.time.LocalDate;

import io.github.pinpols.batch.common.model.PageRequest;

public record FileArrivalGroupQuery(
        String tenantId,
        String fileGroupCode,
        LocalDate bizDate,
        String arrivalState,
        Instant fromTime,
        Instant toTime,
        PageRequest pageRequest) {

    private FileArrivalGroupQuery(
            String tenantId, String fileGroupCode, LocalDate bizDate, String arrivalState, PageRequest pageRequest) {
        this(tenantId, fileGroupCode, bizDate, arrivalState, null, null, pageRequest);
    }

    public static FileArrivalGroupQuery ofState(
            String tenantId, String fileGroupCode, String arrivalState, PageRequest pageRequest) {
        return new FileArrivalGroupQuery(tenantId, fileGroupCode, null, arrivalState, pageRequest);
    }

    public static FileArrivalGroupQuery ofState(
            String tenantId, String fileGroupCode, LocalDate bizDate, String arrivalState, PageRequest pageRequest) {
        return new FileArrivalGroupQuery(tenantId, fileGroupCode, bizDate, arrivalState, pageRequest);
    }
}
