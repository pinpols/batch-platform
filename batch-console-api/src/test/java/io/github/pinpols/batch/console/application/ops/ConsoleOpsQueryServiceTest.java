package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.common.persistence.entity.AlertEventEntity;
import io.github.pinpols.batch.console.application.contract.query.ApprovalCommandQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.AuditLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxDeliveryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxEventQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxRetryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.RetryScheduleQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.WorkerRegistryQueryRequest;
import io.github.pinpols.batch.console.domain.audit.mapper.AuditLogMapper;
import io.github.pinpols.batch.console.domain.audit.view.FileAuditLogRow;
import io.github.pinpols.batch.console.domain.governance.application.contract.query.DeadLetterQueryRequest;
import io.github.pinpols.batch.console.domain.governance.mapper.DeadLetterTaskMapper;
import io.github.pinpols.batch.console.domain.governance.query.DeadLetterTaskQuery;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayWindowQueryRequest;
import io.github.pinpols.batch.console.domain.job.mapper.BatchDayMapper;
import io.github.pinpols.batch.console.domain.job.view.BatchDayScheduledOccurrenceView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayView;
import io.github.pinpols.batch.console.domain.notification.application.contract.query.AlertEventQueryRequest;
import io.github.pinpols.batch.console.domain.notification.mapper.AlertEventMapper;
import io.github.pinpols.batch.console.domain.notification.query.AlertEventQuery;
import io.github.pinpols.batch.console.domain.ops.entity.ApprovalCommandEntity;
import io.github.pinpols.batch.console.domain.ops.mapper.ApprovalCommandMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.ConsoleOutboxEventReadMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxDeliveryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxRetryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.RetryScheduleMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.WorkerRegistryMapper;
import io.github.pinpols.batch.console.domain.ops.query.OutboxDeliveryLogCountQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxDeliveryLogQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxEventQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxRetryLogQuery;
import io.github.pinpols.batch.console.domain.ops.query.RetryScheduleQuery;
import io.github.pinpols.batch.console.domain.ops.view.OutboxDeliveryLogRow;
import io.github.pinpols.batch.console.domain.ops.view.OutboxEventRow;
import io.github.pinpols.batch.console.domain.ops.view.OutboxRetryLogRow;
import io.github.pinpols.batch.console.domain.ops.view.WorkerRegistryView;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;

@ExtendWith(MockitoExtension.class)
@DisplayName("控制台运维查询服务")
class ConsoleOpsQueryServiceTest {

    @Mock
    private AuditLogMapper auditLogMapper;

    @Mock
    private WorkerRegistryMapper workerRegistryMapper;

    @Mock
    private BatchDayMapper batchDayMapper;

    @Mock
    private AlertEventMapper alertEventMapper;

    @Mock
    private ApprovalCommandMapper approvalCommandMapper;

    @Mock
    private DeadLetterTaskMapper deadLetterTaskMapper;

    @Mock
    private RetryScheduleMapper retryScheduleMapper;

    @Mock
    private ConsoleOutboxEventReadMapper consoleOutboxEventReadMapper;

    @Mock
    private OutboxRetryLogMapper outboxRetryLogMapper;

    @Mock
    private OutboxDeliveryLogMapper outboxDeliveryLogMapper;

    @Mock
    private LocalizedErrorRenderer localizedErrorRenderer;

    @Mock
    private BatchTimezoneProvider timezoneProvider;

    @Test
    @DisplayName("查询 Worker 列表时返回已持久化的执行器能力")
    void shouldIncludeWorkerTaskCapabilities_whenLoadingWorkerList() {
        WorkerRegistryView worker = new WorkerRegistryView();
        worker.setId(1L);
        worker.setTenantId("tenant-a");
        worker.setWorkerCode("atomic-1");
        worker.setWorkerGroup("atomic");
        worker.setStatus("ONLINE");
        worker.setCapabilityTagsJson("[\"atomic\"]");
        worker.setResourceTag("disk");
        worker.setTaskCapabilitiesJson("[{\"taskType\":\"file_sha256\",\"resourceKinds\":[\"DISK\"],"
                + "\"idempotent\":true,\"cancellable\":false,"
                + "\"recommendedTimeoutMillis\":300000}]");
        when(workerRegistryMapper.selectByQuery(any())).thenReturn(List.of(worker));
        when(workerRegistryMapper.countByQuery(any())).thenReturn(1L);
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                null, null, null, null, null, null, workerRegistryMapper, null, null, null, null, null);
        TenantIdResolver tenantResolver = requestTenantId -> requestTenantId;
        ConsoleOpsQueryService service =
                new ConsoleOpsQueryService(tenantResolver, mappers, localizedErrorRenderer, timezoneProvider);
        WorkerRegistryQueryRequest request = new WorkerRegistryQueryRequest();
        request.setTenantId("tenant-a");

