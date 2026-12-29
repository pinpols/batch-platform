package io.github.pinpols.batch.orchestrator.application.service.task;

import java.time.Instant;

/** JobInstance 超时或人工终止并结束其子项后，推进所属 Workflow DAG。 */
interface TimedOutWorkflowNodeProgression {

    void advanceTimedOutWorkflowNode(String tenantId, Long jobInstanceId, Instant finishedAt);

    default void advanceTerminatedWorkflowNode(
            String tenantId, Long jobInstanceId, String terminalStatus, Instant finishedAt) {
        advanceTimedOutWorkflowNode(tenantId, jobInstanceId, finishedAt);
    }
}
