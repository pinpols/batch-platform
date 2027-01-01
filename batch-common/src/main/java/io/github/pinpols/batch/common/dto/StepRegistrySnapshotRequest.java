package io.github.pinpols.batch.common.dto;

import java.util.List;

/** Worker 启动期向控制面同步 Step 目录快照的请求载荷。 */
public record StepRegistrySnapshotRequest(
        String module, String workerCode, String snapshotSha256, List<StepRegistryEntryDto> entries) {}
