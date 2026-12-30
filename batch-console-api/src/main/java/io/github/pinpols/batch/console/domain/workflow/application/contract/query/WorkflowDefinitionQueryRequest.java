package io.github.pinpols.batch.console.domain.workflow.application.contract.query;

import lombok.Data;
import lombok.EqualsAndHashCode;

import io.github.pinpols.batch.console.application.contract.query.PageQueryRequest;

import jakarta.validation.constraints.Size;

@EqualsAndHashCode(callSuper = false)
@Data
public class WorkflowDefinitionQueryRequest extends PageQueryRequest {

    private String tenantId;
    private String workflowCode;

    @Size(max = 64, message = "exactWorkflowCode too long (max 64)")
    private String exactWorkflowCode;

    private String workflowName;
    private String workflowType;
    private String relatedJobCode;
    private Boolean singleJobWorkflow;
    private Boolean excludeSystemShell;
    private Integer version;
    private Boolean enabled = true;
}
