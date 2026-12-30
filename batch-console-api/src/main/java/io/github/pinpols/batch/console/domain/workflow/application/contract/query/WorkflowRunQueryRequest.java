package io.github.pinpols.batch.console.domain.workflow.application.contract.query;

import lombok.Data;
import lombok.EqualsAndHashCode;

import io.github.pinpols.batch.console.application.contract.query.PageQueryRequest;

import jakarta.validation.constraints.Size;

@EqualsAndHashCode(callSuper = false)
@Data
public class WorkflowRunQueryRequest extends PageQueryRequest {

    private String tenantId;
    private Long workflowDefinitionId;
    private String workflowCode;
    private Long relatedJobInstanceId;
    private String runStatus;

    @Size(max = 256, message = "runStatuses too long (max 256)")
    private String runStatuses;

    @Size(max = 16, message = "bizDate too long (max 16)")
    private String bizDate;

    private String currentNodeCode;
    private String traceId;
    private String requestId;
}
