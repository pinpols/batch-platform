package io.github.pinpols.batch.console.application.ops;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.rbac.view.TenantRow;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;
import io.github.pinpols.batch.console.shared.view.ConsolePlatformOverviewResponse;
import io.github.pinpols.batch.console.shared.view.ConsolePlatformOverviewResponse.TenantOverviewItem;
import io.github.pinpols.batch.console.support.cache.ConsoleQueryCacheService;

/**
 * 全平台租户运行健康总览聚合服务（仅 ROLE_ADMIN / ROLE_AUDITOR 可调用）。
 *
 * <p>外层不加事务注解，保证逐租户调用 {@link ConsoleOpsSummaryPort#summary(String)} 时各自开启独立只读事务
 * 并绑定对应 {@code app.tenant_id}（RLS 隔离），同时复用单租户 10s 缓存与平台级 10s 聚合缓存。
 */
@Service
@RequiredArgsConstructor
public class ConsolePlatformOverviewService {

    private static final Set<String> HIDDEN_TENANTS = Set.of("system", "default", "default-tenant");
    private static final int MAX_OVERVIEW_TENANTS = 200;
    private static final String CACHE_KEY = "dashboard:platform:tenant-overview";

    private final TenantMapper tenantMapper;
    private final ConsoleOpsSummaryPort opsSummaryPort;
    private final ConsoleQueryCacheService cacheService;

    public ConsolePlatformOverviewResponse overview() {
        return cacheService.getOrLoad(
                CACHE_KEY,
                ConsoleQueryCacheService.DASHBOARD_TTL,
                ConsolePlatformOverviewResponse.class,
                this::loadOverview);
    }

    private ConsolePlatformOverviewResponse loadOverview() {
        List<TenantRow> allRows =
                tenantMapper.selectByQuery(null, null, HIDDEN_TENANTS, new PageRequest(1, MAX_OVERVIEW_TENANTS));
        List<TenantRow> businessTenants = allRows.stream()
                .filter(row -> row.tenantId() != null && !HIDDEN_TENANTS.contains(row.tenantId()))
                .toList();

        List<TenantOverviewItem> items = new ArrayList<>(businessTenants.size());
        TotalsAccumulator totals = new TotalsAccumulator();

        for (TenantRow row : businessTenants) {
            boolean isActive = "ACTIVE".equalsIgnoreCase(row.status());
            if (!isActive) {
                items.add(buildInactiveItem(row));
                continue;
            }
            ConsoleOpsSummaryResponse summary = opsSummaryPort.summary(row.tenantId());
            TenantOverviewItem item = buildActiveItem(row, summary);
            items.add(item);
            totals.accumulate(item, summary);
        }

        items.sort(tenantRiskComparator());

        return ConsolePlatformOverviewResponse.builder()
                .generatedAt(BatchDateTimeSupport.utcNow())
                .totalTenants(businessTenants.size())
                .activeTenants(totals.activeTenants)
                .criticalTenants(totals.criticalTenants)
                .warningTenants(totals.warningTenants)
                .healthyTenants(totals.healthyTenants)
                .totalJobsToday(totals.totalJobsToday)
                .completedJobsToday(totals.completedJobsToday)
                .runningJobs(totals.runningJobs)
                .failedJobs(totals.failedJobs)
                .slaBreaches(totals.slaBreaches)
                .openAlerts(totals.openAlerts)
                .criticalAlerts(totals.criticalAlerts)
                .pendingApprovals(totals.pendingApprovals)
                .onlineWorkers(totals.onlineWorkers)
                .drainingWorkers(totals.drainingWorkers)
                .offlineWorkers(totals.offlineWorkers)
                .tenants(items)
                .build();
    }

    private TenantOverviewItem buildInactiveItem(TenantRow row) {
        return TenantOverviewItem.builder()
                .tenantId(row.tenantId())
                .tenantName(resolveDisplayName(row))
                .status(row.status() == null ? "SUSPENDED" : row.status())
                .healthLevel("INACTIVE")
                .completionRate(0)
                .build();
    }

