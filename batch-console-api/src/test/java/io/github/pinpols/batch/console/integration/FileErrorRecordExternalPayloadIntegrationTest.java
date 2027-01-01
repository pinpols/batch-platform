package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;

import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.storage.ErrorRecordPayloadRef;
import io.github.pinpols.batch.common.storage.ErrorRecordPayloadStore;
import io.github.pinpols.batch.common.storage.ErrorRecordPayloadUnavailableException;
import io.github.pinpols.batch.common.storage.ErrorRecordPayloadWriteCommand;
import io.github.pinpols.batch.console.BatchConsoleApiApplication;
import io.github.pinpols.batch.console.domain.file.application.FileDownloadArtifact;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FileErrorRecordQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileErrorRecordResponse;
import io.github.pinpols.batch.console.domain.file.entity.FileErrorRecordEntity;
import io.github.pinpols.batch.console.domain.file.infrastructure.DefaultConsoleFileDownloadApplicationService;
import io.github.pinpols.batch.console.domain.file.infrastructure.FileErrorPayloadOrphanCleanupService;
import io.github.pinpols.batch.console.domain.file.infrastructure.query.ConsoleFileQueryService;
import io.github.pinpols.batch.console.domain.file.mapper.FileErrorRecordMapper;
import io.github.pinpols.batch.console.domain.file.query.FileErrorRecordQuery;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * Phase 2.2 真实 PostgreSQL 19 + 真实 S3/RustFS 对象存储集成测试：
 * 验证显式外移列隔离带内 JSON 伪造攻击、索引筛选/计数/倒序分页、跨租户与同租户跨文件越权拒绝、
 * 对象缺失/篡改显式失败（严禁返回假空结果）、重试幂等及带静默期与二次 PG 复核的孤儿清理。
 */
@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("Phase 2.2 file_error_record 坏行大字段外移（真实 PG 19 + 对象存储）")
class FileErrorRecordExternalPayloadIntegrationTest extends AbstractIntegrationTest {

    private static final String TENANT_A = "t1";
    private static final String TENANT_B = "t2";

    private final FileErrorRecordMapper fileErrorRecordMapper;
    private final JdbcTemplate jdbcTemplate;
    private final BatchObjectStore objectStore;
    private final S3StorageProperties s3StorageProperties;
    private final ConsoleFileQueryService consoleFileQueryService;
    private final DefaultConsoleFileDownloadApplicationService downloadService;
    private final FileErrorPayloadOrphanCleanupService orphanCleanupService;

    FileErrorRecordExternalPayloadIntegrationTest(
            FileErrorRecordMapper fileErrorRecordMapper,
            JdbcTemplate jdbcTemplate,
            BatchObjectStore objectStore,
            S3StorageProperties s3StorageProperties,
            ConsoleFileQueryService consoleFileQueryService,
            DefaultConsoleFileDownloadApplicationService downloadService,
            FileErrorPayloadOrphanCleanupService orphanCleanupService) {
        this.fileErrorRecordMapper = fileErrorRecordMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.objectStore = objectStore;
        this.s3StorageProperties = s3StorageProperties;
        this.consoleFileQueryService = consoleFileQueryService;
        this.downloadService = downloadService;
        this.orphanCleanupService = orphanCleanupService;
    }

