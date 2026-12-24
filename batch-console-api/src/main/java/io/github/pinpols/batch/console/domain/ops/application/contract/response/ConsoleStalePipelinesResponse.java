package io.github.pinpols.batch.console.domain.ops.application.contract.response;

import java.time.Instant;
import java.util.List;

/** 集群诊断 - 滞留运行中 Pipeline 只读巡检响应。 */
public record ConsoleStalePipelinesResponse(
        Long staleCount, Long maxAgeSeconds, List<StalePipelineItem> items, Boolean healthy) {

    public record StalePipelineItem(Long id, String jobCode, String pipelineType, Instant startedAt, Long ageSeconds) {}
}
