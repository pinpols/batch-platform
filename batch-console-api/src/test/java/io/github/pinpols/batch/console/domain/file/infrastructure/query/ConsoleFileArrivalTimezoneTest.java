package io.github.pinpols.batch.console.domain.file.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.config.BatchTimezoneProperties;
import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.common.model.PageResponse;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.contract.query.FileChainQueryRequest;
import io.github.pinpols.batch.console.application.ops.ConsoleOrchestratorPort;
import io.github.pinpols.batch.console.domain.file.application.contract.query.FileArrivalGroupQueryRequest;
import io.github.pinpols.batch.console.domain.file.application.contract.response.ConsoleFileArrivalGroupResponse;
import io.github.pinpols.batch.console.domain.file.mapper.FileArrivalGroupMapper;
import io.github.pinpols.batch.console.domain.file.mapper.FileRecordMapper;
import io.github.pinpols.batch.console.domain.file.query.FileArrivalGroupQuery;
import io.github.pinpols.batch.console.domain.file.query.FileRecordQuery;
import io.github.pinpols.batch.console.domain.file.support.ConsoleFileQueryMappers;
import io.github.pinpols.batch.console.domain.file.view.FileArrivalGroupView;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;

@DisplayName("今日到达查询:业务时区自然日")
class ConsoleFileArrivalTimezoneTest {
    @ParameterizedTest
    @CsvSource({
        "2026-03-08T12:00:00Z, 2026-03-08T05:00:00Z, 2026-03-09T03:59:59.999999Z",
        "2026-11-01T12:00:00Z, 2026-11-01T04:00:00Z, 2026-11-02T04:59:59.999999Z"
    })
    @DisplayName("夏令时切换日以当地两个午夜构造创建时间边界")
    void shouldUseLocalMidnightsOnDaylightSavingTransition(String now, String expectedStart, String expectedEnd) {
        BatchTimezoneProperties properties = new BatchTimezoneProperties();
        properties.setDefaultZone("America/New_York");
        BatchDateTimeSupport clock = new BatchDateTimeSupport(
                Clock.fixed(Instant.parse(now), ZoneOffset.UTC), new BatchTimezoneProvider(properties));
        FileRecordMapper mapper = mock(FileRecordMapper.class);
        when(mapper.selectByQuery(any())).thenReturn(List.of());
        ConsoleFileQueryMappers mappers = new ConsoleFileQueryMappers(mapper, null, null, null, null, null, null, null);
        TenantIdResolver tenantResolver = ignored -> "tenant-a";
        ConsoleFileQueryService service = new ConsoleFileQueryService(
                tenantResolver,
                mappers,
                mock(BatchSecurityProperties.class),
                mock(LocalizedErrorRenderer.class),
                mock(ConsoleOrchestratorPort.class),
                clock);
        FileChainQueryRequest request = new FileChainQueryRequest();
        request.setArrivalToday(true);
        service.fileChains(request);
        ArgumentCaptor<FileRecordQuery> captured = ArgumentCaptor.forClass(FileRecordQuery.class);
        verify(mapper).selectByQuery(captured.capture());
        assertThat(captured.getValue().fromTime()).isEqualTo(Instant.parse(expectedStart));
        assertThat(captured.getValue().toTime()).isEqualTo(Instant.parse(expectedEnd));
        verify(mapper).countByQuery(captured.getValue());
    }

    @Test
    @DisplayName("文件到达组查询透传 bizDate 过滤并投影策略开关与计数")
    void shouldQueryAndProjectArrivalGroupsWithBizDateAndPolicyFlags() {
        FileArrivalGroupMapper arrivalMapper = mock(FileArrivalGroupMapper.class);
        FileArrivalGroupView view = new FileArrivalGroupView();
        view.setTenantId("tenant-a");
        view.setBizDate(LocalDate.of(2026, 6, 21));
        view.setFileGroupCode("grp-daily");
        view.setWaitFileGroupMode("ALL_OF");
        view.setRequiredFileSet("a.csv,b.csv");
        view.setArrivalTimeoutAction("MANUAL_CONFIRM");
        view.setArrivalState("WAITING_MANUAL_CONFIRM");
        view.setAllowEmptyRun(true);
        view.setAllowSkipBizDate(false);
        view.setExpectedArrivalTime(Instant.parse("2026-06-21T01:00:00Z"));
        view.setLatestTolerableTime(Instant.parse("2026-06-21T02:00:00Z"));
        view.setArrivedCount(1L);
        view.setTriggeredCount(0L);
        view.setTimeoutCount(0L);
        view.setWaitingCount(1L);
        view.setLastUpdatedAt(Instant.parse("2026-06-21T02:05:00Z"));
        when(arrivalMapper.selectByQuery(any())).thenReturn(List.of(view));
        when(arrivalMapper.countByQuery(any())).thenReturn(1L);

        ConsoleFileQueryMappers mappers =
                new ConsoleFileQueryMappers(null, arrivalMapper, null, null, null, null, null, null);
        BatchTimezoneProperties properties = new BatchTimezoneProperties();
        BatchDateTimeSupport clock = new BatchDateTimeSupport(Clock.systemUTC(), new BatchTimezoneProvider(properties));
        ConsoleFileQueryService service = new ConsoleFileQueryService(
                ignored -> "tenant-a",
                mappers,
                mock(BatchSecurityProperties.class),
                mock(LocalizedErrorRenderer.class),
                mock(ConsoleOrchestratorPort.class),
                clock);

        FileArrivalGroupQueryRequest request = new FileArrivalGroupQueryRequest();
        request.setTenantId("tenant-a");
        request.setFileGroupCode("grp-daily");
        request.setBizDate("2026-06-21");
        request.setArrivalState("WAITING_MANUAL_CONFIRM");
        request.setPageNo(1);
        request.setPageSize(20);

        PageResponse<ConsoleFileArrivalGroupResponse> page = service.fileArrivalGroups(request);

        ArgumentCaptor<FileArrivalGroupQuery> captor = ArgumentCaptor.forClass(FileArrivalGroupQuery.class);
        verify(arrivalMapper).selectByQuery(captor.capture());
        assertThat(captor.getValue().bizDate()).isEqualTo(LocalDate.of(2026, 6, 21));
        assertThat(page.total()).isEqualTo(1L);
        assertThat(page.items()).hasSize(1);
        ConsoleFileArrivalGroupResponse item = page.items().get(0);
        assertThat(item.bizDate()).isEqualTo(LocalDate.of(2026, 6, 21));
        assertThat(item.allowEmptyRun()).isTrue();
        assertThat(item.allowSkipBizDate()).isFalse();
        assertThat(item.fileGroupCode()).isEqualTo("grp-daily");
    }
}
