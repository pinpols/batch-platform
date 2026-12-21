package io.github.pinpols.batch.console.domain.observability.query;

import java.time.LocalDate;

import lombok.Builder;

/** Dashboard 周期对比查询：按业务时区绑定的当前周期、上一周期与截止业务日。 */
@Builder
public record ConsoleDashboardPeriodQuery(
        String tenantId, LocalDate currentStartDay, LocalDate previousStartDay, LocalDate endDay, String zone) {}
