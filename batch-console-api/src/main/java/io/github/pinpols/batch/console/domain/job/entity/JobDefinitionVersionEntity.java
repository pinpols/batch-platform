package io.github.pinpols.batch.console.domain.job.entity;

import java.time.Instant;

import lombok.Data;

/** 作业定义不可变执行配置版本快照实体。 */
@Data
public class JobDefinitionVersionEntity {
    private Long id;
    private String tenantId;
    private Long jobDefinitionId;
    private String jobCode;
    private Integer version;
    private String configHash;
    private String configSnapshot;
    private String changeType;
    private Integer sourceVersion;
    private String changeReason;
    private String savedBy;
    private Instant savedAt;
}
