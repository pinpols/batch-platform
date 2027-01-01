package io.github.pinpols.batch.orchestrator.application.service.governance;

import lombok.Builder;

/**
 * 到达组人工处置回执：返回处置后的到达状态、目标业务日、受影响文件数，以及（当触发工作流束时）可追溯的触发请求、运行 ID 与等待/拒绝原因。
 */
@Builder
public record ArrivalGroupActionReceipt(
        String status,
        String action,
        String fileGroupCode,
        String bizDate,
        int affectedFileCount,
        String launchStatus,
        String triggerRequestId,
        Long workflowRunId,
        String reason) {}
