package io.github.pinpols.batch.worker.imports.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/** {@code batch.biz_table_schema} 启动快照登记配置。 */
@Data
@ConfigurationProperties(prefix = "batch.worker.import.schema-registry")
public class BizTableSchemaRegistryProperties {

    /**
     * 目标业务 schema 可见但返回 0 张表时，是否允许执行 {@code deleteAll()} 清空历史快照。
     *
     * <p>默认 {@code false}：防止权限缺失、配置误指空库或元数据不可见导致静默擦除既有登记快照； 仅在明确确认业务库合法为空且需要清空登记时显式开启。
     */
    private boolean allowEmptySnapshotReplace = false;
}
