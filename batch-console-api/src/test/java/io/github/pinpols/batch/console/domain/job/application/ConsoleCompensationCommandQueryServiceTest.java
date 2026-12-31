package io.github.pinpols.batch.console.domain.job.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleCompensationCommandStatusResponse;
import io.github.pinpols.batch.console.domain.job.mapper.CompensationCommandReadMapper;
import io.github.pinpols.batch.console.domain.job.view.CompensationCommandStatusView;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

@ExtendWith(MockitoExtension.class)
@DisplayName("补偿/重跑命令状态只读查询: 回执状态、新实例定位与跨租户隔离")
class ConsoleCompensationCommandQueryServiceTest {

    @Mock
    private CompensationCommandReadMapper mapper;

    @Mock
    private TenantIdResolver tenantGuard;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @DisplayName("成功态返回 relatedJobInstanceId 与 resultSummary 中的 newInstanceNo/newTraceId")
    void shouldReturnNewInstanceFromCompletedRerun() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        var view = new CompensationCommandStatusView();
        view.setCommandNo("CMD-RERUN-001");
        view.setTenantId("ta");
        view.setCompensationType("JOB");
        view.setCommandStatus("SUCCESS");
        view.setJobCode("TA_EXPORT_REPORT");
        view.setBizDate(LocalDate.of(2026, 12, 28));
        view.setRelatedJobInstanceId(23999L);
        view.setTraceId("trace-orig");
        view.setResultSummary(
                "{\"action\":\"JOB_RERUN\",\"newInstanceNo\":\"inst-new-1\",\"newTraceId\":\"trace-new\",\"targetJobInstanceId\":23999}");
        view.setCreatedAt(Instant.parse("2026-12-28T06:00:00Z"));
        view.setFinishedAt(Instant.parse("2026-12-28T06:00:02Z"));
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-RERUN-001")).thenReturn(view);

        ConsoleCompensationCommandStatusResponse response = service.getByCommandNo("ta", "CMD-RERUN-001");

