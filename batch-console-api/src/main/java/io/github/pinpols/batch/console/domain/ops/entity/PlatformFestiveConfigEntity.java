package io.github.pinpols.batch.console.domain.ops.entity;

import java.time.Instant;

import lombok.Data;

/** 平台全站节日氛围总开关单例实体，映射 {@code batch.console_festive_config}。 */
@Data
public class PlatformFestiveConfigEntity {

    private Integer id;
    private boolean enabled;
    private String updatedBy;
    private Instant updatedAt;
}
