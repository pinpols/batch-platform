package io.github.pinpols.batch.console.domain.observability.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.domain.observability.mapper.ConsoleDashboardQueryMapper;
import io.github.pinpols.batch.console.domain.observability.query.ConsoleDashboardPeriodQuery;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.AlertPeriodComparisonRowView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.BucketSeverityCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.BucketStatusCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.DayCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.DaySeverityCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.JobPeriodComparisonRowView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.JobStatsView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.PeriodComparisonView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.RealtimeTrendView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SeverityCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaBucketView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaComplianceView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.SlaStatsView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.TenantUsageView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.TypeCountView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerCapacityView;
import io.github.pinpols.batch.console.domain.observability.view.dashboard.WorkerLoadView;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;

@DisplayName("看板查询服务:亚日级分桶聚合、周期对比与 Worker 槽位容量")
@ExtendWith(MockitoExtension.class)
class ConsoleDashboardQueryServiceTest {

    @Mock
    private ConsoleDashboardQueryMapper repository;

    @Mock
    private TenantIdResolver tenantGuard;

    @Mock
    private ConsoleQueryCacheService cacheService;

    @Mock
    private BatchDateTimeSupport dateTimeSupport;

    private ConsoleDashboardQueryService service;

    @BeforeEach
    void setUp() {
        service = new ConsoleDashboardQueryService(repository, tenantGuard, cacheService, dateTimeSupport);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        lenient().when(dateTimeSupport.currentBusinessDate()).thenReturn(LocalDate.of(2026, 12, 21));
        lenient().when(dateTimeSupport.defaultBusinessZone()).thenReturn(ZoneId.of("Asia/Shanghai"));
        when(cacheService.getOrLoad(
                        anyString(),
                        any(),
                        ArgumentMatchers.<Class<Object>>any(),
                        ArgumentMatchers.<Supplier<Object>>any()))
                .thenAnswer(invocation -> {
                    Supplier<?> loader = invocation.getArgument(3);
                    return loader.get();
                });
    }

    @Test
    @DisplayName("实时分桶趋势:按 15 分钟桶补齐连续时间轴并按生命周期归类作业状态")
    void shouldFillContiguousBucketsAndClassifyStatuses_whenRealtimeTrendsLoaded() {
        long bucketSeconds = 15L * 60L;
        long alignedNow = Math.floorDiv(BatchDateTimeSupport.utcNow().getEpochSecond(), bucketSeconds) * bucketSeconds;
        Instant currentBucket = Instant.ofEpochSecond(alignedNow);

        when(repository.jobBucketTrend("ta", 1, 15))
                .thenReturn(List.of(
                        new BucketStatusCountView(currentBucket, "SUCCESS", 6L),
                        new BucketStatusCountView(currentBucket, "RUNNING", 2L),
                        new BucketStatusCountView(currentBucket, "PARTIAL_FAILED", 1L),
                        new BucketStatusCountView(currentBucket, "CANCELLED", 1L)));
        when(repository.alertBucketTrend("ta", 1, 15))
                .thenReturn(List.of(
                        new BucketSeverityCountView(currentBucket, "CRITICAL", 2L),
                        new BucketSeverityCountView(currentBucket, "WARNING", 3L)));
        when(repository.slaBucketTrend("ta", 1, 15)).thenReturn(List.of(new SlaBucketView(currentBucket, 1L, 5L)));

        RealtimeTrendView result = service.realtimeTrends("ta", 1, 15);

        assertThat(result.windowHours()).isEqualTo(1);
        assertThat(result.bucketMinutes()).isEqualTo(15);
        assertThat(result.jobs()).hasSize(4);
        RealtimeTrendView.JobBucketView lastJob = result.jobs().getLast();
        assertThat(lastJob.bucketStart()).isEqualTo(currentBucket);
        assertThat(lastJob.succeeded()).isEqualTo(6L);
        assertThat(lastJob.running()).isEqualTo(2L);
        assertThat(lastJob.failed()).isEqualTo(1L);
        assertThat(lastJob.other()).isEqualTo(1L);
        assertThat(result.alerts().getLast().critical()).isEqualTo(2L);
        assertThat(result.alerts().getLast().warning()).isEqualTo(3L);
        assertThat(result.sla().getLast().onTime()).isEqualTo(5L);
        assertThat(result.sla().getLast().breached()).isEqualTo(1L);
    }