        assertThat(response.commandNo()).isEqualTo("CMD-RERUN-001");
        assertThat(response.commandStatus()).isEqualTo("SUCCESS");
        assertThat(response.newJobInstanceId()).isEqualTo(23999L);
        assertThat(response.newInstanceNo()).isEqualTo("inst-new-1");
        assertThat(response.traceId()).isEqualTo("trace-new");
    }

    @Test
    @DisplayName("relatedJobInstanceId 为空时回退解析 resultSummary.targetJobInstanceId")
    void shouldFallbackToTargetJobInstanceIdInSummary() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant(null)).thenReturn("tb");
        var view = new CompensationCommandStatusView();
        view.setCommandNo("CMD-RERUN-002");
        view.setTenantId("tb");
        view.setCompensationType("JOB");
        view.setCommandStatus("SUCCESS");
        view.setTraceId("trace-cmd");
        view.setResultSummary("{\"targetJobInstanceId\":\"88421\",\"newInstanceNo\":\"inst-88421\"}");
        when(mapper.selectByTenantAndCommandNo("tb", "CMD-RERUN-002")).thenReturn(view);

        ConsoleCompensationCommandStatusResponse response = service.getByCommandNo(null, "CMD-RERUN-002");

        assertThat(response.newJobInstanceId()).isEqualTo(88421L);
        assertThat(response.newInstanceNo()).isEqualTo("inst-88421");
        assertThat(response.traceId()).isEqualTo("trace-cmd");
    }

    @Test
    @DisplayName("resultSummary 为损坏 JSON 时优雅降级不抛 500")
    void shouldDegradeGracefully_whenSummaryMalformed() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        var view = new CompensationCommandStatusView();
        view.setCommandNo("CMD-BAD-JSON");
        view.setTenantId("ta");
        view.setCommandStatus("RUNNING");
        view.setTraceId("trace-running");
        view.setResultSummary("{broken");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-BAD-JSON")).thenReturn(view);

        ConsoleCompensationCommandStatusResponse response = service.getByCommandNo("ta", "CMD-BAD-JSON");

        assertThat(response.commandStatus()).isEqualTo("RUNNING");
        assertThat(response.newJobInstanceId()).isNull();
        assertThat(response.newInstanceNo()).isNull();
        assertThat(response.traceId()).isEqualTo("trace-running");
    }

    @Test
    @DisplayName("命令处于 FAILED 或 RUNNING 时绝不将源实例 relatedJobInstanceId 误报为 newJobInstanceId，并保留跨日 bizDate")
    void shouldNotExposeSourceInstanceIdAsNewJobInstanceId_whenCommandNotSucceeded() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        var failedView = new CompensationCommandStatusView();
        failedView.setCommandNo("CMD-RERUN-FAIL");
        failedView.setTenantId("ta");
        failedView.setCompensationType("JOB");
        failedView.setCommandStatus("FAILED");
        failedView.setJobCode("TA_CROSS_DAY");
        failedView.setBizDate(LocalDate.of(2026, 12, 27));
        failedView.setRelatedJobInstanceId(1001L);
        failedView.setRelatedInstanceNo("INST-OLD-1001");
        failedView.setErrorCode("CONFLICT");
        failedView.setErrorMessage("job disabled");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-RERUN-FAIL")).thenReturn(failedView);

        ConsoleCompensationCommandStatusResponse response = service.getByCommandNo("ta", "CMD-RERUN-FAIL");

        assertThat(response.commandStatus()).isEqualTo("FAILED");
        assertThat(response.jobCode()).isEqualTo("TA_CROSS_DAY");
        assertThat(response.bizDate()).isEqualTo(LocalDate.of(2026, 12, 27));
        assertThat(response.newJobInstanceId()).isNull();
        assertThat(response.newInstanceNo()).isNull();
        assertThat(response.errorCode()).isEqualTo("CONFLICT");
    }

    @Test
    @DisplayName("成功态缺少 summary.newInstanceNo 时回退到关联实例号")
    void shouldFallbackToRelatedInstanceNo_whenSummaryOmitsNewInstanceNo() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        var view = new CompensationCommandStatusView();
        view.setCommandNo("CMD-RERUN-OK");
        view.setTenantId("ta");
        view.setCompensationType("JOB");
        view.setCommandStatus("SUCCESS");
        view.setJobCode("TA_JOB");
        view.setBizDate(LocalDate.of(2026, 12, 27));
        view.setRelatedJobInstanceId(24001L);
        view.setRelatedInstanceNo("INST-24001");
        view.setResultSummary("{}");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-RERUN-OK")).thenReturn(view);

        ConsoleCompensationCommandStatusResponse response = service.getByCommandNo("ta", "CMD-RERUN-OK");

        assertThat(response.newJobInstanceId()).isEqualTo(24001L);
        assertThat(response.newInstanceNo()).isEqualTo("INST-24001");
    }

    @Test
    @DisplayName("STEP 原地重试复用原作业实例时，绝不将 relatedJobInstanceId 误报为新实例")
    void shouldNotExposeOriginalInstanceAsNew_whenStepRerunSucceeded() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        var view = new CompensationCommandStatusView();
        view.setCommandNo("CMD-STEP-001");
        view.setTenantId("ta");
        view.setCompensationType("STEP");
        view.setCommandStatus("SUCCESS");
        view.setJobCode("TA_IMPORT");
        view.setBizDate(LocalDate.of(2026, 12, 30));
        view.setRelatedJobInstanceId(10086L);
        view.setRelatedInstanceNo("INST-ORIG-10086");
        view.setTraceId("trace-step-1");
        view.setResultSummary(
                "{\"action\":\"STEP_RERUN\",\"stepInstanceId\":501,\"jobInstanceId\":10086,\"traceId\":\"trace-step-1\"}");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-STEP-001")).thenReturn(view);

        ConsoleCompensationCommandStatusResponse response = service.getByCommandNo("ta", "CMD-STEP-001");

        assertThat(response.commandStatus()).isEqualTo("SUCCESS");
        assertThat(response.compensationType()).isEqualTo("STEP");
        assertThat(response.newJobInstanceId()).isNull();
        assertThat(response.newInstanceNo()).isNull();
        assertThat(response.traceId()).isEqualTo("trace-step-1");
    }

    @Test
    @DisplayName("PARTITION 与 FILE 原地补偿即使携带关联实例也不应误报为新实例")
    void shouldNotExposeOriginalInstanceAsNew_whenPartitionOrFileCompensationSucceeded() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");

        var partitionView = new CompensationCommandStatusView();
        partitionView.setCommandNo("CMD-PART-001");
        partitionView.setTenantId("ta");
        partitionView.setCompensationType("PARTITION");
        partitionView.setCommandStatus("SUCCESS");
        partitionView.setRelatedJobInstanceId(20001L);
        partitionView.setRelatedInstanceNo("INST-ORIG-20001");
        partitionView.setResultSummary("{\"action\":\"PARTITION_RETRY\",\"partitionId\":77}");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-PART-001")).thenReturn(partitionView);

        var fileView = new CompensationCommandStatusView();
        fileView.setCommandNo("CMD-FILE-001");
        fileView.setTenantId("ta");
        fileView.setCompensationType("FILE");
        fileView.setCommandStatus("SUCCESS");
        fileView.setRelatedJobInstanceId(20002L);
        fileView.setRelatedInstanceNo("INST-ORIG-20002");
        fileView.setResultSummary("{\"action\":\"FILE_REPROCESS\",\"fileId\":88}");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-FILE-001")).thenReturn(fileView);

        ConsoleCompensationCommandStatusResponse partitionResp = service.getByCommandNo("ta", "CMD-PART-001");
        ConsoleCompensationCommandStatusResponse fileResp = service.getByCommandNo("ta", "CMD-FILE-001");

        assertThat(partitionResp.newJobInstanceId()).isNull();
        assertThat(partitionResp.newInstanceNo()).isNull();
        assertThat(fileResp.newJobInstanceId()).isNull();
        assertThat(fileResp.newInstanceNo()).isNull();
    }

    @Test
    @DisplayName("DLQ 原地重放不返回新实例，但经核实未执行的 DLQ 新拉起流程应返回新实例")
    void shouldDistinguishDlqReplayFromVerifiedNewWorkflowLaunch() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");

        var replayView = new CompensationCommandStatusView();
        replayView.setCommandNo("CMD-DLQ-REPLAY");
        replayView.setTenantId("ta");
        replayView.setCompensationType("DLQ");
        replayView.setCommandStatus("SUCCESS");
        replayView.setRelatedJobInstanceId(30001L);
        replayView.setRelatedInstanceNo("INST-ORIG-30001");
        replayView.setResultSummary("{\"action\":\"DLQ_REPLAY\",\"deadLetterId\":9}");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-DLQ-REPLAY")).thenReturn(replayView);

        var newWorkflowView = new CompensationCommandStatusView();
        newWorkflowView.setCommandNo("CMD-DLQ-NEW-WF");
        newWorkflowView.setTenantId("ta");
        newWorkflowView.setCompensationType("DLQ");
        newWorkflowView.setCommandStatus("SUCCESS");
        newWorkflowView.setRelatedJobInstanceId(30009L);
        newWorkflowView.setRelatedInstanceNo("INST-NEW-30009");
        newWorkflowView.setResultSummary(
                "{\"action\":\"DLQ_VERIFIED_UNKNOWN_OUTCOME_NEW_WORKFLOW\",\"targetJobInstanceId\":30009,\"newInstanceNo\":\"INST-NEW-30009\"}");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-DLQ-NEW-WF")).thenReturn(newWorkflowView);

        ConsoleCompensationCommandStatusResponse replayResp = service.getByCommandNo("ta", "CMD-DLQ-REPLAY");
        ConsoleCompensationCommandStatusResponse newWorkflowResp = service.getByCommandNo("ta", "CMD-DLQ-NEW-WF");

        assertThat(replayResp.newJobInstanceId()).isNull();
        assertThat(replayResp.newInstanceNo()).isNull();
        assertThat(newWorkflowResp.newJobInstanceId()).isEqualTo(30009L);
        assertThat(newWorkflowResp.newInstanceNo()).isEqualTo("INST-NEW-30009");
    }

    @Test
    @DisplayName("BATCH 与 WORKFLOW_NODE 补偿创建新实例时应正常返回新实例编号")
    void shouldReturnNewInstance_whenBatchOrWorkflowNodeCompensationSucceeded() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");

        var batchView = new CompensationCommandStatusView();
        batchView.setCommandNo("CMD-BATCH-001");
        batchView.setTenantId("ta");
        batchView.setCompensationType("BATCH");
        batchView.setCommandStatus("SUCCESS");
        batchView.setRelatedJobInstanceId(40001L);
        batchView.setRelatedInstanceNo("INST-BATCH-40001");
        batchView.setResultSummary("{\"action\":\"BATCH_RERUN\",\"newInstanceNo\":\"INST-BATCH-40001\"}");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-BATCH-001")).thenReturn(batchView);

        var wfNodeView = new CompensationCommandStatusView();
        wfNodeView.setCommandNo("CMD-WFNODE-001");
        wfNodeView.setTenantId("ta");
        wfNodeView.setCompensationType("WORKFLOW_NODE");
        wfNodeView.setCommandStatus("SUCCESS");
        wfNodeView.setRelatedJobInstanceId(40002L);
        wfNodeView.setResultSummary(
                "{\"action\":\"JOB_RERUN\",\"targetJobInstanceId\":40002,\"newInstanceNo\":\"INST-WFNODE-40002\"}");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-WFNODE-001")).thenReturn(wfNodeView);

        ConsoleCompensationCommandStatusResponse batchResp = service.getByCommandNo("ta", "CMD-BATCH-001");
        ConsoleCompensationCommandStatusResponse wfNodeResp = service.getByCommandNo("ta", "CMD-WFNODE-001");

        assertThat(batchResp.newJobInstanceId()).isEqualTo(40001L);
        assertThat(batchResp.newInstanceNo()).isEqualTo("INST-BATCH-40001");
        assertThat(wfNodeResp.newJobInstanceId()).isEqualTo(40002L);
        assertThat(wfNodeResp.newInstanceNo()).isEqualTo("INST-WFNODE-40002");
    }

    @Test
    @DisplayName("损坏 JSON 的降级日志净化命令号与异常摘要且不附加堆栈")
    void shouldSanitizeLogFields_whenSummaryMalformed() {
        var logger = (Logger) LoggerFactory.getLogger(ConsoleCompensationCommandQueryService.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
            when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
            var view = new CompensationCommandStatusView();
            view.setCommandNo("CMD-BAD-PRETTY");
            view.setTenantId("ta");
            view.setCommandStatus("RUNNING");
            view.setTraceId("trace-running");
            view.setResultSummary("{\nbroken");
            when(mapper.selectByTenantAndCommandNo("ta", "CMD-BAD\nforged-line"))
                    .thenReturn(view);

            ConsoleCompensationCommandStatusResponse response = service.getByCommandNo("ta", "CMD-BAD\nforged-line");

            assertThat(response.commandStatus()).isEqualTo("RUNNING");
            var commandEvents = appender.list.stream()
                    .filter(event -> event.getFormattedMessage().contains("commandNo="))
                    .toList();
            assertThat(commandEvents).hasSize(1);
            ILoggingEvent event = commandEvents.getFirst();
            assertThat(event.getFormattedMessage())
                    .contains("commandNo=CMD-BAD_forged-line")
                    .contains("JsonParseException")
                    .doesNotContain("\n")
                    .doesNotContain("\r");
            assertThat(event.getThrowableProxy()).isNull();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @DisplayName("命令不存在或跨租户不可见时抛 NOT_FOUND")
    void shouldThrowNotFound_whenMissingOrCrossTenant() {
        var service = new ConsoleCompensationCommandQueryService(mapper, objectMapper, tenantGuard);
        when(tenantGuard.resolveTenant("ta")).thenReturn("ta");
        when(mapper.selectByTenantAndCommandNo("ta", "CMD-OTHER-TENANT")).thenReturn(null);

        assertThatThrownBy(() -> service.getByCommandNo("ta", "CMD-OTHER-TENANT"))
                .isInstanceOfSatisfying(BizException.class, ex -> {
                    assertThat(ex.getCode()).isEqualTo(ResultCode.NOT_FOUND);
                });
    }
}
