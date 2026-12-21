package io.github.pinpols.batch.orchestrator.domain.scheduling;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;

public enum QuotaResetPolicy {
    NONE,
    CALENDAR_DAY,
    SLIDING_WINDOW;

    /** 历史配置以 {@code DAILY} 表达"每自然日重置"；按 {@link #CALENDAR_DAY} 解释而不是降级为不重置。 */
    private static final String LEGACY_CALENDAR_DAY = "DAILY";

    public static QuotaResetPolicy from(String value) {
        if (EmptyValues.isBlank(value)) {
            return NONE;
        }
        String trimmedValue = value.trim();
        String normalizedValue = trimmedValue.toUpperCase(Locale.ROOT);
        if (LEGACY_CALENDAR_DAY.equals(normalizedValue)) {
            return CALENDAR_DAY;
        }
        try {
            return QuotaResetPolicy.valueOf(normalizedValue);
        } catch (IllegalArgumentException ex) {
            // 未知取值会静默降级为不重置，必须保持可见以便发现配置写入错误。
            SwallowedExceptionLogger.warn(QuotaResetPolicy.class, "catch:IllegalArgumentException", ex);

            return NONE;
        }
    }

    public boolean isRuntimeManaged() {
        return this == CALENDAR_DAY || this == SLIDING_WINDOW;
    }

    public static ZonedDateTime startOfCalendarDay(ZonedDateTime dateTime) {
        LocalDate calendarDate = dateTime.toLocalDate();
        ZoneId timeZone = dateTime.getZone();
        return calendarDate.atStartOfDay(timeZone);
    }
}
