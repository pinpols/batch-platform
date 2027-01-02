package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.persistence.entity.AlertEventEntity;
import io.github.pinpols.batch.console.application.contract.query.AuditLogQueryRequest;
import io.github.pinpols.batch.console.domain.audit.mapper.AuditLogMapper;
import io.github.pinpols.batch.console.domain.audit.view.FileAuditLogRow;
import io.github.pinpols.batch.console.domain.notification.application.contract.query.AlertEventQueryRequest;
import io.github.pinpols.batch.console.domain.notification.mapper.AlertEventMapper;
import io.github.pinpols.batch.console.domain.notification.query.AlertEventQuery;

@ExtendWith(MockitoExtension.class)
@DisplayName("控制台审计与告警查询服务")
class ConsoleAuditQueryServiceTest {

    @Mock
    private AuditLogMapper auditLogMapper;

    @Mock
    private AlertEventMapper alertEventMapper;

    @Mock
    private BatchTimezoneProvider timezoneProvider;

    @Test
    @DisplayName("告警详情只递归脱敏不做 HTML 转义，保持可解析 JSON")
    void shouldMaskDynamicJsonInAlertResponses() {
        AlertEventEntity alert = new AlertEventEntity();
        alert.setId(2L);
        alert.setTenantId("tenant-a");
        alert.setDetailJson("{\"reason\":\"failed\",\"auth\":{\"clientSecret\":\"raw\"}}");
        when(alertEventMapper.selectByQuery(any())).thenReturn(List.of(alert));
        when(alertEventMapper.countByQuery(any())).thenReturn(1L);
        ConsoleAuditQueryService service = new ConsoleAuditQueryService(
                requestTenantId -> requestTenantId, auditLogMapper, null, alertEventMapper, timezoneProvider);
        AlertEventQueryRequest request = new AlertEventQueryRequest();
        request.setTenantId("tenant-a");

        var alertResponse = service.alertEvents(request).items().getFirst();

        // 告警详情保持可解析的 JSON（客户端据此生成运行跳转），只脱敏不做 HTML 转义
        assertThat(alertResponse.detailJson())
                .contains("\"reason\":\"failed\"")
                .contains("\"clientSecret\":\"****\"")
                .doesNotContain("&quot;")
                .doesNotContain("raw");
    }

    @Test
    @DisplayName("审计日志查询和导出遮蔽证据引用与自由文本凭据")
    void shouldMaskAuditLogEvidenceInReadResponses() {
        FileAuditLogRow row = new FileAuditLogRow(
                4L,
                "tenant-a",
                1L,
                "FILE_DOWNLOAD",
                "SUCCESS",
                "USER",
                "operator-a",
                "trace-a",
                "https://user:pass@example.test/evidence",
                "{\"password\":\"raw-pass\",\"path\":\"/tmp/a\"}",
                Instant.parse("2026-11-14T00:00:00Z"));
        when(auditLogMapper.selectByQuery(any())).thenReturn(List.of(row));
        when(auditLogMapper.countByQuery(any())).thenReturn(1L);
        ConsoleAuditQueryService service = new ConsoleAuditQueryService(
                requestTenantId -> requestTenantId, auditLogMapper, null, alertEventMapper, timezoneProvider);
        AuditLogQueryRequest request = new AuditLogQueryRequest();
        request.setTenantId("tenant-a");

        var response = service.auditLogs(request).items().getFirst();

        assertThat(response.evidenceRef())
                .isEqualTo("https://****@example.test/evidence")
                .doesNotContain("user:pass");
        assertThat(response.detailSummary())
                .contains("\"password\":\"****\"")
                .contains("\"path\":\"/tmp/a\"")
                .doesNotContain("raw-pass");
    }

    @Test
    @DisplayName("告警查询结束日按业务时区当日末微秒解析，包含全天记录")
    void shouldUseInclusiveEndOfDay_whenQueryingAlertEvents() {
        when(timezoneProvider.defaultZone()).thenReturn(ZoneId.of("Asia/Shanghai"));
        when(alertEventMapper.selectByQuery(any())).thenReturn(List.of());
        when(alertEventMapper.countByQuery(any())).thenReturn(0L);
        ConsoleAuditQueryService service = new ConsoleAuditQueryService(
                requestTenantId -> requestTenantId, auditLogMapper, null, alertEventMapper, timezoneProvider);

        AlertEventQueryRequest request = new AlertEventQueryRequest();
        request.setTenantId("tenant-a");
        request.setStartDate("2026-12-20");
        request.setEndDate("2026-12-20");
        service.alertEvents(request);

        ArgumentCaptor<AlertEventQuery> captor = ArgumentCaptor.forClass(AlertEventQuery.class);
        verify(alertEventMapper).selectByQuery(captor.capture());
        AlertEventQuery query = captor.getValue();
        assertThat(query.fromTime()).isEqualTo(Instant.parse("2026-12-19T16:00:00Z"));
        assertThat(query.toTime()).isEqualTo(Instant.parse("2026-12-20T15:59:59.999999Z"));
    }
}
