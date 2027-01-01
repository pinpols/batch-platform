package io.github.pinpols.batch.console.domain.file.application.contract.response;

import java.time.LocalDate;

import lombok.Builder;

/** 文件到达组人工处置回执：包含处置后的到达状态、目标业务日与可追溯的工作流触发回执。 */
@Builder
public record ConsoleFileArrivalGroupActionResponse(
        String status,
        String action,
        String fileGroupCode,
        LocalDate bizDate,
        Integer affectedFileCount,
        String launchStatus,
        String triggerRequestId,
        Long workflowRunId,
        String reason) {}
