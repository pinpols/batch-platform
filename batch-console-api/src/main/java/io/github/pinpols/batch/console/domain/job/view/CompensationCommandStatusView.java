package io.github.pinpols.batch.console.domain.job.view;

import java.time.Instant;
import java.time.LocalDate;

import lombok.Data;

/**
 * {@code batch.compensation_command} 只读状态视图（用于重跑/补偿回执状态与新实例定位）。
 */
@Data
public class CompensationCommandStatusView {

    private String commandNo;
    private String tenantId;
    private String compensationType;
    private String commandStatus;
    private String jobCode;
    private LocalDate bizDate;
    private Long relatedJobInstanceId;
    private String relatedInstanceNo;
    private String traceId;
    private String resultSummary;
    private String errorCode;
    private String errorMessage;
    private Instant createdAt;
    private Instant finishedAt;
}
