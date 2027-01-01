package io.github.pinpols.batch.common.storage;

/**
 * 外移到对象存储的坏行明细不可读、缺失或校验摘要不匹配时抛出的显式异常。
 *
 * <p>调用方严禁捕获后返回空字符串或假空结果。
 */
public class ErrorRecordPayloadUnavailableException extends IllegalStateException {

    public ErrorRecordPayloadUnavailableException(String message) {
        super(message);
    }

    public ErrorRecordPayloadUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
