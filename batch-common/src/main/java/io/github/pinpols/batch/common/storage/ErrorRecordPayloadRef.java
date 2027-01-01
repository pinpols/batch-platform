package io.github.pinpols.batch.common.storage;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * 显式存储在 {@code batch.file_error_record} 独立列中的坏行外移指针元数据。
 *
 * <p>仅当数据库列 {@code payload_storage_mode = 'OBJECT_STORE'} 时才构造本指针；严禁从用户业务 {@code raw_record}
 * JSON 中做带内鸭子类型解析。
 */
public record ErrorRecordPayloadRef(String storageMode, String objectKey, long byteLength, String sha256) {

    public static final String STORAGE_MODE_INLINE = "INLINE";
    public static final String STORAGE_MODE_OBJECT_STORE = "OBJECT_STORE";

    public static boolean isExternalized(String storageMode) {
        return STORAGE_MODE_OBJECT_STORE.equals(storageMode);
    }

    public static ErrorRecordPayloadRef fromColumns(
            String storageMode, String objectKey, Long byteLength, String sha256) {
        if (!isExternalized(storageMode)) {
            return null;
        }
        if (EmptyValues.isBlank(objectKey) || byteLength == null || byteLength < 0L || EmptyValues.isBlank(sha256)) {
            throw new ErrorRecordPayloadUnavailableException(
                    "Externalized error record metadata columns are incomplete");
        }
        return new ErrorRecordPayloadRef(STORAGE_MODE_OBJECT_STORE, objectKey, byteLength, sha256);
    }
}
