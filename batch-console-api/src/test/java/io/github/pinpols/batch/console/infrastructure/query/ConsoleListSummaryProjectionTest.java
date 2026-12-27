package io.github.pinpols.batch.console.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.contract.query.FileChainQueryRequest;
import io.github.pinpols.batch.console.application.ops.ConsoleOrchestratorPort;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileRecordResponse;
import io.github.pinpols.batch.console.domain.file.infrastructure.query.ConsoleFileQueryService;
import io.github.pinpols.batch.console.domain.file.mapper.FileRecordMapper;
import io.github.pinpols.batch.console.domain.file.support.ConsoleFileQueryMappers;
import io.github.pinpols.batch.console.domain.file.view.FileRecordView;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.job.entity.JobInstanceEntity;
import io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper;
import io.github.pinpols.batch.console.domain.job.support.ConsoleJobQueryMappers;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;

@DisplayName("Console 文件与作业列表摘要投影测试")
class ConsoleListSummaryProjectionTest {

    @Test
    @DisplayName("文件列表应透传 fileSizeBytes 与 failureReason 投影字段")
    void shouldMapFileSizeBytesAndFailureReasonInFileChains() {
        TenantIdResolver tenantGuard = mock(TenantIdResolver.class);
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        FileRecordMapper fileRecordMapper = mock(FileRecordMapper.class);
        ConsoleFileQueryMappers fileMappers =
                new ConsoleFileQueryMappers(fileRecordMapper, null, null, null, null, null, null, null);

        FileRecordView row = new FileRecordView();
        row.setId(101L);
        row.setTenantId("t1");
        row.setBizType("SETTLEMENT");
        row.setFileName("recon_20261227.csv");
        row.setFileStatus("FAILED");
        row.setBizDate(LocalDate.of(2026, 12, 27));
        row.setTraceId("trace-101");
        row.setFileSizeBytes(2_097_152L);
        row.setFailureReason("CSV 列数不匹配");
        row.setCreatedAt(Instant.parse("2026-12-27T01:00:00Z"));
        row.setUpdatedAt(Instant.parse("2026-12-27T01:02:00Z"));

        when(fileRecordMapper.selectByQuery(any())).thenReturn(List.of(row));
        when(fileRecordMapper.countByQuery(any())).thenReturn(1L);

        ConsoleFileQueryService service = new ConsoleFileQueryService(
                tenantGuard,
                fileMappers,
                mock(BatchSecurityProperties.class),
                mock(LocalizedErrorRenderer.class),
                mock(ConsoleOrchestratorPort.class),
                mock(BatchDateTimeSupport.class));

        FileChainQueryRequest request = new FileChainQueryRequest();
        request.setTenantId("t1");
        request.setPageNo(1);
        request.setPageSize(15);

        var page = service.fileChains(request);
        assertThat(page.items()).hasSize(1);
        ConsoleFileRecordResponse first = page.items().get(0);
        assertThat(first.fileSizeBytes()).isEqualTo(2_097_152L);
        assertThat(first.failureReason()).isEqualTo("CSV 列数不匹配");

        ConsoleFileRecordResponse legacy = new ConsoleFileRecordResponse(
                102L,
                "t1",
                "SETTLEMENT",
                "ok.csv",
                "LOADED",
                LocalDate.of(2026, 12, 27),
                "trace-102",
                Instant.parse("2026-12-27T01:00:00Z"),
                Instant.parse("2026-12-27T01:02:00Z"));
        assertThat(legacy.fileSizeBytes()).isNull();
        assertThat(legacy.failureReason()).isNull();
    }

    @Test
    @DisplayName("作业实例查询应透传 totalPartitions 与 completedPartitions 只读投影")
    void shouldMapTotalAndCompletedPartitionsInJobInstance() {
        ConsoleTenantGuard tenantGuard = mock(ConsoleTenantGuard.class);
        when(tenantGuard.resolveTenant("t1")).thenReturn("t1");
        JobInstanceMapper jobInstanceMapper = mock(JobInstanceMapper.class);
        ConsoleJobQueryMappers jobMappers = new ConsoleJobQueryMappers(null, jobInstanceMapper, null, null, null);

        JobInstanceEntity entity = new JobInstanceEntity();
        entity.setId(201L);
        entity.setTenantId("t1");
        entity.setJobCode("DAILY_SETTLE");
        entity.setInstanceNo("inst-201");
        entity.setBizDate(LocalDate.of(2026, 12, 27));
        entity.setInstanceStatus("RUNNING");
        entity.setTotalPartitions(100);
        entity.setCompletedPartitions(72);

        when(jobInstanceMapper.selectById("t1", 201L)).thenReturn(entity);

        ConsoleJobQueryService service = new ConsoleJobQueryService(
                tenantGuard, jobMappers, mock(LocalizedErrorRenderer.class), mock(BatchTimezoneProvider.class));

        ConsoleJobInstanceResponse response = service.jobInstance("t1", 201L);
        assertThat(response.totalPartitions()).isEqualTo(100);
        assertThat(response.completedPartitions()).isEqualTo(72);
    }
}
