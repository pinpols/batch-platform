package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayWindowQueryRequest;
import io.github.pinpols.batch.console.domain.job.mapper.BatchDayMapper;
import io.github.pinpols.batch.console.domain.job.mapper.BusinessCalendarMapper;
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
}
