package io.github.pinpols.batch.common.mybatis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("MapperCollectionGuard: MyBatis 集合参数统一边界守卫")
class MapperCollectionGuardTest {

    @Test
    @DisplayName("requireNonEmpty 拒绝 null、空集合、含 null 元素与含空白字符串，合法标量集合返回 true")
    void shouldValidateRequiredScalarCollection() {
        assertThat(MapperCollectionGuard.requireNonEmpty(List.of("A"), "M.s#p")).isTrue();
        assertThat(MapperCollectionGuard.requireNonEmpty(List.of(1L, 2L), "M.s#p"))
                .isTrue();

        assertThatThrownBy(() -> MapperCollectionGuard.requireNonEmpty(null, "M.s#p"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.s#p");
        assertThatThrownBy(() -> MapperCollectionGuard.requireNonEmpty(List.of(), "M.s#p"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.s#p");
        assertThatThrownBy(() -> MapperCollectionGuard.requireNonEmpty(Arrays.asList("A", null), "M.s#p"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.s#p");
        assertThatThrownBy(() -> MapperCollectionGuard.requireNonEmpty(List.of("A", "   "), "M.s#p"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.s#p");
        assertThatThrownBy(() -> MapperCollectionGuard.requireNonEmpty(List.of(""), "M.s#p"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.s#p");
    }

    @Test
    @DisplayName("requireNonEmptyObjects 拒绝 null、空集合与含 null 对象，合法对象集合返回 true")
    void shouldValidateRequiredObjectCollection() {
        record Row(String code) {}

        assertThat(MapperCollectionGuard.requireNonEmptyObjects(List.of(new Row("X")), "M.insert#list"))
                .isTrue();

        assertThatThrownBy(() -> MapperCollectionGuard.requireNonEmptyObjects(null, "M.insert#list"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.insert#list");
        assertThatThrownBy(() -> MapperCollectionGuard.requireNonEmptyObjects(List.of(), "M.insert#list"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.insert#list");
        assertThatThrownBy(() -> MapperCollectionGuard.requireNonEmptyObjects(
                        Arrays.asList(new Row("X"), null), "M.insert#list"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.insert#list");
    }

    @Test
    @DisplayName("hasNonEmpty 对 null 与空集合返回 false，对含 null 或空白元素抛异常，合法集合返回 true")
    void shouldDistinguishEmptyZeroMatchFromInvalidElements() {
        assertThat(MapperCollectionGuard.hasNonEmpty(null, "M.q#ids")).isFalse();
        assertThat(MapperCollectionGuard.hasNonEmpty(List.of(), "M.q#ids")).isFalse();
        assertThat(MapperCollectionGuard.hasNonEmpty(List.of("ID-1", "ID-2"), "M.q#ids"))
                .isTrue();

        assertThatThrownBy(() -> MapperCollectionGuard.hasNonEmpty(Arrays.asList("ID-1", null), "M.q#ids"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.q#ids");
        assertThatThrownBy(() -> MapperCollectionGuard.hasNonEmpty(List.of("ID-1", " "), "M.q#ids"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("M.q#ids");
    }
}