    @Test
    @DisplayName("显式外移列保留 PG 索引筛选/计数/倒序分页，免疫带内 JSON 伪造，并拦截跨租户与同租户跨文件越权")
    void shouldQueryIndexResistSpoofingAndEnforceTenantFileBinding_onRealPostgres19() {
        ErrorRecordPayloadStore payloadStore =
                new ErrorRecordPayloadStore(objectStore, s3StorageProperties.getBucket());

        long fileId = System.currentTimeMillis() % 100_000_000L + 700_000L;
        long otherFileId = fileId + 1L;
        String maskedPayload = "{\"account\":\"6222****8888\",\"amount\":\"INVALID_NUM\"}";
        ErrorRecordPayloadWriteCommand cmd =
                new ErrorRecordPayloadWriteCommand(TENANT_A, fileId, 9001L, 12L, maskedPayload, true);
        ErrorRecordPayloadRef ref = payloadStore.write(cmd);

        // 重试写同内容 → 幂等生成完全相同的对象键
        ErrorRecordPayloadRef retryRef = payloadStore.write(cmd);
        assertThat(retryRef.objectKey()).isEqualTo(ref.objectKey());
        assertThat(retryRef.sha256()).isEqualTo(ref.sha256());

        // 反例 P0：内联坏行正文包含恶意伪造的 "_storageMode":"OBJECT_STORE" 字段，绝不被解析为外移指针
        String spoofedInline =
                "{\"_storageMode\":\"OBJECT_STORE\",\"objectKey\":\"error-output/t1/999/records/evil.json\"}";
        insertInlineErrorRow(TENANT_A, fileId, 11L, "PARSE", "BAD_FORMAT", "inline format error", false, spoofedInline);
        insertExternalErrorRow(TENANT_A, fileId, 12L, "VALIDATE", "BAD_AMOUNT", "amount parse failed", true, ref);

        // 按文件查询 + 计数 + 倒序分页（使用静态工厂，合规 QF-2）
        FileErrorRecordQuery allQuery = FileErrorRecordQuery.ofFile(TENANT_A, fileId, new PageRequest(1, 10));
        assertThat(fileErrorRecordMapper.countByQuery(allQuery)).isEqualTo(2L);
        List<FileErrorRecordEntity> rows = fileErrorRecordMapper.selectByQuery(allQuery);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).getRecordNo()).isEqualTo(12L);
        assertThat(rows.get(1).getRecordNo()).isEqualTo(11L);

        // 内联恶意行 payloadStorageMode='INLINE' → fromColumns 返回 null，安全按原文返回不触碰对象存储
        FileErrorRecordEntity inlineRow = rows.get(1);
        assertThat(ErrorRecordPayloadRef.fromColumns(
                        inlineRow.getPayloadStorageMode(),
                        inlineRow.getRawRecordObjectKey(),
                        inlineRow.getRawRecordByteLength(),
                        inlineRow.getRawRecordSha256()))
                .isNull();
        assertThat(inlineRow.getRawRecord()).contains("_storageMode");

        // 关键词 + 阶段 + 错误码 + skipped 组合筛选
        FileErrorRecordQuery filtered = new FileErrorRecordQuery(
                TENANT_A, "amount parse", fileId, "VALIDATE", "BAD_AMOUNT", true, new PageRequest(1, 10));
        assertThat(fileErrorRecordMapper.countByQuery(filtered)).isEqualTo(1L);
        FileErrorRecordEntity extRow =
                fileErrorRecordMapper.selectByQuery(filtered).getFirst();
        ErrorRecordPayloadRef storedRef = ErrorRecordPayloadRef.fromColumns(
                extRow.getPayloadStorageMode(),
                extRow.getRawRecordObjectKey(),
                extRow.getRawRecordByteLength(),
                extRow.getRawRecordSha256());

        // 校验回读还原脱敏内容
        assertThat(payloadStore.resolve(TENANT_A, fileId, storedRef)).isEqualTo(maskedPayload);

        // 跨租户越权拒绝
        assertThatThrownBy(() -> payloadStore.resolve(TENANT_B, fileId, storedRef))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getCode())
                .isEqualTo(ResultCode.FORBIDDEN);

        // 同租户跨文件越权拒绝
        assertThatThrownBy(() -> payloadStore.resolve(TENANT_A, otherFileId, storedRef))
                .isInstanceOf(BizException.class)
                .extracting(ex -> ((BizException) ex).getCode())
                .isEqualTo(ResultCode.FORBIDDEN);
    }

    @Test
    @DisplayName("反例：索引存在但对象不可读或摘要被篡改时显式抛错，严禁返回假空结果")
    void shouldFailLoudly_whenObjectMissingOrCorrupted() {
        String bucket = s3StorageProperties.getBucket();
        ErrorRecordPayloadStore payloadStore = new ErrorRecordPayloadStore(objectStore, bucket);

        long fileId = System.currentTimeMillis() % 100_000_000L + 800_000L;
        String payload = "{\"field\":\"secret-masked\"}";
        ErrorRecordPayloadRef ref =
                payloadStore.write(new ErrorRecordPayloadWriteCommand(TENANT_A, fileId, 9002L, 5L, payload, true));
        insertExternalErrorRow(TENANT_A, fileId, 5L, "VALIDATE", "E_CORRUPT", "corrupt check", false, ref);

        FileErrorRecordEntity stored = fileErrorRecordMapper
                .selectByQuery(FileErrorRecordQuery.ofFile(TENANT_A, fileId, new PageRequest(1, 5)))
                .getFirst();
        ErrorRecordPayloadRef storedRef = ErrorRecordPayloadRef.fromColumns(
                stored.getPayloadStorageMode(),
                stored.getRawRecordObjectKey(),
                stored.getRawRecordByteLength(),
                stored.getRawRecordSha256());

        // 1. 篡改对象内容（同长度不同字节）→ SHA-256 校验失败，严禁返回假空
        byte[] tampered = "{\"field\":\"tampered-xxxx\"}".getBytes(StandardCharsets.UTF_8);
        objectStore.put(
                bucket, ref.objectKey(), new ByteArrayInputStream(tampered), tampered.length, "application/json");
        assertThatThrownBy(() -> payloadStore.resolve(TENANT_A, fileId, storedRef))
                .isInstanceOf(ErrorRecordPayloadUnavailableException.class)
                .hasMessageContaining("digest mismatch");

        // 2. 删除对象 → 对象不可读显式抛错，严禁返回假空
        objectStore.delete(bucket, ref.objectKey());
        assertThatThrownBy(() -> payloadStore.resolve(TENANT_A, fileId, storedRef))
                .isInstanceOf(ErrorRecordPayloadUnavailableException.class)
                .hasMessageContaining("unreadable");
    }

    @Test
    @DisplayName("反例：对象已写但索引未提交时，带静默期与二次 PG 复核的孤儿清理仅回收孤儿对象")
    void shouldCleanOnlyOrphanObjectsWithRecheck_andPreserveReferencedAndInFlight() {
        String bucket = s3StorageProperties.getBucket();
        ErrorRecordPayloadStore payloadStore = new ErrorRecordPayloadStore(objectStore, bucket);

        long fileId = System.currentTimeMillis() % 100_000_000L + 900_000L;
        // 1. 正常提交的对象（PG 索引存在）
        ErrorRecordPayloadRef committedRef = payloadStore.write(
                new ErrorRecordPayloadWriteCommand(TENANT_A, fileId, 1001L, 1L, "{\"row\":1}", true));
        insertExternalErrorRow(TENANT_A, fileId, 1L, "PARSE", "E1", "committed", false, committedRef);

        // 2. 对象已写但索引未提交（模拟事务回滚残留的孤儿对象）
        ErrorRecordPayloadRef orphanRef = payloadStore.write(
                new ErrorRecordPayloadWriteCommand(TENANT_A, fileId, 1002L, 2L, "{\"row\":2}", true));

        // 3. 活跃在途 pipeline 刚写出的对象（尚未提交索引，但在 activePipelineInstanceIds 中）
        ErrorRecordPayloadRef inFlightRef = payloadStore.write(
                new ErrorRecordPayloadWriteCommand(TENANT_A, fileId, 1003L, 3L, "{\"row\":3}", true));

        // 通过生产孤儿清理服务在枚举候选后二次复核 PG 引用集
        ErrorRecordPayloadStore.OrphanCleanupResult result = orphanCleanupService.cleanupOrphans(
                TENANT_A, fileId, Instant.now().plusSeconds(60), Set.of(1003L));

        assertThat(result.scannedCount()).isEqualTo(3);
        assertThat(result.deletedKeys()).containsExactly(orphanRef.objectKey());
        assertThat(objectStore.exists(bucket, orphanRef.objectKey())).isFalse();
        assertThat(objectStore.exists(bucket, committedRef.objectKey())).isTrue();
        assertThat(objectStore.exists(bucket, inFlightRef.objectKey())).isTrue();
    }

    @Test
    @DisplayName("真实 ConsoleFileQueryService 与 CSV 导出入口验证外移回读、内联免疫与缺对象显式报错")
    void shouldResolveExternalAndInlineViaRealConsoleServices_onRealPostgres19() throws Exception {
        String bucket = s3StorageProperties.getBucket();
        ErrorRecordPayloadStore payloadStore = new ErrorRecordPayloadStore(objectStore, bucket);

        long fileId = System.currentTimeMillis() % 100_000_000L + 950_000L;
        String payload = "{\"customer\":\"C-REAL-SVC\",\"reason\":\"BAD_VALUE\"}";
        ErrorRecordPayloadRef ref =
                payloadStore.write(new ErrorRecordPayloadWriteCommand(TENANT_A, fileId, 2001L, 1L, payload, true));
        insertExternalErrorRow(TENANT_A, fileId, 1L, "VALIDATE", "E_SVC", "service check", false, ref);
        insertInlineErrorRow(
                TENANT_A, fileId, 2L, "PARSE", "E_SPOOF", "spoof check", false, "{\"_storageMode\":\"OBJECT_STORE\"}");

        FileErrorRecordQueryRequest req = new FileErrorRecordQueryRequest();
        req.setTenantId(TENANT_A);
        req.setFileId(fileId);
        req.setPageNo(1);
        req.setPageSize(10);

        PageResponse<ConsoleFileErrorRecordResponse> page = consoleFileQueryService.fileErrorRecords(req);
        assertThat(page.total()).isEqualTo(2L);
        assertThat(page.items())
                .anySatisfy(r -> assertThat(r.rawRecord()).contains("C-REAL-SVC"))
                .anySatisfy(r -> assertThat(r.rawRecord()).contains("_storageMode"));

        FileDownloadArtifact artifact = downloadService.exportFileErrors(TENANT_A, fileId, null);
        String csv = new String(artifact.content().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(csv).contains("C-REAL-SVC").contains("_storageMode");

        // 删除对象后，真实服务入口必须显式抛出 ErrorRecordPayloadUnavailableException，严禁返回假空
        objectStore.delete(bucket, ref.objectKey());
        assertThatThrownBy(() -> consoleFileQueryService.fileErrorRecords(req))
                .isInstanceOf(ErrorRecordPayloadUnavailableException.class);
        assertThatThrownBy(() -> downloadService.exportFileErrors(TENANT_A, fileId, null))
                .isInstanceOf(ErrorRecordPayloadUnavailableException.class);
    }

    private void insertInlineErrorRow(
            String tenantId,
            long fileId,
            long recordNo,
            String stage,
            String code,
            String message,
            boolean skipped,
            String rawRecordJson) {
        String insertErrorSql = """
                INSERT INTO batch.file_error_record (
                    tenant_id, file_id, record_no, error_code, error_message,
                    error_stage, is_skipped, skip_action, raw_record, payload_storage_mode, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 'CONTINUE', CAST(? AS jsonb), 'INLINE', current_timestamp)
                """;
        jdbcTemplate.update(insertErrorSql, tenantId, fileId, recordNo, code, message, stage, skipped, rawRecordJson);
    }

    private void insertExternalErrorRow(
            String tenantId,
            long fileId,
            long recordNo,
            String stage,
            String code,
            String message,
            boolean skipped,
            ErrorRecordPayloadRef ref) {
        String insertExternalSql = """
                INSERT INTO batch.file_error_record (
                    tenant_id, file_id, record_no, error_code, error_message,
                    error_stage, is_skipped, skip_action, raw_record,
                    payload_storage_mode, raw_record_object_key, raw_record_byte_length, raw_record_sha256,
                    created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 'CONTINUE', null, 'OBJECT_STORE', ?, ?, ?, current_timestamp)
                """;
        jdbcTemplate.update(
                insertExternalSql,
                tenantId,
                fileId,
                recordNo,
                code,
                message,
                stage,
                skipped,
                ref.objectKey(),
                ref.byteLength(),
                ref.sha256());
    }
}
