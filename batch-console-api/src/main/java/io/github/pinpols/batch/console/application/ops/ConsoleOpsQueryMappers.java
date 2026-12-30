package io.github.pinpols.batch.console.application.ops;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.console.domain.audit.mapper.AuditLogMapper;
import io.github.pinpols.batch.console.domain.audit.mapper.ConsoleAiAuditLogMapper;
import io.github.pinpols.batch.console.domain.governance.mapper.DeadLetterTaskMapper;
import io.github.pinpols.batch.console.domain.job.mapper.BatchDayMapper;
import io.github.pinpols.batch.console.domain.job.mapper.BusinessCalendarMapper;
import io.github.pinpols.batch.console.domain.job.mapper.PendingCatchUpMapper;
import io.github.pinpols.batch.console.domain.notification.mapper.AlertEventMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.ApprovalCommandMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.ConsoleOutboxEventReadMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxDeliveryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxRetryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.RetryScheduleMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.WorkerRegistryMapper;

@Component
public class ConsoleOpsQueryMappers {

    public final AuditLogMapper auditLogMapper;
    public final AlertEventMapper alertEventMapper;
    public final ApprovalCommandMapper approvalCommandMapper;
    public final DeadLetterTaskMapper deadLetterTaskMapper;
    public final RetryScheduleMapper retryScheduleMapper;
    public final PendingCatchUpMapper pendingCatchUpMapper;
    public final WorkerRegistryMapper workerRegistryMapper;
    public final ConsoleAiAuditLogMapper consoleAiAuditLogMapper;
    public final OutboxRetryLogMapper outboxRetryLogMapper;
    public final OutboxDeliveryLogMapper outboxDeliveryLogMapper;
    public final BatchDayMapper batchDayMapper;
    public final BusinessCalendarMapper businessCalendarMapper;
    public final ConsoleOutboxEventReadMapper consoleOutboxEventReadMapper;

    public ConsoleOpsQueryMappers(
            AuditLogMapper auditLogMapper,
            AlertEventMapper alertEventMapper,
            ApprovalCommandMapper approvalCommandMapper,
            DeadLetterTaskMapper deadLetterTaskMapper,
            RetryScheduleMapper retryScheduleMapper,
            PendingCatchUpMapper pendingCatchUpMapper,
            WorkerRegistryMapper workerRegistryMapper,
            ConsoleAiAuditLogMapper consoleAiAuditLogMapper,
            OutboxRetryLogMapper outboxRetryLogMapper,
            OutboxDeliveryLogMapper outboxDeliveryLogMapper,
            BatchDayMapper batchDayMapper,
            BusinessCalendarMapper businessCalendarMapper) {
        this(
                auditLogMapper,
                alertEventMapper,
                approvalCommandMapper,
                deadLetterTaskMapper,
                retryScheduleMapper,
                pendingCatchUpMapper,
                workerRegistryMapper,
                consoleAiAuditLogMapper,
                outboxRetryLogMapper,
                outboxDeliveryLogMapper,
                batchDayMapper,
                businessCalendarMapper,
                null);
    }

    @Autowired
    public ConsoleOpsQueryMappers(
            AuditLogMapper auditLogMapper,
            AlertEventMapper alertEventMapper,
            ApprovalCommandMapper approvalCommandMapper,
            DeadLetterTaskMapper deadLetterTaskMapper,
            RetryScheduleMapper retryScheduleMapper,
            PendingCatchUpMapper pendingCatchUpMapper,
            WorkerRegistryMapper workerRegistryMapper,
            ConsoleAiAuditLogMapper consoleAiAuditLogMapper,
            OutboxRetryLogMapper outboxRetryLogMapper,
            OutboxDeliveryLogMapper outboxDeliveryLogMapper,
            BatchDayMapper batchDayMapper,
            BusinessCalendarMapper businessCalendarMapper,
            ConsoleOutboxEventReadMapper consoleOutboxEventReadMapper) {
        this.auditLogMapper = auditLogMapper;
        this.alertEventMapper = alertEventMapper;
        this.approvalCommandMapper = approvalCommandMapper;
        this.deadLetterTaskMapper = deadLetterTaskMapper;
        this.retryScheduleMapper = retryScheduleMapper;
        this.pendingCatchUpMapper = pendingCatchUpMapper;
        this.workerRegistryMapper = workerRegistryMapper;
        this.consoleAiAuditLogMapper = consoleAiAuditLogMapper;
        this.outboxRetryLogMapper = outboxRetryLogMapper;
        this.outboxDeliveryLogMapper = outboxDeliveryLogMapper;
        this.batchDayMapper = batchDayMapper;
        this.businessCalendarMapper = businessCalendarMapper;
        this.consoleOutboxEventReadMapper = consoleOutboxEventReadMapper;
    }
}