    private TenantOverviewItem buildActiveItem(TenantRow row, ConsoleOpsSummaryResponse s) {
        long completed = s.completedEffective() + s.succeededPendingEffective();
        long total = s.bizDateTotalJobs();
        int completionRate = total > 0 ? (int) Math.min(100, Math.round((completed * 100.0) / total)) : 100;
        String healthLevel = resolveHealthLevel(s);
        return TenantOverviewItem.builder()
                .tenantId(row.tenantId())
                .tenantName(resolveDisplayName(row))
                .status("ACTIVE")
                .healthLevel(healthLevel)
                .activeBizDate(s.activeBizDate())
                .bizDateTotalJobs(total)
                .completedJobs(completed)
                .runningJobs(s.runningJobs())
                .waitingJobs(s.waitingJobs())
                .notStartedJobs(s.notStartedJobs())
                .failedJobs(s.failedJobs())
                .slaBreaches(s.slaBreaches())
                .completionRate(completionRate)
                .openAlerts(s.openAlerts())
                .criticalAlerts(s.criticalAlerts())
                .pendingApprovals(s.pendingApprovals())
                .outboxDeliveryFailures(s.outboxDeliveryFailures())
                .build();
    }

    private String resolveDisplayName(TenantRow row) {
        if (EmptyValues.isNotBlank(row.tenantName())) {
            return row.tenantName();
        }
        return row.tenantId();
    }

    private String resolveHealthLevel(ConsoleOpsSummaryResponse s) {
        if (s.failedJobs() > 0 || s.criticalAlerts() > 0 || s.slaBreaches() > 0) {
            return "CRITICAL";
        }
        if (s.openAlerts() > 0 || s.pendingApprovals() > 0 || s.outboxDeliveryFailures() > 0) {
            return "WARNING";
        }
        return "HEALTHY";
    }

    private Comparator<TenantOverviewItem> tenantRiskComparator() {
        return Comparator.comparingInt(ConsolePlatformOverviewService::healthRank)
                .thenComparingLong(ConsolePlatformOverviewService::riskScore)
                .reversed()
                .thenComparing(TenantOverviewItem::tenantId);
    }

    private static int healthRank(TenantOverviewItem item) {
        return switch (item.healthLevel()) {
            case "CRITICAL" -> 3;
            case "WARNING" -> 2;
            case "HEALTHY" -> 1;
            default -> 0;
        };
    }

    private static long riskScore(TenantOverviewItem item) {
        return item.failedJobs() * 100
                + item.criticalAlerts() * 50
                + item.slaBreaches() * 30
                + item.openAlerts() * 5
                + item.pendingApprovals() * 2;
    }

    private static final class TotalsAccumulator {
        int activeTenants;
        int criticalTenants;
        int warningTenants;
        int healthyTenants;
        long totalJobsToday;
        long completedJobsToday;
        long runningJobs;
        long failedJobs;
        long slaBreaches;
        long openAlerts;
        long criticalAlerts;
        long pendingApprovals;
        long onlineWorkers;
        long drainingWorkers;
        long offlineWorkers;
        boolean workerMetricsCaptured;

        void accumulate(TenantOverviewItem item, ConsoleOpsSummaryResponse s) {
            activeTenants++;
            if ("CRITICAL".equals(item.healthLevel())) {
                criticalTenants++;
            } else if ("WARNING".equals(item.healthLevel())) {
                warningTenants++;
            } else {
                healthyTenants++;
            }
            totalJobsToday += item.bizDateTotalJobs();
            completedJobsToday += item.completedJobs();
            runningJobs += item.runningJobs();
            failedJobs += item.failedJobs();
            slaBreaches += item.slaBreaches();
            openAlerts += item.openAlerts();
            criticalAlerts += item.criticalAlerts();
            pendingApprovals += item.pendingApprovals();
            if (!workerMetricsCaptured) {
                onlineWorkers = s.onlineWorkers();
                drainingWorkers = s.drainingWorkers();
                offlineWorkers = s.offlineWorkers();
                workerMetricsCaptured = true;
            }
        }
    }
}
