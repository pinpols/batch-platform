package io.github.pinpols.batch.console.domain.ops.view.cluster;

import java.time.Instant;

/** 集群诊断 - 长时间未推进的运行中 Pipeline 只读投影。 */
public record StalePipelineView(Long id, String jobCode, String pipelineType, Instant startedAt, Long ageSeconds) {}
