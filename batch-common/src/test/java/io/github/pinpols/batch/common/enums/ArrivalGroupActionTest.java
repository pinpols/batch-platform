package io.github.pinpols.batch.common.enums;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("ArrivalGroupAction 枚举契约与校验")
class ArrivalGroupActionTest {

    @Test
    @DisplayName("四个显式动作均提供字典编码、标签、国际化键并与正则一致")
    void shouldExposeDictContractAndMatchRegex_forAllActions() {
        Pattern pattern = Pattern.compile(ArrivalGroupAction.REGEX);
        assertThat(ArrivalGroupAction.values())
                .containsExactly(
                        ArrivalGroupAction.CONTINUE_WAITING,
                        ArrivalGroupAction.SKIP_BATCH,
                        ArrivalGroupAction.EMPTY_RUN,
                        ArrivalGroupAction.TRIGGER_NOW);
        for (ArrivalGroupAction action : ArrivalGroupAction.values()) {
            assertThat(action.code()).isEqualTo(action.name());
            assertThat(action.label()).isNotBlank();
            assertThat(action.messageKey()).isEqualTo("dict.ArrivalGroupAction." + action.name());
            assertThat(pattern.matcher(action.code()).matches()).isTrue();
            assertThat(ArrivalGroupAction.fromCodeOrNull(action.code())).isSameAs(action);
            assertThat(ArrivalGroupAction.fromCodeOrNull(" " + action.code().toLowerCase() + " "))
                    .isSameAs(action);
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "CONFIRM", "RETRY", "TRIGGER", "UNKNOWN"})
    @DisplayName("空值、旧 CONFIRM 与未知动作均返回 null 且不匹配正则")
    void shouldReturnNullAndRejectRegex_whenActionInvalid(String raw) {
        assertThat(ArrivalGroupAction.fromCodeOrNull(raw)).isNull();
        if (raw != null) {
            assertThat(Pattern.compile(ArrivalGroupAction.REGEX).matcher(raw).matches())
                    .isFalse();
        }
    }
}
