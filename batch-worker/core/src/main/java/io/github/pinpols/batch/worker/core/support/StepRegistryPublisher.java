package io.github.pinpols.batch.worker.core.support;

import io.github.pinpols.batch.common.dto.StepRegistrySnapshotRequest;
import io.github.pinpols.batch.common.dto.StepRegistrySyncReceiptDto;
import io.github.pinpols.batch.worker.core.config.WorkerStepRegistryProperties;

/** Step 目录快照发布器；同一 Worker 实例内仅允许激活一个实现。 */
public interface StepRegistryPublisher {

    WorkerStepRegistryProperties.PublisherMode mode();

    StepRegistrySyncReceiptDto publish(StepRegistrySnapshotRequest snapshot);
}