    @Test
    @DisplayName("D08 日趋势:按业务时区传递明确起止业务日,避免数据库会话时区造成错日")
    void shouldPassBusinessDateWindowToTrendQueries() {
        when(repository.jobStatusCounts("ta", LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 22), "Asia/Shanghai"))
                .thenReturn(List.of());
        when(repository.jobDailyTrend("ta", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 22), "Asia/Shanghai"))
                .thenReturn(List.of());

        JobStatsView result = service.jobStats("ta", 7);

        assertThat(result.dailyTrend()).isEmpty();
        verify(repository).jobDailyTrend("ta", LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 22), "Asia/Shanghai");
    }

    @Test
    @DisplayName("周期对比:计算增减百分比与 SLA 达标率百分点变化,上周期为 0 时百分比为空")
    void shouldComputeDeltasAndNullSafePercent_whenPeriodComparisonLoaded() {
        ConsoleDashboardPeriodQuery query = ConsoleDashboardPeriodQuery.builder()
                .tenantId("ta")
                .currentStartDay(LocalDate.of(2026, 12, 15))
                .previousStartDay(LocalDate.of(2026, 12, 8))
                .endDay(LocalDate.of(2026, 12, 22))
                .zone("Asia/Shanghai")
                .build();
        when(repository.jobPeriodComparison(query))
                .thenReturn(new JobPeriodComparisonRowView(120L, 100L, 3L, 0L, 1L, 2L, 99L, 95L, 100L, 100L));
        when(repository.alertPeriodComparison(query)).thenReturn(new AlertPeriodComparisonRowView(8L, 10L));

        PeriodComparisonView result = service.periodComparison("ta", 7);

        assertThat(result.periodDays()).isEqualTo(7);
        assertThat(result.jobTotal().delta()).isEqualTo(20L);
        assertThat(result.jobTotal().deltaPercent()).isEqualByComparingTo(BigDecimal.valueOf(20.0));
        assertThat(result.jobFailed().delta()).isEqualTo(3L);
        assertThat(result.jobFailed().deltaPercent()).isNull();
        assertThat(result.alertTotal().deltaPercent()).isEqualByComparingTo(BigDecimal.valueOf(-20.0));
        assertThat(result.slaAttainmentRate().currentRate()).isEqualByComparingTo(BigDecimal.valueOf(99.0));
        assertThat(result.slaAttainmentRate().previousRate()).isEqualByComparingTo(BigDecimal.valueOf(95.0));
        assertThat(result.slaAttainmentRate().deltaPoints()).isEqualByComparingTo(BigDecimal.valueOf(4.0));
    }

    @Test
    @DisplayName("D08 其余看板聚合:触发器/告警/租户用量/SLA 均按业务时区传递明确起止业务日")
    void shouldPassBusinessDateWindowToRemainingDashboardAggregations() {
        LocalDate rollingStartDay = LocalDate.of(2026, 12, 14);
        LocalDate trendStartDay = LocalDate.of(2026, 12, 15);
        LocalDate endDay = LocalDate.of(2026, 12, 22);
        String zone = "Asia/Shanghai";

        when(repository.triggerTypeCounts("ta", rollingStartDay, endDay, zone))
                .thenReturn(List.of(new TypeCountView("CRON", 3L)));
        when(repository.triggerDailyTrend("ta", trendStartDay, endDay, zone))
                .thenReturn(List.of(new DayCountView(trendStartDay, 3L)));
        when(repository.alertSeverityCounts("ta", rollingStartDay, endDay, zone))
                .thenReturn(List.of(new SeverityCountView("CRITICAL", 1L)));
        when(repository.alertDailyTrend("ta", trendStartDay, endDay, zone))
                .thenReturn(List.of(new DaySeverityCountView(trendStartDay, "CRITICAL", 1L)));
        when(repository.countJobDefinitions("ta")).thenReturn(4L);
        when(repository.countWorkflowDefinitions("ta")).thenReturn(2L);
        when(repository.countFileChannels("ta")).thenReturn(5L);
        when(repository.countFileTemplates("ta")).thenReturn(6L);
        when(repository.countRecentJobInstances("ta", rollingStartDay, endDay, zone))
                .thenReturn(7L);
        when(repository.countRecentFiles("ta", rollingStartDay, endDay, zone)).thenReturn(8L);
        when(repository.slaJobReport("ta", rollingStartDay, endDay, zone)).thenReturn(List.of());
        when(repository.slaStats("ta", rollingStartDay, endDay, zone))
                .thenReturn(new SlaStatsView(1L, 9L, 10L, BigDecimal.TEN));
        when(repository.slaDailyTrend("ta", trendStartDay, endDay, zone)).thenReturn(List.of());

        assertThat(service.triggerStats("ta", 7).byTriggerType())
                .extracting(TypeCountView::type)
                .containsExactly("CRON");
        assertThat(service.alertTrend("ta", 7).bySeverity())
                .extracting(SeverityCountView::severity)
                .containsExactly("CRITICAL");
        TenantUsageView usage = service.tenantUsage("ta", 7);
        assertThat(usage.recentJobInstances()).isEqualTo(7L);
        assertThat(usage.recentFiles()).isEqualTo(8L);
        assertThat(service.slaReport("ta", 7).jobs()).isEmpty();
        SlaComplianceView compliance = service.slaCompliance("ta", 7);
        assertThat(compliance.breached()).isEqualTo(1L);
        assertThat(compliance.totalWithSla()).isEqualTo(10L);
        assertThat(compliance.dailyTrend()).isEmpty();
    }

    @Test
    @DisplayName("Worker 负载:聚合节点槽位容量并返回给响应层")
    void shouldIncludeWorkerCapacities_whenWorkerLoadLoaded() {
        when(repository.workerStatusCounts(eq("ta"))).thenReturn(List.of());
        when(repository.workerGroupStatusCounts(eq("ta"))).thenReturn(List.of());
        when(repository.activePartitionsByWorker(eq("ta"))).thenReturn(List.of());
        when(repository.workerCapacities(eq("ta")))
                .thenReturn(List.of(new WorkerCapacityView("w-1", "IMPORT", "ONLINE", 6, 8)));

        WorkerLoadView result = service.workerLoad("ta");

        assertThat(result.workerCapacities()).hasSize(1);
        assertThat(result.workerCapacities().getFirst().maxConcurrent()).isEqualTo(8);
    }
}
