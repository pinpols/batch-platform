package io.github.pinpols.batch.console.shared.view;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import lombok.Builder;

/** 平台管理员 / 审计员视角：全平台业务租户运行健康总览。 */
@Builder
public record ConsolePlatformOverviewResponse(
        Instant generatedAt,
        int totalTenants,
        int activeTenants,
        int criticalTenants,
        int warningTenants,
        int healthyTenants,
        long totalJobsToday,
        long completedJobsToday,
        long runningJobs,
        long failedJobs,
        long slaBreaches,
        long openAlerts,
        long criticalAlerts,
        long pendingApprovals,
        long onlineWorkers,
        long drainingWorkers,
        long offlineWorkers,
        List<TenantOverviewItem> tenants) {

    @Builder
    public record TenantOverviewItem(
            String tenantId,
            String tenantName,
            String status,
            String healthLevel,
            LocalDate activeBizDate,
            long bizDateTotalJobs,
            long completedJobs,
            long runningJobs,
            long waitingJobs,
            long notStartedJobs,
            long failedJobs,
            long slaBreaches,
            int completionRate,
            long openAlerts,
            long criticalAlerts,
            long pendingApprovals,
            long outboxDeliveryFailures) {}
}
