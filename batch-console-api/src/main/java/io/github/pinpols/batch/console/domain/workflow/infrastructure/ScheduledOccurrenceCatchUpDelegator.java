package io.github.pinpols.batch.console.domain.workflow.infrastructure;

import io.github.pinpols.batch.common.dto.ScheduledOccurrenceCatchUpResponse;
import io.github.pinpols.batch.console.application.ops.ConsoleJobOperationsPort;
import io.github.pinpols.batch.console.shared.command.ConsoleScheduledOccurrenceCatchUpCommand;

/** 隔离 common 与 console 侧同名 {@code ScheduledOccurrenceCatchUpResponse}，避免业务类出现内联 FQN 或 {@code var}。 */
final class ScheduledOccurrenceCatchUpDelegator {

    private ScheduledOccurrenceCatchUpDelegator() {}

    record DelegatedCatchUp(String requestId, String status) {}

    static DelegatedCatchUp delegate(
            ConsoleJobOperationsPort operations, ConsoleScheduledOccurrenceCatchUpCommand command) {
        ScheduledOccurrenceCatchUpResponse response = operations.delegateScheduledOccurrenceCatchUp(command);
        return new DelegatedCatchUp(response.requestId(), response.status());
    }
}
