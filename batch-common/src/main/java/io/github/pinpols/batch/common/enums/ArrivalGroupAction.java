package io.github.pinpols.batch.common.enums;

import java.util.Locale;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 文件到达组人工处置动作枚举。
 *
 * <p>仅允许这四个显式动作；禁止把模糊的 {@code CONFIRM} 静默映射成强制触发。
 */
public enum ArrivalGroupAction implements DictEnum {
    CONTINUE_WAITING("CONTINUE_WAITING", "继续等待"),
    SKIP_BATCH("SKIP_BATCH", "跳过本批"),
    EMPTY_RUN("EMPTY_RUN", "空跑执行"),
    TRIGGER_NOW("TRIGGER_NOW", "立即触发");

    public static final String REGEX = "^(CONTINUE_WAITING|SKIP_BATCH|EMPTY_RUN|TRIGGER_NOW)$";

    private final String code;
    private final String label;

    ArrivalGroupAction(String code, String label) {
        this.code = code;
        this.label = label;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String label() {
        return label;
    }

    public static ArrivalGroupAction fromCodeOrNull(String raw) {
        if (!EmptyValues.hasText(raw)) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (ArrivalGroupAction value : values()) {
            if (value.code.equals(normalized)) {
                return value;
            }
        }
        return null;
    }
}
