package io.github.pinpols.batch.console.application.ops;

import static io.github.pinpols.batch.console.shared.query.ConsoleQuerySupport.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.query.BatchDayWindowQueryRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDaySummaryResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleBatchDayWindowResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleScheduledOccurrenceFireResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleScheduledOccurrenceResponse;
import io.github.pinpols.batch.console.domain.job.mapper.BatchDayMapper;
import io.github.pinpols.batch.console.domain.job.mapper.BusinessCalendarMapper;
import io.github.pinpols.batch.console.domain.job.query.BatchDayQuery;
import io.github.pinpols.batch.console.domain.job.view.BatchDayJobSummaryView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayScheduledOccurrenceFireView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayScheduledOccurrenceView;
import io.github.pinpols.batch.console.domain.job.view.BatchDayView;
import io.github.pinpols.batch.console.domain.job.view.ConsoleJobConfigViews.ActiveCalendarRow;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;

/** 控制台批次日与日窗口只读查询服务。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ConsoleBatchDayQueryService {

    private final TenantIdResolver tenantGuard;
    private final BatchDayMapper batchDayMapper;
    private final BusinessCalendarMapper businessCalendarMapper;

    public PageResponse<ConsoleBatchDayResponse> batchDays(BatchDayQueryRequest request) {
        PageRequest pageRequest = new PageRequest(request.getPageNo(), request.getPageSize());
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        LocalDate fromBizDate = parseLocalDate(request.getFrom(), "from");
        LocalDate toBizDate = parseLocalDate(request.getTo(), "to");
        BatchDayQuery batchDayQuery = BatchDayQuery.builder()
                .tenantId(tenantId)
                .calendarCode(request.getCalendarCode())
                .fromBizDate(fromBizDate)
                .toBizDate(toBizDate)
                .pageRequest(pageRequest)
                .build();
        List<BatchDayView> rows = batchDayMapper.selectByQuery(batchDayQuery);
        long total = batchDayMapper.countByQuery(tenantId, request.getCalendarCode(), fromBizDate, toBizDate);
        List<ConsoleBatchDayResponse> responses = rows.stream()
                .map(row -> toBatchDayResponse(tenantId, request.getCalendarCode(), row))
                .toList();
        return new PageResponse<>(total, pageRequest.pageNo(), pageRequest.pageSize(), responses);
    }

    public ConsoleBatchDayWindowResponse batchDayWindow(String bizDate, BatchDayWindowQueryRequest request) {
        String tenantId = tenantGuard.resolveTenant(request.getTenantId());
        LocalDate parsedBizDate = parseLocalDate(bizDate, "bizDate");
        String calendarCode = request.getCalendarCode();
        BatchDayView batchDayWindow = batchDayMapper.selectWindow(tenantId, calendarCode, parsedBizDate);
        return toBatchDayWindowResponse(tenantId, calendarCode, parsedBizDate, batchDayWindow);
    }

    private ConsoleBatchDayResponse toBatchDayResponse(String tenantId, String calendarCode, BatchDayView row) {
        LocalDate bizDate = row.bizDate();
        List<ConsoleBatchDaySummaryResponse> summaries = loadBatchDaySummaries(tenantId, calendarCode, bizDate);
        List<ConsoleBatchDaySummaryResponse> catchupSummary = summaries.stream()
                .filter(summary -> safeInt(summary.failedJobCount()) > 0 || safeInt(summary.catchupCount()) > 0)
                .toList();
        String dayStatus = row.dayStatus();
        Instant openAt = row.openAt();
        Instant cutoffAt = row.cutoffAt();
        Instant settledAt = row.settledAt();
        Instant slaDeadlineAt = row.slaDeadlineAt();
        String slaStatus = resolveSlaStatus(slaDeadlineAt, settledAt);
        return ConsoleBatchDayResponse.builder()
                .bizDate(bizDate)
                .dayStatus(dayStatus)
                .openAt(openAt)
                .cutoffAt(cutoffAt)
                .settledAt(settledAt)
                .slaDeadlineAt(slaDeadlineAt)
                .slaStatus(slaStatus)
                .totalJobCount(intValue(row.totalJobCount()))
                .successJobCount(intValue(row.successJobCount()))
                .failedJobCount(intValue(row.failedJobCount()))
                .inFlightJobCount(intValue(row.inFlightJobCount()))
                .lateCount(row.lateCount())
                .catchupCount(row.catchupCount())
                .catchupSummary(catchupSummary)
                .build();
    }

    private ConsoleBatchDayWindowResponse toBatchDayWindowResponse(
            String tenantId, String calendarCode, LocalDate bizDate, BatchDayView row) {
        boolean hasBatchDay = row != null;
        Instant cutoffAt = hasBatchDay ? row.cutoffAt() : null;
        Instant slaDeadlineAt = hasBatchDay ? row.slaDeadlineAt() : null;
        Instant now = BatchDateTimeSupport.utcNow();
        Long timeUntilCutoffSeconds = cutoffAt == null ? null : ChronoUnit.SECONDS.between(now, cutoffAt);
        Instant lateArrivalWindowClosesAt = resolveLateArrivalWindowClosesAt(tenantId, calendarCode, cutoffAt);
        List<ConsoleBatchDaySummaryResponse> jobs = loadBatchDaySummaries(tenantId, calendarCode, bizDate);
        List<BatchDayScheduledOccurrenceView> occurrences =
                batchDayMapper.selectScheduledOccurrences(tenantId, calendarCode, bizDate);
        Map<OccurrenceKey, List<ConsoleScheduledOccurrenceFireResponse>> firesByOccurrence = new HashMap<>();
        if (EmptyValues.isNotEmpty(occurrences)) {
            batchDayMapper.setTenantContext(tenantId);
            for (BatchDayScheduledOccurrenceFireView fire :
                    batchDayMapper.selectScheduledOccurrenceFires(tenantId, calendarCode, bizDate)) {
                OccurrenceKey key = new OccurrenceKey(fire.workflowDefinitionId(), fire.scheduledFireTime());
                firesByOccurrence
                        .computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(new ConsoleScheduledOccurrenceFireResponse(
                                fire.fireInstanceId(), fire.refireCount(), fire.actualFireTime(), fire.fireKind()));
            }
        }
        List<ConsoleScheduledOccurrenceResponse> scheduledOccurrences = occurrences.stream()
                .map(occurrence -> {
                    OccurrenceKey key =
                            new OccurrenceKey(occurrence.workflowDefinitionId(), occurrence.scheduledFireTime());
                    List<ConsoleScheduledOccurrenceFireResponse> fires = firesByOccurrence.getOrDefault(key, List.of());
                    return toScheduledOccurrenceResponse(occurrence, fires);
                })
                .toList();
        return new ConsoleBatchDayWindowResponse(
                bizDate,
                hasBatchDay ? row.dayStatus() : null,
                cutoffAt,
                slaDeadlineAt,
                now,
                timeUntilCutoffSeconds,
                lateArrivalWindowClosesAt,
                jobs,
                scheduledOccurrences,
                row == null ? null : row.frozen());
    }

    private List<ConsoleBatchDaySummaryResponse> loadBatchDaySummaries(
            String tenantId, String calendarCode, LocalDate bizDate) {
        if (bizDate == null) {
            return List.of();
        }
        List<BatchDayJobSummaryView> rows = batchDayMapper.selectJobSummaries(tenantId, calendarCode, bizDate);
        if (EmptyValues.isEmpty(rows)) {
            return List.of();
        }
        return rows.stream().map(this::toBatchDaySummaryResponse).toList();
    }

    private ConsoleBatchDaySummaryResponse toBatchDaySummaryResponse(BatchDayJobSummaryView row) {
        int totalJobCount = intValue(row.totalJobCount());
        int successJobCount = intValue(row.successJobCount());
        int failedJobCount = intValue(row.failedJobCount());
        int inFlightJobCount = intValue(row.inFlightJobCount());
        int catchupCount = intValue(row.catchupCount());
        return new ConsoleBatchDaySummaryResponse(
                row.jobCode(), totalJobCount, successJobCount, failedJobCount, inFlightJobCount, catchupCount);
    }

    private record OccurrenceKey(Long workflowDefinitionId, Instant scheduledFireTime) {}

    private ConsoleScheduledOccurrenceResponse toScheduledOccurrenceResponse(
            BatchDayScheduledOccurrenceView occurrence, List<ConsoleScheduledOccurrenceFireResponse> fires) {
        return new ConsoleScheduledOccurrenceResponse(
                occurrence.workflowDefinitionId(),
                occurrence.workflowCode(),
                occurrence.catchUpPolicy(),
                occurrence.scheduleVersion(),
                occurrence.scheduledFireTime(),
                occurrence.bizDate(),
                occurrence.occurrenceStatus(),
                occurrence.requestId(),
                occurrence.lastRejectionReason(),
                fires);
    }

    private Integer intValue(Number value) {
        return value == null ? null : value.intValue();
    }

    private int safeInt(Integer value) {
        return value == null ? 0 : value;
    }

    private Instant resolveLateArrivalWindowClosesAt(String tenantId, String calendarCode, Instant cutoffAt) {
        if (cutoffAt == null) {
            return null;
        }
        ActiveCalendarRow calendar = businessCalendarMapper.selectActiveByTenantAndCalendarCode(tenantId, calendarCode);
        Integer tolerance = calendar == null ? null : calendar.lateArrivalToleranceMin();
        if (tolerance == null || tolerance <= 0) {
            return cutoffAt;
        }
        return cutoffAt.plusSeconds(tolerance * 60L);
    }

    private String resolveSlaStatus(Instant slaDeadlineAt, Instant settledAt) {
        if (slaDeadlineAt == null) {
            return "NO_SLA";
        }
        Instant now = BatchDateTimeSupport.utcNow();
        if (settledAt != null) {
            return settledAt.isAfter(slaDeadlineAt) ? "SLA_BREACH" : "ON_TIME";
        }
        return now.isAfter(slaDeadlineAt) ? "SLA_TIMEOUT" : "ON_TIME";
    }
}
