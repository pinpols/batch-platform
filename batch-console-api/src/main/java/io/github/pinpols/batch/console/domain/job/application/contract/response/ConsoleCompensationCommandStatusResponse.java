package io.github.pinpols.batch.console.domain.job.application.contract.response;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 补偿/重跑命令状态回执响应（按 commandNo 查询受理状态与新生成的作业实例）。
 */
public record ConsoleCompensationCommandStatusResponse(
        String commandNo,
        String tenantId,
        String compensationType,
        String commandStatus,
        String jobCode,
        LocalDate bizDate,
        Long newJobInstanceId,
        String newInstanceNo,
        String traceId,
        String errorCode,
        String errorMessage,
        Instant createdAt,
        Instant finishedAt) {}
