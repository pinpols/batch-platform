package io.github.pinpols.batch.sdk.internal;

import java.util.Collection;
import java.util.Map;

/**
 * SDK 独立的空或空白值判断。
 *
 * <p>core 不依赖平台 {@code batch-common}，因此保留本地实现；与平台 {@code EmptyValues} 保持语义一致，
 * 差异仅限支持的 API 形状。对象引用判空使用原生 {@code == null}，本类只处理“null 也算空”的集合语义。
 */
public final class SdkEmptyValues {

    private SdkEmptyValues() {}

    public static boolean isEmpty(CharSequence value) {
        return value == null || value.length() == 0;
    }

    public static boolean isNotEmpty(CharSequence value) {
        return !isEmpty(value);
    }

    public static boolean hasText(CharSequence str) {
        if (str == null) {
            return false;
        }
        int len = str.length();
        if (len == 0) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            if (!Character.isWhitespace(str.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    public static boolean hasText(String str) {
        return hasText((CharSequence) str);
    }

    public static boolean isBlank(CharSequence value) {
        return !hasText(value);
    }

    public static boolean isNotBlank(CharSequence value) {
        return !isBlank(value);
    }

    public static boolean isEmpty(Map<?, ?> value) {
        return value == null || value.isEmpty();
    }

    public static boolean isNotEmpty(Map<?, ?> value) {
        return !isEmpty(value);
    }

    public static boolean isEmpty(Collection<?> value) {
        return value == null || value.isEmpty();
    }

    public static boolean isNotEmpty(Collection<?> value) {
        return !isEmpty(value);
    }

    public static boolean isEmpty(byte[] value) {
        return value == null || value.length == 0;
    }

    public static boolean isNotEmpty(byte[] value) {
        return !isEmpty(value);
    }

    public static boolean isEmpty(Object[] value) {
        return value == null || value.length == 0;
    }

    public static boolean isNotEmpty(Object[] value) {
        return !isEmpty(value);
    }
}
