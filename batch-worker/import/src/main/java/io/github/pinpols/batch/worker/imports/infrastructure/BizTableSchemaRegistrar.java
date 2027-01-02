package io.github.pinpols.batch.worker.imports.infrastructure;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.mapper.BizTableSchemaMapper;
import io.github.pinpols.batch.worker.imports.config.BizTableSchemaRegistryProperties;

/**
 * Import worker 启动时扫自己挂的业务库（{@code biz} schema）把 (table, columns) 清单上报到 {@code
 * batch.biz_table_schema}。当前仓库未接入使用此快照核验 Excel 目标表或列的读取链路。
 *
 * <p>单租户部署下，worker 挂的 biz DS 代表真实的业务库；多租户 / 分库部署须扩展本类支持多 schema_name。
 */
@Slf4j
@Component
public class BizTableSchemaRegistrar {

    private static final String TARGET_SCHEMA = "biz";

    private final DataSource bizDataSource;
    private final BizTableSchemaMapper mapper;
    private final ObjectMapper objectMapper;
    private final PlatformTransactionManager transactionManager;
    private final BizTableSchemaRegistryProperties properties;

    public BizTableSchemaRegistrar(
            @Qualifier("importBusinessDataSource") DataSource bizDataSource,
            BizTableSchemaMapper mapper,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager) {
        this(bizDataSource, mapper, objectMapper, transactionManager, new BizTableSchemaRegistryProperties());
    }

    @Autowired
    public BizTableSchemaRegistrar(
            @Qualifier("importBusinessDataSource") DataSource bizDataSource,
            BizTableSchemaMapper mapper,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager,
            BizTableSchemaRegistryProperties properties) {
        this.bizDataSource = bizDataSource;
        this.mapper = mapper;
        this.objectMapper = objectMapper;
        this.transactionManager = transactionManager;
        this.properties = Objects.requireNonNullElseGet(properties, BizTableSchemaRegistryProperties::new);
    }

    /** biz 元数据快照单元:一张表 + 其列定义 JSON。 */
    private record TableColumns(String schema, String table, String columnsJson) {}

    /** 元数据读取结果：区分目标 schema 是否可见与实际读取到的表集合。 */
    private record MetadataSnapshot(boolean schemaVisible, List<TableColumns> tables) {}

    // P1-6: @EventListener 上原挂 @Transactional(REQUIRES_NEW) 违反 docs/agent-baseline.md
    // #4(@Transactional
    // 只放
    // Service 公共方法),且 EventListener 无外层事务时 REQUIRES_NEW≈REQUIRED 纯属误用。改为先在事务外只读
    // 收集 biz 元数据快照,再用 TransactionTemplate 显式包裹 deleteAll + N 条 upsertEntry 原子覆盖写
    // (对齐 AbstractStepBeanRegistrar 的合规范式)。
    @EventListener(ApplicationReadyEvent.class)
    public void registerOnStartup() {
        MetadataSnapshot snapshot;
        try {
            snapshot = readMetadataSnapshot();
        } catch (Exception ex) {
            // 读取失败时不刷新，保留此前快照；不能据此判断业务库当前结构。
            log.error("biz_table_schema snapshot failed while reading business metadata", ex);
            return;
        }
        if (!snapshot.schemaVisible()) {
            log.warn(
                    "biz_table_schema snapshot skipped: schema={} is not visible in database metadata; "
                            + "preserving previous snapshot",
                    TARGET_SCHEMA);
            return;
        }
        List<TableColumns> tables = snapshot.tables();
        if (EmptyValues.isEmpty(tables) && !properties.isAllowEmptySnapshotReplace()) {
            log.warn(
                    "biz_table_schema snapshot skipped: schema={} returned 0 tables and "
                            + "batch.worker.import.schema-registry.allow-empty-snapshot-replace=false; "
                            + "preserving previous snapshot",
                    TARGET_SCHEMA);
            return;
        }
        try {
            TransactionTemplate transaction = new TransactionTemplate(transactionManager);
            transaction.executeWithoutResult(status -> {
                mapper.deleteAll();
                for (TableColumns tc : tables) {
                    mapper.upsertEntry(tc.schema(), tc.table(), tc.columnsJson());
                }
            });
            if (EmptyValues.isEmpty(tables)) {
                log.info(
                        "biz_table_schema snapshot cleared: schema={} returned 0 tables with "
                                + "allowEmptySnapshotReplace=true",
                        TARGET_SCHEMA);
            } else {
                log.info("biz_table_schema snapshot refreshed: schema={}, tables={}", TARGET_SCHEMA, tables.size());
            }
        } catch (Exception ex) {
            log.error("biz_table_schema snapshot failed while writing registry", ex);
        }
    }

    private MetadataSnapshot readMetadataSnapshot() throws SQLException, JsonProcessingException {
        try (Connection conn = bizDataSource.getConnection()) {
            DatabaseMetaData md = conn.getMetaData();
            if (!isSchemaVisible(md, TARGET_SCHEMA)) {
                return new MetadataSnapshot(false, List.of());
            }
            List<TableColumns> snapshot = new ArrayList<>();
            try (ResultSet tables = md.getTables(null, TARGET_SCHEMA, "%", new String[] {"TABLE"})) {
                if (tables != null) {
                    while (tables.next()) {
                        snapshot.add(readTableColumns(md, tables));
                    }
                }
            }
            return new MetadataSnapshot(true, snapshot);
        }
    }

    private boolean isSchemaVisible(DatabaseMetaData md, String targetSchema) throws SQLException {
        try (ResultSet schemas = md.getSchemas(null, targetSchema)) {
            if (schemas == null) {
                return false;
            }
            while (schemas.next()) {
                if (targetSchema.equals(schemas.getString("TABLE_SCHEM"))) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 读取一张表的列定义并序列化为 JSON；列循环的结果集在本方法内关闭。 */
    private TableColumns readTableColumns(DatabaseMetaData md, ResultSet tables)
            throws SQLException, JsonProcessingException {
        String schema = tables.getString("TABLE_SCHEM");
        String table = tables.getString("TABLE_NAME");
        List<Map<String, Object>> cols = new ArrayList<>();
        try (ResultSet colsRs = md.getColumns(null, schema, table, "%")) {
            while (colsRs.next()) {
                Map<String, Object> col = new LinkedHashMap<>();
                col.put("name", colsRs.getString("COLUMN_NAME"));
                col.put("type", colsRs.getString("TYPE_NAME"));
                String nullableText = colsRs.getString("IS_NULLABLE");
                boolean nullable = "YES".equalsIgnoreCase(nullableText);
                col.put("nullable", nullable);
                cols.add(col);
            }
        }
        String columnsJson = objectMapper.writeValueAsString(cols);
        return new TableColumns(schema, table, columnsJson);
    }
}
