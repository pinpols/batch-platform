package io.github.pinpols.batch.worker.core.support;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineStageProgressRegistry;
import io.github.pinpols.batch.worker.core.infrastructure.StageProgressObserver;

/** 将阶段内的低频采样交给现有 Worker 心跳；所有展示写入与清理均经 {@link StageProgressObserver} 隔离，不干扰主执行。 */
public record StageProgress(PipelineStageProgressRegistry registry, String stageCode) {
    void bind(ExecutionContext context) {
        context.setStageProgress(this);
    }

    void clear(ExecutionContext context) {
        context.setStageProgress(null);
        StageProgressObserver.from(registry).onCleared(context, stageCode);
    }

    public static void report(ExecutionContext context, Long rows, Long total, Milestone milestone) {
        if (context == null) {
            return;
        }
        StageProgress progress = context.getStageProgress();
        if (progress != null) {
            StageProgressObserver.from(progress.registry)
                    .onMilestone(context, progress.stageCode, rows, total, milestone);
        }
    }
}
