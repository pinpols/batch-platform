package io.github.pinpols.batch.common.storage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import io.github.pinpols.batch.common.constants.BatchFileConstants;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.security.CryptoAlgorithms;
import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 坏行大字段外移存储、校验回读与孤儿对象清理（Phase 2.2）。
 *
 * <p>对象路径强绑定租户与文件：{@code error-output/<tenantId>/<fileId>/records/<pipelineInstanceId>-<recordNo>-<sha256Prefix>.json}。
 *
 * <p>硬契约：
 * <ol>
 *   <li>写入前必须完成脱敏与统一 JSON 序列化，且必须先获得 {@link BatchObjectStore#put} 成功回执再写 DB 索引；</li>
 *   <li>回读仅由显式数据库列 {@code payload_storage_mode='OBJECT_STORE'} 驱动，强制校验 {@code (tenantId, fileId)} 前缀、
 *       字节长度与 SHA-256；对象缺失/不可读/篡改一律抛 {@link ErrorRecordPayloadUnavailableException}，严禁返回假空结果；</li>
 *   <li>孤儿清理遵循「静默期过滤 + 枚举候选对象 → 二次重查 PG 引用集」顺序，杜绝并发提交窗口误删。</li>
 * </ol>
 */
public class ErrorRecordPayloadStore {

    private static final String CONTENT_TYPE_JSON = "application/json";
    private static final String RECORDS_SEGMENT = "/records/";
    private static final int LIST_PAGE_SIZE = 500;

    private final BatchObjectStore objectStore;
    private final String defaultBucket;

    public ErrorRecordPayloadStore(BatchObjectStore objectStore, String defaultBucket) {
        this.objectStore = objectStore;
        this.defaultBucket = defaultBucket;
    }

    public ErrorRecordPayloadRef write(ErrorRecordPayloadWriteCommand command) {
        if (command == null || EmptyValues.isBlank(command.tenantId()) || command.fileId() == null) {
            throw new IllegalArgumentException("tenantId and fileId are required for externalized error payload");
        }
        String payload = command.maskedPayloadJson() == null ? "null" : command.maskedPayloadJson();
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        String sha256 = sha256Hex(bytes);
        String instancePart = command.pipelineInstanceId() == null ? "0" : String.valueOf(command.pipelineInstanceId());
        String recordPart = command.recordNo() == null ? "0" : String.valueOf(command.recordNo());
        String objectKey = fileRecordsPrefix(command.tenantId(), command.fileId())
                + instancePart
                + "-"
                + recordPart
                + "-"
                + sha256.substring(0, 16)
                + ".json";
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            objectStore.put(defaultBucket, objectKey, in, bytes.length, CONTENT_TYPE_JSON);
        } catch (IOException ex) {
            throw new IllegalStateException("failed to write externalized error record payload", ex);
        }
        return new ErrorRecordPayloadRef(
                ErrorRecordPayloadRef.STORAGE_MODE_OBJECT_STORE, objectKey, bytes.length, sha256);
    }

    public void deleteCompensating(String objectKey) {
        if (EmptyValues.hasText(objectKey)) {
            objectStore.delete(defaultBucket, objectKey);
        }
    }

    public String resolve(String tenantId, Long fileId, ErrorRecordPayloadRef ref) {
        if (ref == null || !ErrorRecordPayloadRef.isExternalized(ref.storageMode())) {
            throw new IllegalArgumentException("Externalized ErrorRecordPayloadRef is required");
        }
        verifyTenantAndFileOwnership(tenantId, fileId, ref.objectKey());
        byte[] bytes;
        try (InputStream in = objectStore.get(defaultBucket, ref.objectKey())) {
            if (in == null) {
                throw new ErrorRecordPayloadUnavailableException(
                        "Externalized error record payload stream is null: key=" + ref.objectKey());
            }
            bytes = in.readAllBytes();
        } catch (ObjectStoreException | IOException ex) {
            throw new ErrorRecordPayloadUnavailableException(
                    "Externalized error record payload unreadable: key=" + ref.objectKey(), ex);
        }
        if (bytes.length != ref.byteLength()) {
            throw new ErrorRecordPayloadUnavailableException("Externalized error record payload length mismatch: key="
                    + ref.objectKey()
                    + ", expected="
                    + ref.byteLength()
                    + ", actual="
                    + bytes.length);
        }
        String actualSha256 = sha256Hex(bytes);
        if (!actualSha256.equalsIgnoreCase(ref.sha256())) {
            throw new ErrorRecordPayloadUnavailableException(
                    "Externalized error record payload digest mismatch: key=" + ref.objectKey());
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * 安全孤儿清理：先收集超过静默期且不属于活跃实例的候选对象，再通过 {@code referencedKeysRecheck}
     * 二次重查 PG 已引用键集，避免「枚举期间在途实例刚好提交并结束 RUNNING」造成的并发误删竞态。
     */
    public OrphanCleanupResult cleanupOrphans(
            String tenantId,
            Long fileId,
            Instant graceCutoff,
            Set<Long> activePipelineInstanceIds,
            Supplier<Set<String>> referencedKeysRecheck) {
        if (EmptyValues.isBlank(tenantId) || fileId == null) {
            return new OrphanCleanupResult(0, List.of());
        }
        String prefix = fileRecordsPrefix(tenantId, fileId);
        Set<Long> safeActiveInstances = activePipelineInstanceIds == null ? Set.of() : activePipelineInstanceIds;

        int scanned = 0;
        List<String> candidates = new ArrayList<>();
        String marker = null;
        while (true) {
            ObjectListing listing = objectStore.list(defaultBucket, prefix, marker, LIST_PAGE_SIZE);
            if (listing == null || EmptyValues.isEmpty(listing.objects())) {
                break;
            }
            for (ObjectSummary item : listing.objects()) {
                scanned++;
                if (graceCutoff != null
                        && item.lastModified() != null
                        && !item.lastModified().isBefore(graceCutoff)) {
                    continue;
                }
                if (belongsToActivePipeline(prefix, item.key(), safeActiveInstances)) {
                    continue;
                }
                candidates.add(item.key());
            }
            marker = listing.nextMarker();
            if (EmptyValues.isBlank(marker)) {
                break;
            }
        }
        if (EmptyValues.isEmpty(candidates)) {
            return new OrphanCleanupResult(scanned, List.of());
        }
        Set<String> referencedAfterList = referencedKeysRecheck == null ? Set.of() : referencedKeysRecheck.get();
        Set<String> safeReferenced = referencedAfterList == null ? Set.of() : referencedAfterList;
        List<String> confirmedOrphans =
                candidates.stream().filter(key -> !safeReferenced.contains(key)).toList();
        if (!EmptyValues.isEmpty(confirmedOrphans)) {
            objectStore.deleteMany(defaultBucket, confirmedOrphans);
        }
        return new OrphanCleanupResult(scanned, confirmedOrphans);
    }

    private static String fileRecordsPrefix(String tenantId, Long fileId) {
        return BatchFileConstants.ERROR_OUTPUT_PREFIX + tenantId + "/" + fileId + RECORDS_SEGMENT;
    }

    private static void verifyTenantAndFileOwnership(String tenantId, Long fileId, String objectKey) {
        if (EmptyValues.isBlank(tenantId)
                || fileId == null
                || EmptyValues.isBlank(objectKey)
                || objectKey.contains("..")) {
            throw BizException.of(
                    ResultCode.FORBIDDEN,
                    ResultCode.FORBIDDEN.detailKey(),
                    "Tenant/file is not authorized to read error record payload key");
        }
        String expectedPrefix = fileRecordsPrefix(tenantId, fileId);
        if (!objectKey.startsWith(expectedPrefix)) {
            throw BizException.of(
                    ResultCode.FORBIDDEN,
                    ResultCode.FORBIDDEN.detailKey(),
                    "Tenant/file is not authorized to read error record payload key");
        }
    }

    private static boolean belongsToActivePipeline(String prefix, String key, Set<Long> activePipelineInstanceIds) {
        if (EmptyValues.isEmpty(activePipelineInstanceIds) || !key.startsWith(prefix)) {
            return false;
        }
        String filename = key.substring(prefix.length());
        int dash = filename.indexOf('-');
        if (dash <= 0) {
            return false;
        }
        try {
            long instanceId = Long.parseLong(filename.substring(0, dash));
            return activePipelineInstanceIds.contains(instanceId);
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance(CryptoAlgorithms.SHA_256);
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    public record OrphanCleanupResult(int scannedCount, List<String> deletedKeys) {}
}