        var response = service.workers(request).items().getFirst();

        assertThat(response.capabilityTags()).isEqualTo("[\"atomic\"]");
        assertThat(response.resourceTag()).isEqualTo("disk");
        assertThat(response.taskCapabilities()).singleElement().satisfies(capability -> {
            assertThat(capability.taskType()).isEqualTo("file_sha256");
            assertThat(capability.resourceKinds()).containsExactly("DISK");
            assertThat(capability.recommendedTimeoutMillis()).isEqualTo(300_000L);
        });
    }

    @Test
    @DisplayName("告警详情和审批载荷只在查询响应中递归脱敏")
    void shouldMaskDynamicJsonInReadResponses() {
        AlertEventEntity alert = new AlertEventEntity();
        alert.setId(2L);
        alert.setTenantId("tenant-a");
        alert.setDetailJson("{\"reason\":\"failed\",\"auth\":{\"clientSecret\":\"raw\"}}");
        ApprovalCommandEntity approval = new ApprovalCommandEntity();
        approval.setId(3L);
        approval.setTenantId("tenant-a");
        approval.setPayloadJson("{\"action\":\"retry\",\"apiToken\":\"raw\"}");
        when(alertEventMapper.selectByQuery(any())).thenReturn(List.of(alert));
        when(alertEventMapper.countByQuery(any())).thenReturn(1L);
        when(approvalCommandMapper.selectByQuery(any())).thenReturn(List.of(approval));
        when(approvalCommandMapper.countByQuery(any())).thenReturn(1L);
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                null,
                alertEventMapper,
                approvalCommandMapper,
                null,
                null,
                null,
                workerRegistryMapper,
                null,
                null,
                null,
                null,
                null);
        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                requestTenantId -> requestTenantId, mappers, localizedErrorRenderer, timezoneProvider);
        AlertEventQueryRequest alertRequest = new AlertEventQueryRequest();
        alertRequest.setTenantId("tenant-a");
        ApprovalCommandQueryRequest approvalRequest = new ApprovalCommandQueryRequest();
        approvalRequest.setTenantId("tenant-a");

        var alertResponse = service.alertEvents(alertRequest).items().getFirst();
        var approvalResponse = service.approvals(approvalRequest).items().getFirst();

        // 告警详情保持可解析的 JSON（客户端据此生成运行跳转），只脱敏不做 HTML 转义
        assertThat(alertResponse.detailJson())
                .contains("\"reason\":\"failed\"")
                .contains("\"clientSecret\":\"****\"")
                .doesNotContain("&quot;")
                .doesNotContain("raw");
        assertThat(approvalResponse.payloadJson())
                .contains("\"action\":\"retry\"")
                .contains("\"apiToken\":\"****\"")
                .doesNotContain("raw");
    }

    @Test
    @DisplayName("审计日志查询和导出遮蔽证据引用与自由文本凭据")
    void shouldMaskAuditLogEvidenceInReadResponses() {
        FileAuditLogRow row = new FileAuditLogRow(
                4L,
                "tenant-a",
                1L,
                "FILE_DOWNLOAD",
                "SUCCESS",
                "USER",
                "operator-a",
                "trace-a",
                "https://user:pass@example.test/evidence",
                "{\"password\":\"raw-pass\",\"path\":\"/tmp/a\"}",
                Instant.parse("2026-11-14T00:00:00Z"));
        when(auditLogMapper.selectByQuery(any())).thenReturn(List.of(row));
        when(auditLogMapper.countByQuery(any())).thenReturn(1L);
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                auditLogMapper, null, null, null, null, null, workerRegistryMapper, null, null, null, null, null);
        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                requestTenantId -> requestTenantId, mappers, localizedErrorRenderer, timezoneProvider);
        AuditLogQueryRequest request = new AuditLogQueryRequest();
        request.setTenantId("tenant-a");

        var response = service.auditLogs(request).items().getFirst();

        assertThat(response.evidenceRef())
                .isEqualTo("https://****@example.test/evidence")
                .doesNotContain("user:pass");
        assertThat(response.detailSummary())
                .contains("\"password\":\"****\"")
                .contains("\"path\":\"/tmp/a\"")
                .doesNotContain("raw-pass");
    }

    @Test
    @DisplayName("批次日窗口响应包括 occurrence 拒绝原因和请求关联")
    void shouldExposeScheduledOccurrencesInBatchDayWindow() {
        LocalDate bizDate = LocalDate.of(2026, 10, 15);
        BatchDayView row = new BatchDayView(bizDate, "SETTLED", null, null, null, null, 0, 0, 0L, 0L, 0L, 0L, true);
        when(batchDayMapper.selectWindow("tenant-a", "CALENDAR", bizDate)).thenReturn(row);
        when(batchDayMapper.selectJobSummaries("tenant-a", "CALENDAR", bizDate)).thenReturn(List.of());
        BatchDayScheduledOccurrenceView occurrenceRow = new BatchDayScheduledOccurrenceView(
                42L,
                "daily-settlement",
                null,
                3,
                Instant.parse("2026-10-15T02:00:00Z"),
                bizDate,
                "CLOSED_DAY_REJECTED",
                null,
                "explicit CATCH_UP or RERUN request required");
        when(batchDayMapper.selectScheduledOccurrences("tenant-a", "CALENDAR", bizDate))
                .thenReturn(List.of(occurrenceRow));
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                null, null, null, null, null, null, workerRegistryMapper, null, null, null, batchDayMapper, null);
        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                requestTenantId -> requestTenantId, mappers, localizedErrorRenderer, timezoneProvider);
        BatchDayWindowQueryRequest request = new BatchDayWindowQueryRequest();
        request.setTenantId("tenant-a");
        request.setCalendarCode("CALENDAR");

        var response = service.batchDayWindow("2026-10-15", request);
        assertThat(response.frozen()).isTrue();
        var occurrence = response.scheduledOccurrences().getFirst();

        assertThat(occurrence.workflowDefinitionId()).isEqualTo(42L);
        assertThat(occurrence.workflowCode()).isEqualTo("daily-settlement");
        assertThat(occurrence.occurrenceStatus()).isEqualTo("CLOSED_DAY_REJECTED");
        assertThat(occurrence.requestId()).isNull();
        assertThat(occurrence.lastRejectionReason()).isEqualTo("explicit CATCH_UP or RERUN request required");
    }

    @Test
    @DisplayName("死信查询将来源 ID、关键词与状态等过滤条件原样下推 Mapper")
    void shouldPushDeadLetterFiltersToMapper() {
        when(deadLetterTaskMapper.selectByQuery(any())).thenReturn(List.of());
        when(deadLetterTaskMapper.countByQuery(any())).thenReturn(0L);
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                null, null, null, deadLetterTaskMapper, null, null, null, null, null, null, null, null);
        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                requestTenantId -> requestTenantId, mappers, localizedErrorRenderer, timezoneProvider);

        DeadLetterQueryRequest request = new DeadLetterQueryRequest();
        request.setTenantId("tenant-a");
        request.setSourceType("JOB_PARTITION");
        request.setSourceId("501");
        request.setKeyword("Unique-ABC");
        request.setReplayStatus("NEW");
        request.setTraceId("trace-1");
        service.deadLetters(request);

        ArgumentCaptor<DeadLetterTaskQuery> captor = ArgumentCaptor.forClass(DeadLetterTaskQuery.class);
        verify(deadLetterTaskMapper).selectByQuery(captor.capture());
        DeadLetterTaskQuery query = captor.getValue();
        assertThat(query.sourceId()).isEqualTo(501L);
        assertThat(query.keyword()).isEqualTo("Unique-ABC");
        assertThat(query.sourceType()).isEqualTo("JOB_PARTITION");
        assertThat(query.replayStatus()).isEqualTo("NEW");
        assertThat(query.traceId()).isEqualTo("trace-1");
    }

    @Test
    @DisplayName("重试查询将关联 ID 与类型、状态过滤条件下推 Mapper")
    void shouldPushRetryFiltersToMapper() {
        when(retryScheduleMapper.selectByQuery(any())).thenReturn(List.of());
        when(retryScheduleMapper.countByQuery(any())).thenReturn(0L);
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                null, null, null, null, retryScheduleMapper, null, null, null, null, null, null, null);
        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                requestTenantId -> requestTenantId, mappers, localizedErrorRenderer, timezoneProvider);

        RetryScheduleQueryRequest request = new RetryScheduleQueryRequest();
        request.setTenantId("tenant-a");
        request.setRelatedType("JOB_PARTITION");
        request.setRelatedId("701");
        request.setRetryPolicy("FIXED");
        request.setRetryStatus("WAITING");
        service.retries(request);

        ArgumentCaptor<RetryScheduleQuery> captor = ArgumentCaptor.forClass(RetryScheduleQuery.class);
        verify(retryScheduleMapper).selectByQuery(captor.capture());
        RetryScheduleQuery query = captor.getValue();
        assertThat(query.relatedId()).isEqualTo(701L);
        assertThat(query.relatedType()).isEqualTo("JOB_PARTITION");
        assertThat(query.retryPolicy()).isEqualTo("FIXED");
        assertThat(query.retryStatus()).isEqualTo("WAITING");
    }

    @Test
    @DisplayName("告警查询结束日按业务时区当日末微秒解析，包含全天记录")
    void shouldUseInclusiveEndOfDay_whenQueryingAlertEvents() {
        when(timezoneProvider.defaultZone()).thenReturn(ZoneId.of("Asia/Shanghai"));
        when(alertEventMapper.selectByQuery(any())).thenReturn(List.of());
        when(alertEventMapper.countByQuery(any())).thenReturn(0L);
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                null, alertEventMapper, null, null, null, null, null, null, null, null, null, null);
        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                requestTenantId -> requestTenantId, mappers, localizedErrorRenderer, timezoneProvider);

        AlertEventQueryRequest request = new AlertEventQueryRequest();
        request.setTenantId("tenant-a");
        request.setStartDate("2026-12-20");
        request.setEndDate("2026-12-20");
        service.alertEvents(request);

        ArgumentCaptor<AlertEventQuery> captor = ArgumentCaptor.forClass(AlertEventQuery.class);
        verify(alertEventMapper).selectByQuery(captor.capture());
        AlertEventQuery query = captor.getValue();
        assertThat(query.fromTime()).isEqualTo(Instant.parse("2026-12-19T16:00:00Z"));
        assertThat(query.toTime()).isEqualTo(Instant.parse("2026-12-20T15:59:59.999999Z"));
    }

    @Test
    @DisplayName("Outbox 事件主表查询支持多状态优先级、无重试记录筛选与可重投标记计算")
    void shouldQueryOutboxEventsWithMultiStatusNoRetryRecordAndRepublishableFlag() {
        Instant now = Instant.parse("2026-12-30T08:00:00Z");
        OutboxEventRow noRetryFailed = new OutboxEventRow(
                101L,
                "tenant-a",
                "JOB_INSTANCE",
                9001L,
                "TASK_DISPATCH",
                "key-101",
                "FAILED",
                2,
                now,
                "trace-101",
                5,
                0,
                null,
                now,
                now);
        OutboxEventRow published = new OutboxEventRow(
                102L,
                "tenant-a",
                "JOB_INSTANCE",
                9002L,
                "TASK_DISPATCH",
                "key-102",
                "PUBLISHED",
                1,
                null,
                "trace-102",
                5,
                1,
                "SUCCESS",
                now,
                now);
        when(consoleOutboxEventReadMapper.selectByQuery(any())).thenReturn(List.of(noRetryFailed, published));
        when(consoleOutboxEventReadMapper.countByQuery(any())).thenReturn(2L);
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                null, null, null, null, null, null, null, null, null, null, null, null, consoleOutboxEventReadMapper);
        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                requestTenantId -> requestTenantId, mappers, localizedErrorRenderer, timezoneProvider);

        OutboxEventQueryRequest request = new OutboxEventQueryRequest();
        request.setTenantId("tenant-a");
        request.setEventId(101L);
        request.setPublishStatus("NEW");
        request.setPublishStatuses("failed, give_up, FAILED");
        request.setKeyword("  key-101  ");
        request.setHasRetryRecord(false);

        var page = service.outboxEvents(request);

        ArgumentCaptor<OutboxEventQuery> captor = ArgumentCaptor.forClass(OutboxEventQuery.class);
        verify(consoleOutboxEventReadMapper).selectByQuery(captor.capture());
        OutboxEventQuery query = captor.getValue();
        assertThat(query.tenantId()).isEqualTo("tenant-a");
        assertThat(query.eventId()).isEqualTo(101L);
        assertThat(query.publishStatus()).isNull();
        assertThat(query.publishStatuses()).containsExactly("FAILED", "GIVE_UP");
        assertThat(query.keyword()).isEqualTo("key-101");
        assertThat(query.hasRetryRecord()).isFalse();
        assertThat(page.total()).isEqualTo(2L);
        assertThat(page.items().get(0).republishable()).isTrue();
        assertThat(page.items().get(0).retryRecordCount()).isZero();
        assertThat(page.items().get(0).latestRetryStatus()).isNull();
        assertThat(page.items().get(1).republishable()).isFalse();
    }

    @Test
    @DisplayName("Outbox 重试与投递查询支持多状态、CSV 兼容、事件 ID 与关键字下推")
    void shouldPushMultiStatusEventIdAndKeywordToOutboxRetryAndDeliveryMappers() {
        Instant now = Instant.parse("2026-12-30T08:00:00Z");
        OutboxRetryLogRow retryRow = new OutboxRetryLogRow(
                11L, 501L, "tenant-a", "TASK_DISPATCH", "ev-501", "trace-501", "EXHAUSTED", 5, null, null, now, now);
        OutboxDeliveryLogRow deliveryRow = new OutboxDeliveryLogRow(
                21L,
                501L,
                "tenant-a",
                "TASK_DISPATCH",
                "ev-501",
                "trace-501",
                "GIVE_UP",
                "batch.tasks",
                3,
                null,
                null,
                "broker down",
                now,
                now);
        when(outboxRetryLogMapper.selectByQuery(any())).thenReturn(List.of(retryRow));
        when(outboxRetryLogMapper.countByQuery(any())).thenReturn(1L);
        when(outboxDeliveryLogMapper.selectByQuery(any())).thenReturn(List.of(deliveryRow));
        when(outboxDeliveryLogMapper.countByQuery(any())).thenReturn(1L);
        when(localizedErrorRenderer.render(null, null, "broker down")).thenReturn("broker down");
        ConsoleOpsQueryMappers mappers = new ConsoleOpsQueryMappers(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                outboxRetryLogMapper,
                outboxDeliveryLogMapper,
                null,
                null,
                consoleOutboxEventReadMapper);
        ConsoleOpsQueryService service = new ConsoleOpsQueryService(
                requestTenantId -> requestTenantId, mappers, localizedErrorRenderer, timezoneProvider);

        OutboxRetryLogQueryRequest retryRequest = new OutboxRetryLogQueryRequest();
        retryRequest.setTenantId("tenant-a");
        retryRequest.setOutboxEventId(501L);
        retryRequest.setRetryStatus("failed,exhausted");
        retryRequest.setTraceId("  trace-501 ");
        retryRequest.setKeyword("  ev-501 ");
        var retryPage = service.outboxRetries(retryRequest);

        ArgumentCaptor<OutboxRetryLogQuery> retryCaptor = ArgumentCaptor.forClass(OutboxRetryLogQuery.class);
        verify(outboxRetryLogMapper).selectByQuery(retryCaptor.capture());
        assertThat(retryCaptor.getValue().outboxEventId()).isEqualTo(501L);
        assertThat(retryCaptor.getValue().retryStatus()).isNull();
        assertThat(retryCaptor.getValue().retryStatuses()).containsExactly("FAILED", "EXHAUSTED");
        assertThat(retryCaptor.getValue().traceId()).isEqualTo("trace-501");
        assertThat(retryCaptor.getValue().keyword()).isEqualTo("ev-501");
        assertThat(retryPage.items().getFirst().traceId()).isEqualTo("trace-501");

        OutboxDeliveryLogQueryRequest deliveryRequest = new OutboxDeliveryLogQueryRequest();
        deliveryRequest.setTenantId("tenant-a");
        deliveryRequest.setOutboxEventId(501L);
        deliveryRequest.setDeliveryStatus("PUBLISHED");
        deliveryRequest.setDeliveryStatuses("failed, give_up");
        deliveryRequest.setKeyword(" batch.tasks ");
        var deliveryPage = service.outboxDeliveries(deliveryRequest);

        ArgumentCaptor<OutboxDeliveryLogQuery> deliveryCaptor = ArgumentCaptor.forClass(OutboxDeliveryLogQuery.class);
        ArgumentCaptor<OutboxDeliveryLogCountQuery> deliveryCountCaptor =
                ArgumentCaptor.forClass(OutboxDeliveryLogCountQuery.class);
        verify(outboxDeliveryLogMapper).selectByQuery(deliveryCaptor.capture());
        verify(outboxDeliveryLogMapper).countByQuery(deliveryCountCaptor.capture());
        assertThat(deliveryCaptor.getValue().outboxEventId()).isEqualTo(501L);
        assertThat(deliveryCaptor.getValue().deliveryStatus()).isNull();
        assertThat(deliveryCaptor.getValue().deliveryStatuses()).containsExactly("FAILED", "GIVE_UP");
        assertThat(deliveryCaptor.getValue().keyword()).isEqualTo("batch.tasks");
        assertThat(deliveryCountCaptor.getValue().outboxEventId()).isEqualTo(501L);
        assertThat(deliveryCountCaptor.getValue().deliveryStatuses()).containsExactly("FAILED", "GIVE_UP");
        assertThat(deliveryCountCaptor.getValue().keyword()).isEqualTo("batch.tasks");
        assertThat(deliveryPage.items().getFirst().outboxEventId()).isEqualTo(501L);
    }
}
