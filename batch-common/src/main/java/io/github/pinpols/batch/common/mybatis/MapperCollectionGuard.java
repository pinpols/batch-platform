package io.github.pinpols.batch.common.mybatis;

import java.util.Collection;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * MyBatis 动态 SQL 集合参数统一边界守卫。
 *
 * <p>供 Mapper XML 通过 {@code <bind>} OGNL 静态方法调用，在进入数据库之前拦截非法空集合、{@code null} 或非法空白元素，
 * 避免生成悬空 {@code IN ()} / 空 {@code VALUES}，且绝不把必选范围退化为全租户查询。
 */
public final class MapperCollectionGuard {

    private static final String REQUIRED_MESSAGE_PREFIX =
            "Mapper collection parameter must not be null, empty, or contain null/blank elements: ";

    private MapperCollectionGuard() {}

    /**
     * 必选标量集合守卫（拒绝口径）：拒绝 {@code null}、空集合、含 {@code null} 元素或含空白 {@link CharSequence} 元素。
     *
     * @param values 集合参数
     * @param location 诊断定位（例如 {@code MapperName.statementId#param}）
     * @return 校验通过时恒返回 {@code true}
     */
    public static boolean requireNonEmpty(Collection<?> values, String location) {
        if (EmptyValues.isEmpty(values)) {
            throw new IllegalArgumentException(REQUIRED_MESSAGE_PREFIX + location);
        }
        validateElements(values, location, true);
        return true;
    }

    /**
     * 必选对象/实体批量集合守卫（拒绝口径）：适用于批量插入/更新的 DTO 或 Entity 列表，拒绝 {@code null}、空集合或含 {@code null} 元素。
     *
     * @param values 对象集合参数
     * @param location 诊断定位（例如 {@code MapperName.statementId#list}）
     * @return 校验通过时恒返回 {@code true}
     */
    public static boolean requireNonEmptyObjects(Collection<?> values, String location) {
        if (EmptyValues.isEmpty(values)) {
            throw new IllegalArgumentException(REQUIRED_MESSAGE_PREFIX + location);
        }
        validateElements(values, location, false);
        return true;
    }

    /**
     * 必选查询集合守卫（零命中口径）：{@code null} 或空集合返回 {@code false} 交由 XML 走 {@code AND FALSE} 零命中分支；
     * 非空时仍校验元素不可为 {@code null} 或空白 {@link CharSequence}，避免三值逻辑异常或脏条件入库。
     *
     * @param values 集合参数
     * @param location 诊断定位（例如 {@code MapperName.statementId#param}）
     * @return 非空且元素合法时返回 {@code true}；{@code null} 或空集合返回 {@code false}
     */
    public static boolean hasNonEmpty(Collection<?> values, String location) {
        if (EmptyValues.isEmpty(values)) {
            return false;
        }
        validateElements(values, location, true);
        return true;
    }

    private static void validateElements(Collection<?> values, String location, boolean rejectBlankCharSequence) {
        for (Object element : values) {
            if (element == null) {
                throw new IllegalArgumentException(REQUIRED_MESSAGE_PREFIX + location);
            }
            if (rejectBlankCharSequence && element instanceof CharSequence seq && EmptyValues.isBlank(seq.toString())) {
                throw new IllegalArgumentException(REQUIRED_MESSAGE_PREFIX + location);
            }
        }
    }
}
