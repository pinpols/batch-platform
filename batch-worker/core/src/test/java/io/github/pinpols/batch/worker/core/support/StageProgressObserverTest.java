package io.github.pinpols.batch.worker.core.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import lombok.Data;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineStageProgressRegistry;
import io.github.pinpols.batch.worker.core.infrastructure.StageProgressObserver;

@DisplayName("Phase 2.3 StageProgress 与 StageProgressObserver：rows=null 里程碑不拆箱 NPE 且异常全隔离")
class StageProgressObserverTest {

    @Test
    @DisplayName("Process 阶段里程碑传入 rows=null 时正常发布，绝不发生自动拆箱 NullPointerException")
    void shouldReportMilestoneWithNullRowsWithoutNpe() {
        PipelineStageProgressRegistry registry = new PipelineStageProgressRegistry();
        TestContext ctx = new TestContext();
        StageProgress progress = new StageProgress(registry, "COMPUTE");
        progress.bind(ctx);

        assertThatCode(() -> StageProgress.report(ctx, null, null, Milestone.COMPUTING))
                .doesNotThrowAnyException();
        assertThat(registry.snapshots()).hasSize(1);
        assertThat(registry.snapshots().getFirst().rowsProcessed()).isNull();
        assertThat(registry.snapshots().getFirst().milestone()).isEqualTo(Milestone.COMPUTING);

        progress.clear(ctx);
        assertThat(registry.snapshots()).isEmpty();
    }

    @Test
    @DisplayName("进度注册表在 report/clear 时抛异常被观察者隔离，不中断业务阶段执行")
    void shouldSwallowRegistryExceptionsOnMilestoneAndClear() {
        PipelineStageProgressRegistry failing = new PipelineStageProgressRegistry() {
            @Override
            public void publish(
                    ExecutionContext context,
                    String stageCode,
                    Long rowsProcessed,
                    Long totalRowsHint,
                    Milestone milestone) {
                throw new IllegalStateException("publish boom");
            }

            @Override
            public void clear(ExecutionContext context, String stageCode) {
                throw new IllegalStateException("clear boom");
            }
        };
        TestContext ctx = new TestContext();
        StageProgress progress = new StageProgress(failing, "COMMIT");
        progress.bind(ctx);

        assertThatCode(() -> StageProgress.report(ctx, null, null, Milestone.COMPUTING))
                .doesNotThrowAnyException();
        assertThatCode(() -> progress.clear(ctx)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("空注册表回退 NOOP，且行级进度发布异常同样被隔离")
    void shouldUseNoopForNullRegistryAndSwallowRowProgressFailures() {
        TestContext ctx = new TestContext();
        assertThat(StageProgressObserver.from(null)).isSameAs(StageProgressObserver.NOOP);

        StageProgressObserver.NOOP.onProgress(ctx, "COMPUTE", 1L, 10L);
        StageProgressObserver.NOOP.onMilestone(ctx, "COMPUTE", null, 10L, Milestone.COMPUTING);
        StageProgressObserver.NOOP.onCleared(ctx, "COMPUTE");

        PipelineStageProgressRegistry registry = new PipelineStageProgressRegistry();
        StageProgressObserver.from(registry).onProgress(ctx, "COMPUTE", 3L, 10L);
        assertThat(registry.snapshots()).hasSize(1);
        assertThat(registry.snapshots().getFirst().rowsProcessed()).isEqualTo(3L);

        PipelineStageProgressRegistry failing = new PipelineStageProgressRegistry() {
            @Override
            public void publish(ExecutionContext context, String stageCode, long rowsProcessed, Long totalRowsHint) {
                throw new IllegalStateException("row progress boom");
            }
        };
        assertThatCode(() -> StageProgressObserver.from(failing).onProgress(ctx, "COMPUTE", 3L, 10L))
                .doesNotThrowAnyException();
    }

    @Data
    private static final class TestContext implements ExecutionContext {
        private String tenantId = "t1";
        private String jobCode = "PROC_TEST";
        private String workerId = "w1";
        private String rawPayload = "{}";
        private Map<String, Object> attributes = new HashMap<>(Map.of(
                PipelineRuntimeKeys.TASK_ID, 10L,
                PipelineRuntimeKeys.PIPELINE_INSTANCE_ID, 20L));
        private StageProgress stageProgress;
    }
}
