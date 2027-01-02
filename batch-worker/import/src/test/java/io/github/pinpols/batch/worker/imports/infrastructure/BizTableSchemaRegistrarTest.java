package io.github.pinpols.batch.worker.imports.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.worker.core.mapper.BizTableSchemaMapper;
import io.github.pinpols.batch.worker.imports.config.BizTableSchemaRegistryProperties;

/** {@link BizTableSchemaRegistrar} 单元测试：覆盖正常替换、零表保护、权限/不可见与读取异常、以及中途写入失败回滚。 */
@DisplayName("业务库表结构登记单测：正常替换、零表保护、权限缺失与中途失败回滚")
class BizTableSchemaRegistrarTest {

    private DataSource dataSource;
    private Connection connection;
    private DatabaseMetaData metaData;
    private BizTableSchemaMapper mapper;
    private RecordingTransactionManager transactionManager;
    private BizTableSchemaRegistryProperties properties;
    private BizTableSchemaRegistrar registrar;

    @BeforeEach
    void setUp() throws SQLException {
        dataSource = mock(DataSource.class);
        connection = mock(Connection.class);
        metaData = mock(DatabaseMetaData.class);
        mapper = mock(BizTableSchemaMapper.class);
        transactionManager = new RecordingTransactionManager();
        properties = new BizTableSchemaRegistryProperties();
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metaData);
        registrar = new BizTableSchemaRegistrar(dataSource, mapper, new ObjectMapper(), transactionManager, properties);
    }

    @Test
    @DisplayName("schema 可见且读取到表与列后，事务内先清空再逐表写入并提交")
    void shouldReplaceSnapshot_whenMetadataReadSucceeds() throws Exception {
        stubVisibleBizSchema();
        stubTwoBizTables();

        registrar.registerOnStartup();

        InOrder order = inOrder(mapper);
        order.verify(mapper).deleteAll();
        order.verify(mapper).upsertEntry("biz", "t_a", "[{\"name\":\"id\",\"type\":\"int8\",\"nullable\":false}]");
        order.verify(mapper).upsertEntry("biz", "t_b", "[]");
        assertThat(transactionManager.commitCount).isEqualTo(1);
        assertThat(transactionManager.rollbackCount).isZero();
    }

    @Test
    @DisplayName("默认配置下 schema 可见但返回 0 张表时，保留旧快照不执行 deleteAll")
    void shouldPreserveSnapshot_whenZeroTablesReturnedByDefault() throws Exception {
        stubVisibleBizSchema();
        ResultSet emptyTables = mock(ResultSet.class);
        when(emptyTables.next()).thenReturn(false);
        when(metaData.getTables(any(), eq("biz"), eq("%"), any())).thenReturn(emptyTables);

        registrar.registerOnStartup();

        verify(mapper, never()).deleteAll();
        verify(mapper, never()).upsertEntry(anyString(), anyString(), anyString());
        assertThat(transactionManager.commitCount).isZero();
        assertThat(transactionManager.rollbackCount).isZero();
    }

    @Test
    @DisplayName("显式开启允许空快照替换且 schema 可见时，返回 0 张表允许清空旧快照")
    void shouldClearSnapshot_whenZeroTablesReturnedAndExplicitlyAllowed() throws Exception {
        properties.setAllowEmptySnapshotReplace(true);
        stubVisibleBizSchema();
        ResultSet emptyTables = mock(ResultSet.class);
        when(emptyTables.next()).thenReturn(false);
        when(metaData.getTables(any(), eq("biz"), eq("%"), any())).thenReturn(emptyTables);

        registrar.registerOnStartup();

        verify(mapper).deleteAll();
        verify(mapper, never()).upsertEntry(anyString(), anyString(), anyString());
        assertThat(transactionManager.commitCount).isEqualTo(1);
        assertThat(transactionManager.rollbackCount).isZero();
    }

    @Test
    @DisplayName("目标 schema 在元数据中不可见时（即使开启空快照替换），保留旧快照不清空")
    void shouldPreserveSnapshot_whenBizSchemaNotVisibleEvenIfEmptyReplaceAllowed() throws Exception {
        properties.setAllowEmptySnapshotReplace(true);
        ResultSet schemas = mock(ResultSet.class);
        when(schemas.next()).thenReturn(false);
        when(metaData.getSchemas(any(), eq("biz"))).thenReturn(schemas);

        registrar.registerOnStartup();

        verify(metaData, never()).getTables(any(), anyString(), anyString(), any());
        verify(mapper, never()).deleteAll();
        verify(mapper, never()).upsertEntry(anyString(), anyString(), anyString());
        assertThat(transactionManager.commitCount).isZero();
    }

    @Test
    @DisplayName("缺少权限或元数据查询抛出 SQLException 时，保留已有快照")
    void shouldKeepSnapshot_whenMetadataReadFailsOrPermissionDenied() throws Exception {
        when(metaData.getSchemas(any(), eq("biz")))
                .thenThrow(new SQLException("permission denied for schema biz", "42501"));

        registrar.registerOnStartup();

        verify(mapper, never()).deleteAll();
        verify(mapper, never()).upsertEntry(anyString(), anyString(), anyString());
        assertThat(transactionManager.commitCount).isZero();
        assertThat(transactionManager.rollbackCount).isZero();
    }

    @Test
    @DisplayName("列元数据读取异常时，保留已有快照")
    void shouldKeepSnapshot_whenReadingTableColumnsFails() throws Exception {
        stubVisibleBizSchema();
        ResultSet tables = mock(ResultSet.class);
        when(tables.next()).thenReturn(true, false);
        when(tables.getString("TABLE_SCHEM")).thenReturn("biz");
        when(tables.getString("TABLE_NAME")).thenReturn("t_a");
        when(metaData.getTables(any(), eq("biz"), eq("%"), any())).thenReturn(tables);
        when(metaData.getColumns(any(), eq("biz"), eq("t_a"), eq("%"))).thenThrow(new SQLException("boom"));

        registrar.registerOnStartup();

        verify(mapper, never()).deleteAll();
        verify(mapper, never()).upsertEntry(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("deleteAll 后写入第二张表失败时，触发事务回滚且不向外抛异常")
    void shouldRollbackTransaction_whenMidWriteUpsertFails() throws Exception {
        stubVisibleBizSchema();
        stubTwoBizTables();
        doThrow(new IllegalStateException("db down during second upsert"))
                .when(mapper)
                .upsertEntry(eq("biz"), eq("t_b"), anyString());

        registrar.registerOnStartup();

        InOrder order = inOrder(mapper);
        order.verify(mapper).deleteAll();
        order.verify(mapper).upsertEntry("biz", "t_a", "[{\"name\":\"id\",\"type\":\"int8\",\"nullable\":false}]");
        order.verify(mapper).upsertEntry("biz", "t_b", "[]");
        assertThat(transactionManager.commitCount).isZero();
        assertThat(transactionManager.rollbackCount).isEqualTo(1);
    }

    private void stubVisibleBizSchema() throws SQLException {
        ResultSet schemas = mock(ResultSet.class);
        when(schemas.next()).thenReturn(true, false);
        when(schemas.getString("TABLE_SCHEM")).thenReturn("biz");
        when(metaData.getSchemas(any(), eq("biz"))).thenReturn(schemas);
    }

    private void stubTwoBizTables() throws SQLException {
        ResultSet tables = mock(ResultSet.class);
        when(tables.next()).thenReturn(true, true, false);
        when(tables.getString("TABLE_SCHEM")).thenReturn("biz");
        when(tables.getString("TABLE_NAME")).thenReturn("t_a", "t_b");
        when(metaData.getTables(any(), eq("biz"), eq("%"), any())).thenReturn(tables);
        ResultSet colsA = mock(ResultSet.class);
        when(colsA.next()).thenReturn(true, false);
        when(colsA.getString("COLUMN_NAME")).thenReturn("id");
        when(colsA.getString("TYPE_NAME")).thenReturn("int8");
        when(colsA.getString("IS_NULLABLE")).thenReturn("NO");
        ResultSet colsB = mock(ResultSet.class);
        when(colsB.next()).thenReturn(false);
        when(metaData.getColumns(any(), eq("biz"), eq("t_a"), eq("%"))).thenReturn(colsA);
        when(metaData.getColumns(any(), eq("biz"), eq("t_b"), eq("%"))).thenReturn(colsB);
    }

    private static final class RecordingTransactionManager extends AbstractPlatformTransactionManager {

        private int commitCount;
        private int rollbackCount;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            // 单元测试空实现
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            commitCount++;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rollbackCount++;
        }
    }
}
