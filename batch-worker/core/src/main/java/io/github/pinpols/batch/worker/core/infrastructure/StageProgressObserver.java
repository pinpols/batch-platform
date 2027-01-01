package io.github.pinpols.batch.worker.core.infrastructure;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.worker.core.support.ExecutionContext;

/**
 * Phase 2.3：可丢弃运行进度展示观察者边界，与 {@code ProcessingPositionStore}（ADR-038 持久化恢复位点）严格解耦。
 *
 * <p>进度展示属于易失遥测数据：任何发布异常仅记日志并忽略，绝不阻断、延迟或回滚业务写入与恢复位点提交。
 */
public interface StageProgressObserver {

    StageProgressObserver NOOP = new StageProgressObserver() {
        @Override
        public void onProgress(ExecutionContext context, String stageCode, long rowsProcessed, Long totalRowsHint) {}

        @Override
        public void onMilestone(
                ExecutionContext context,
                String stageCode,
                Long rowsProcessed,
                Long totalRowsHint,
                Milestone milestone) {}

        @Override
        public void onCleared(ExecutionContext context, String stageCode) {}
    };

    void onProgress(ExecutionContext context, String stageCode, long rowsProcessed, Long totalRowsHint);

    void onMilestone(
            ExecutionContext context, String stageCode, Long rowsProcessed, Long totalRowsHint, Milestone milestone);

    void onCleared(ExecutionContext context, String stageCode);

    static StageProgressObserver from(PipelineStageProgressRegistry registry) {
        if (registry == null) {
            return NOOP;
        }
        return new RegistryBackedObserver(registry);
    }

    @Slf4j
    final class RegistryBackedObserver implements StageProgressObserver {

        private final PipelineStageProgressRegistry registry;

        private RegistryBackedObserver(PipelineStageProgressRegistry registry) {
            this.registry = registry;
        }

        @Override
        public void onProgress(ExecutionContext context, String stageCode, long rowsProcessed, Long totalRowsHint) {
            try {
                registry.publish(context, stageCode, rowsProcessed, totalRowsHint);
            } catch (RuntimeException ex) {
                log.debug("discardable stage progress publish failed: stage={}", stageCode, ex);
            }
        }

        @Override
        public void onMilestone(
                ExecutionContext context,
                String stageCode,
                Long rowsProcessed,
                Long totalRowsHint,
                Milestone milestone) {
            try {
                registry.publish(context, stageCode, rowsProcessed, totalRowsHint, milestone);
            } catch (RuntimeException ex) {
                log.debug(
                        "discardable stage milestone publish failed: stage={}, milestone={}", stageCode, milestone, ex);
            }
        }

        @Override
        public void onCleared(ExecutionContext context, String stageCode) {
            try {
                registry.clear(context, stageCode);
            } catch (RuntimeException ex) {
                log.debug("discardable stage progress clear failed: stage={}", stageCode, ex);
            }
        }
    }
}
