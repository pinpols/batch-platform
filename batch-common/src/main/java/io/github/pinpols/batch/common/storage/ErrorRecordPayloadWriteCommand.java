package io.github.pinpols.batch.common.storage;

/** 坏行大字段外移写入命令对象（封装写入身份、脱敏载荷与脱敏标记）。 */
public record ErrorRecordPayloadWriteCommand(
        String tenantId,
        Long fileId,
        Long pipelineInstanceId,
        Long recordNo,
        String maskedPayloadJson,
        boolean masked) {}
