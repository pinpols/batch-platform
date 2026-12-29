package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.rbac.view.TenantRow;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;
import io.github.pinpols.batch.console.shared.view.ConsolePlatformOverviewResponse;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;

@DisplayName("全平台多租户总览聚合服务测试")
class ConsolePlatformOverviewServiceTest {

    @Test
    @DisplayName("聚合活跃业务租户指标、过滤系统保留租户并按风险排序")
    void overview_shouldAggregateActiveTenantsSortByRiskAndFilterHiddenTenants() {
        TenantMapper tenantMapper = mock(TenantMapper.class);
        ConsoleOpsSummaryPort opsSummaryPort = mock(ConsoleOpsSummaryPort.class);
        ConsoleQueryCacheService cacheService = mock(ConsoleQueryCacheService.class);

        when(cacheService.getOrLoad(any(), any(), eq(ConsolePlatformOverviewResponse.class), any()))
                .thenAnswer(inv -> ((Supplier<?>) inv.getArgument(3)).get());

        when(tenantMapper.selectByQuery(eq(null), eq(null), any(), any()))
                .thenReturn(List.of(
                        new TenantRow(1L, "system", "System", "ACTIVE", null, "sys", null, null),
                        new TenantRow(2L, "ta", "租户 A", "ACTIVE", null, "admin", null, null),
                        new TenantRow(3L, "tb", "租户 B", "ACTIVE", null, "admin", null, null),
                        new TenantRow(4L, "tc", "租户 C", "ACTIVE", null, "admin", null, null),
                        new TenantRow(5L, "td", "停用租户 D", "SUSPENDED", null, "admin", null, null)));

        when(opsSummaryPort.summary("ta"))
                .thenReturn(ConsoleOpsSummaryResponse.builder()
                        .tenantId("ta")
                        .activeBizDate(LocalDate.of(2026, 12, 24))
                        .bizDateTotalJobs(10)
                        .completedEffective(10)
                        .onlineWorkers(3)
                        .build());
        when(opsSummaryPort.summary("tb"))
                .thenReturn(ConsoleOpsSummaryResponse.builder()
                        .tenantId("tb")
                        .activeBizDate(LocalDate.of(2026, 12, 24))
                        .bizDateTotalJobs(8)
                        .completedEffective(5)
                        .failedJobs(2)
                        .openAlerts(4)
                        .criticalAlerts(1)
                        .pendingApprovals(1)
                        .onlineWorkers(3)
                        .build());
        when(opsSummaryPort.summary("tc"))
                .thenReturn(ConsoleOpsSummaryResponse.builder()
                        .tenantId("tc")
                        .activeBizDate(LocalDate.of(2026, 12, 24))
                        .bizDateTotalJobs(4)
                        .completedEffective(3)
                        .openAlerts(2)
                        .pendingApprovals(3)
                        .onlineWorkers(3)
                        .build());

        ConsolePlatformOverviewService service =
                new ConsolePlatformOverviewService(tenantMapper, opsSummaryPort, cacheService);

        ConsolePlatformOverviewResponse result = service.overview();

        assertThat(result.totalTenants()).isEqualTo(4);
        assertThat(result.activeTenants()).isEqualTo(3);
        assertThat(result.criticalTenants()).isEqualTo(1);
        assertThat(result.warningTenants()).isEqualTo(1);
        assertThat(result.healthyTenants()).isEqualTo(1);
        assertThat(result.totalJobsToday()).isEqualTo(22);
        assertThat(result.completedJobsToday()).isEqualTo(18);
        assertThat(result.failedJobs()).isEqualTo(2);
        assertThat(result.openAlerts()).isEqualTo(6);
        assertThat(result.pendingApprovals()).isEqualTo(4);
        assertThat(result.onlineWorkers()).isEqualTo(3);

        // 按风险排序：tb(CRITICAL) -> tc(WARNING) -> ta(HEALTHY) -> td(INACTIVE)
        assertThat(result.tenants())
                .extracting(ConsolePlatformOverviewResponse.TenantOverviewItem::tenantId)
                .containsExactly("tb", "tc", "ta", "td");
        assertThat(result.tenants())
                .extracting(ConsolePlatformOverviewResponse.TenantOverviewItem::healthLevel)
                .containsExactly("CRITICAL", "WARNING", "HEALTHY", "INACTIVE");

        verify(opsSummaryPort).summary("ta");
        verify(opsSummaryPort).summary("tb");
        verify(opsSummaryPort).summary("tc");
        verifyNoMoreInteractions(opsSummaryPort);
    }
}
