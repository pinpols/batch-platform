package io.github.pinpols.batch.console.domain.file.application.contract.response;

import java.time.Instant;
import java.time.LocalDate;

import lombok.Builder;

@Builder
public record ConsoleFileArrivalGroupResponse(
        String tenantId,
        LocalDate bizDate,
        String fileGroupCode,
        String waitFileGroupMode,
        String requiredFileSet,
        String arrivalTimeoutAction,
        String arrivalState,
        Boolean allowEmptyRun,
        Boolean allowSkipBizDate,
        Instant expectedArrivalTime,
        Instant latestTolerableTime,
        Long arrivedCount,
        Long triggeredCount,
        Long timeoutCount,
        Long waitingCount,
        Instant lastUpdatedAt) {}
