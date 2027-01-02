package io.github.pinpols.batch.console.application.contract.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.exception.BizException;

@DisplayName("审批排除类型: 只接受最多 8 个大写类型代码")
class ApprovalTypeExclusionsTest {

    @Test
    @DisplayName("空值不排除任何类型")
    void shouldReturnEmpty_whenRawIsBlank() {
        assertThat(ApprovalTypeExclusions.parse(null)).isEmpty();
        assertThat(ApprovalTypeExclusions.parse("  ")).isEmpty();
    }

    @Test
    @DisplayName("逗号分隔去重并忽略空段")
    void shouldParseDistinctCodes() {
        assertThat(ApprovalTypeExclusions.parse(" CATCH_UP, CATCH_UP, ,DOWNLOAD "))
                .containsExactly("CATCH_UP", "DOWNLOAD");
    }

    @Test
    @DisplayName("小写、非法段或第 9 个不同值直接拒绝")
    void shouldRejectInvalidCodes() {
        assertThatThrownBy(() -> ApprovalTypeExclusions.parse("catch_up")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ApprovalTypeExclusions.parse("A,B,C,D,E,F,G,H,I"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ApprovalTypeExclusions.parse("A,B,_,C")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ApprovalTypeExclusions.parse("A" + "0".repeat(64)))
                .isInstanceOf(BizException.class);
    }

    @Test
    @DisplayName("保序去重后最多 8 项,重复放在首中尾结果一致")
    void shouldDeduplicateInOrderRegardlessOfDuplicatePosition() {
        List<String> expected = List.of("A", "B", "C", "D", "E", "F", "G", "H");
        assertThat(ApprovalTypeExclusions.parse("A,A,B,C,D,E,F,G,H")).containsExactlyElementsOf(expected);
        assertThat(ApprovalTypeExclusions.parse("A,B,C,D,A,E,F,G,H")).containsExactlyElementsOf(expected);
        assertThat(ApprovalTypeExclusions.parse("A,B,C,D,E,F,G,H,H")).containsExactlyElementsOf(expected);
        assertThat(ApprovalTypeExclusions.parse("A,B,C,D,E,F,G,H,A")).containsExactlyElementsOf(expected);
        assertThatThrownBy(() -> ApprovalTypeExclusions.parse("A,B,C,D,E,F,G,H,I,A"))
                .isInstanceOf(BizException.class);
    }
}
