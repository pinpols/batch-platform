package io.github.pinpols.batch.console.domain.audit.application.ai;

import java.math.BigDecimal;
import java.time.YearMonth;

import io.github.pinpols.batch.console.domain.audit.application.ai.ConsoleAiApplicationService.AiCostSummary;

/**
 * AI 预算门控与费用结算端口（从 {@code DefaultConsoleAiApplicationService} 拆出的成本治理职责边界）。
 *
 * <p>负责按租户月度预算预留、调用结束后按实际 Token 结算或失败回滚预留，以及查询月度用量摘要。
 */
public interface ConsoleAiBudgetGatePort {

    /** 查询指定租户某月的 AI 用量与预算汇总。 */
    AiCostSummary monthlySummary(String tenantId, YearMonth month);

    /** 为单次模型调用预留预算额度；超预算时抛出业务拒绝异常。 */
    BigDecimal reserve(String tenantId, YearMonth month, BigDecimal estimatedCostUsd);

    /** 单次 AI 调用费用结算参数；失败或取消释放预留时使用 {@link #release(String, YearMonth, BigDecimal)}。 */
    record AiBudgetSettlement(
            String tenantId,
            YearMonth month,
            BigDecimal reservedCostUsd,
            int promptTokens,
            int completionTokens,
            BigDecimal actualCostUsd) {

        public static AiBudgetSettlement release(String tenantId, YearMonth month, BigDecimal reservedCostUsd) {
            return new AiBudgetSettlement(tenantId, month, reservedCostUsd, 0, 0, BigDecimal.ZERO);
        }
    }

    /** 按单次调用实际用量完成结算并释放多余预留。 */
    void settle(AiBudgetSettlement settlement);
}
