package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayWindowQueryRequest;
import io.github.pinpols.batch.console.domain.job.mapper.BatchDayMapper;
import io.github.pinpols.batch.console.domain.job.mapper.BusinessCalendarMapper;
import io.github.pinpols.batch.console.domain.job.view.BatchDayJobSummaryView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayScheduledOccurrenceView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayView;

@ExtendWith(MockitoExtension.class)
@DisplayName("控制台批次日查询服务")
class ConsoleBatchDayQueryServiceTest {

    @Mock
    private BatchDayMapper batchDayMapper;

    @Mock
    private BusinessCalendarMapper businessCalendarMapper;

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
        ConsoleBatchDayQueryService service = new ConsoleBatchDayQueryService(
                requestTenantId -> requestTenantId, batchDayMapper, businessCalendarMapper);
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
    @DisplayName("批次日列表分页返回统计汇总并筛选失败或追赶作业摘要")
    void shouldListBatchDaysWithCatchupSummary() {
        LocalDate bizDate = LocalDate.of(2026, 10, 15);
        Instant openAt = Instant.parse("2026-10-15T00:00:00Z");
        Instant cutoffAt = Instant.parse("2026-10-15T08:00:00Z");
        Instant settledAt = Instant.parse("2026-10-15T07:30:00Z");
        Instant slaDeadlineAt = Instant.parse("2026-10-15T09:00:00Z");
        BatchDayView row = new BatchDayView(
                bizDate, "SETTLED", openAt, cutoffAt, settledAt, slaDeadlineAt, 1, 2, 3L, 2L, 1L, 0L, false);
        when(batchDayMapper.selectByQuery(any())).thenReturn(List.of(row));
        when(batchDayMapper.countByQuery("tenant-a", "CALENDAR", bizDate, bizDate))
                .thenReturn(1L);
        BatchDayJobSummaryView healthy = new BatchDayJobSummaryView("JOB_OK", 1L, 1L, 0L, 0L, 0L);
        BatchDayJobSummaryView failed = new BatchDayJobSummaryView("JOB_FAIL", 2L, 1L, 1L, 0L, 2L);
        when(batchDayMapper.selectJobSummaries("tenant-a", "CALENDAR", bizDate)).thenReturn(List.of(healthy, failed));
        ConsoleBatchDayQueryService service = new ConsoleBatchDayQueryService(
                requestTenantId -> requestTenantId, batchDayMapper, businessCalendarMapper);
        BatchDayQueryRequest request = new BatchDayQueryRequest();
        request.setTenantId("tenant-a");
        request.setCalendarCode("CALENDAR");
        request.setFrom("2026-10-15");
        request.setTo("2026-10-15");

        var page = service.batchDays(request);

        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.items()).hasSize(1);
        var item = page.items().getFirst();
        assertThat(item.bizDate()).isEqualTo(bizDate);
        assertThat(item.totalJobCount()).isEqualTo(3);
        assertThat(item.failedJobCount()).isEqualTo(1);
        assertThat(item.catchupSummary()).hasSize(1);
        assertThat(item.catchupSummary().getFirst().jobCode()).isEqualTo("JOB_FAIL");
    }
}
