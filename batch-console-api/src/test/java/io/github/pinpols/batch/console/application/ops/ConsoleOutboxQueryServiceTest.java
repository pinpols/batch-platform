package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.console.application.contract.query.OutboxDeliveryLogQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxEventQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.OutboxRetryLogQueryRequest;
import io.github.pinpols.batch.console.domain.ops.mapper.ConsoleOutboxEventReadMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxDeliveryLogMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.OutboxRetryLogMapper;
import io.github.pinpols.batch.console.domain.ops.query.OutboxDeliveryLogCountQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxDeliveryLogQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxEventQuery;
import io.github.pinpols.batch.console.domain.ops.query.OutboxRetryLogQuery;
import io.github.pinpols.batch.console.domain.ops.view.OutboxDeliveryLogRow;
import io.github.pinpols.batch.console.domain.ops.view.OutboxEventRow;
import io.github.pinpols.batch.console.domain.ops.view.OutboxRetryLogRow;

@ExtendWith(MockitoExtension.class)
@DisplayName("控制台 Outbox 查询服务")
class ConsoleOutboxQueryServiceTest {

    @Mock
    private ConsoleOutboxEventReadMapper consoleOutboxEventReadMapper;

    @Mock
    private OutboxRetryLogMapper outboxRetryLogMapper;

    @Mock
    private OutboxDeliveryLogMapper outboxDeliveryLogMapper;

    @Mock
    private LocalizedErrorRenderer localizedErrorRenderer;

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
        ConsoleOutboxQueryService service = new ConsoleOutboxQueryService(
                requestTenantId -> requestTenantId,
                consoleOutboxEventReadMapper,
                outboxRetryLogMapper,
                outboxDeliveryLogMapper,
                localizedErrorRenderer);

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
        ConsoleOutboxQueryService service = new ConsoleOutboxQueryService(
                requestTenantId -> requestTenantId,
                consoleOutboxEventReadMapper,
                outboxRetryLogMapper,
                outboxDeliveryLogMapper,
                localizedErrorRenderer);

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
