package io.github.pinpols.batch.worker.imports.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/**
 * Phase 2.2：坏行大字段（{@code file_error_record.raw_record}）外移到对象存储的开关配置。
 *
 * <p>默认关闭，未验收前保持原内联路径兼容。
 */
@Data
@ConfigurationProperties(prefix = "batch.worker.import.error-payload")
public class ImportErrorPayloadProperties {

    /** 是否将脱敏后的坏行 raw_record 外移到对象存储，仅在 PG 保留可查询索引与校验指针。 */
    private boolean externalizeRawRecord = false;
}
