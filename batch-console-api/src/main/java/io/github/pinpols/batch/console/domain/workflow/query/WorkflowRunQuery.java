package io.github.pinpols.batch.console.domain.workflow.query;

import java.time.LocalDate;
import java.util.List;

import lombok.Builder;

import io.github.pinpols.batch.common.model.PageRequest;

@Builder
public record WorkflowRunQuery(
        String tenantId,
        Long workflowDefinitionId,
        String workflowCode,
        Long relatedJobInstanceId,
        String runStatus,
        List<String> runStatuses,
        LocalDate bizDate,
        String currentNodeCode,
        String traceId,
        String requestId,
        PageRequest pageRequest,
        Long cursorId) {

    public static WorkflowRunQuery ofDefinition(String tenantId, Long workflowDefinitionId) {
        return WorkflowRunQuery.builder()
                .tenantId(tenantId)
                .workflowDefinitionId(workflowDefinitionId)
                .build();
    }
}
