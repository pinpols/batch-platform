package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.console.application.contract.query.ApprovalCommandQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.RetryScheduleQueryRequest;
import io.github.pinpols.batch.console.application.contract.query.WorkerRegistryQueryRequest;
import io.github.pinpols.batch.console.domain.governance.application.contract.query.DeadLetterQueryRequest;
import io.github.pinpols.batch.console.domain.governance.mapper.DeadLetterTaskMapper;
import io.github.pinpols.batch.console.domain.governance.query.DeadLetterTaskQuery;
import io.github.pinpols.batch.console.domain.job.mapper.PendingCatchUpMapper;
import io.github.pinpols.batch.console.domain.ops.entity.ApprovalCommandEntity;
import io.github.pinpols.batch.console.domain.ops.mapper.ApprovalCommandMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.RetryScheduleMapper;
import io.github.pinpols.batch.console.domain.ops.mapper.WorkerRegistryMapper;
import io.github.pinpols.batch.console.domain.ops.query.RetryScheduleQuery;
import io.github.pinpols.batch.console.domain.ops.view.WorkerRegistryView;

@ExtendWith(MockitoExtension.class)
@DisplayName("控制台治理与运维对象查询服务")
class ConsoleGovernanceQueryServiceTest {

    @Mock
    private WorkerRegistryMapper workerRegistryMapper;

    @Mock
    private ApprovalCommandMapper approvalCommandMapper;

    @Mock
    private DeadLetterTaskMapper deadLetterTaskMapper;

    @Mock
    private RetryScheduleMapper retryScheduleMapper;

    @Mock
    private PendingCatchUpMapper pendingCatchUpMapper;

    @Mock
    private LocalizedErrorRenderer localizedErrorRenderer;

    private ConsoleGovernanceQueryService service() {
        return new ConsoleGovernanceQueryService(
                requestTenantId -> requestTenantId,
                deadLetterTaskMapper,
                retryScheduleMapper,
                pendingCatchUpMapper,
                approvalCommandMapper,
                workerRegistryMapper,
                localizedErrorRenderer,
                null,
                null);
    }

    @Test
    @DisplayName("查询 Worker 列表时返回已持久化的执行器能力")
    void shouldIncludeWorkerTaskCapabilities_whenLoadingWorkerList() {
        WorkerRegistryView worker = new WorkerRegistryView();
        worker.setId(1L);
        worker.setTenantId("tenant-a");
        worker.setWorkerCode("atomic-1");
        worker.setWorkerGroup("atomic");
        worker.setStatus("ONLINE");
        worker.setCapabilityTagsJson("[\"atomic\"]");
        worker.setResourceTag("disk");
        worker.setTaskCapabilitiesJson("[{\"taskType\":\"file_sha256\",\"resourceKinds\":[\"DISK\"],"
                + "\"idempotent\":true,\"cancellable\":false,"
                + "\"recommendedTimeoutMillis\":300000}]");
        when(workerRegistryMapper.selectByQuery(any())).thenReturn(List.of(worker));
        when(workerRegistryMapper.countByQuery(any())).thenReturn(1L);
        WorkerRegistryQueryRequest request = new WorkerRegistryQueryRequest();
        request.setTenantId("tenant-a");

        var response = service().workers(request).items().getFirst();

        assertThat(response.capabilityTags()).isEqualTo("[\"atomic\"]");
        assertThat(response.resourceTag()).isEqualTo("disk");
        assertThat(response.taskCapabilities()).singleElement().satisfies(capability -> {
            assertThat(capability.taskType()).isEqualTo("file_sha256");
            assertThat(capability.resourceKinds()).containsExactly("DISK");
            assertThat(capability.recommendedTimeoutMillis()).isEqualTo(300_000L);
        });
    }

    @Test
    @DisplayName("审批载荷只在查询响应中递归脱敏")
    void shouldMaskApprovalPayloadInReadResponses() {
        ApprovalCommandEntity approval = new ApprovalCommandEntity();
        approval.setId(3L);
        approval.setTenantId("tenant-a");
        approval.setPayloadJson("{\"action\":\"retry\",\"apiToken\":\"raw\"}");
        when(approvalCommandMapper.selectByQuery(any())).thenReturn(List.of(approval));
        when(approvalCommandMapper.countByQuery(any())).thenReturn(1L);
        ApprovalCommandQueryRequest request = new ApprovalCommandQueryRequest();
        request.setTenantId("tenant-a");

        var approvalResponse = service().approvals(request).items().getFirst();

        assertThat(approvalResponse.payloadJson())
                .contains("\"action\":\"retry\"")
                .contains("\"apiToken\":\"****\"")
                .doesNotContain("raw");
    }

    @Test
    @DisplayName("死信查询将来源 ID、关键词与状态等过滤条件原样下推 Mapper")
    void shouldPushDeadLetterFiltersToMapper() {
        when(deadLetterTaskMapper.selectByQuery(any())).thenReturn(List.of());
        when(deadLetterTaskMapper.countByQuery(any())).thenReturn(0L);

        DeadLetterQueryRequest request = new DeadLetterQueryRequest();
        request.setTenantId("tenant-a");
        request.setSourceType("JOB_PARTITION");
        request.setSourceId("501");
        request.setKeyword("Unique-ABC");
        request.setReplayStatus("NEW");
        request.setTraceId("trace-1");
        service().deadLetters(request);

        ArgumentCaptor<DeadLetterTaskQuery> captor = ArgumentCaptor.forClass(DeadLetterTaskQuery.class);
        verify(deadLetterTaskMapper).selectByQuery(captor.capture());
        DeadLetterTaskQuery query = captor.getValue();
        assertThat(query.sourceId()).isEqualTo(501L);
        assertThat(query.keyword()).isEqualTo("Unique-ABC");
        assertThat(query.sourceType()).isEqualTo("JOB_PARTITION");
        assertThat(query.replayStatus()).isEqualTo("NEW");
        assertThat(query.traceId()).isEqualTo("trace-1");
    }

    @Test
    @DisplayName("重试查询将关联 ID 与类型、状态过滤条件下推 Mapper")
    void shouldPushRetryFiltersToMapper() {
        when(retryScheduleMapper.selectByQuery(any())).thenReturn(List.of());
        when(retryScheduleMapper.countByQuery(any())).thenReturn(0L);

        RetryScheduleQueryRequest request = new RetryScheduleQueryRequest();
        request.setTenantId("tenant-a");
        request.setRelatedType("JOB_PARTITION");
        request.setRelatedId("701");
        request.setRetryPolicy("FIXED");
        request.setRetryStatus("WAITING");
        service().retries(request);

        ArgumentCaptor<RetryScheduleQuery> captor = ArgumentCaptor.forClass(RetryScheduleQuery.class);
        verify(retryScheduleMapper).selectByQuery(captor.capture());
        RetryScheduleQuery query = captor.getValue();
        assertThat(query.relatedId()).isEqualTo(701L);
        assertThat(query.relatedType()).isEqualTo("JOB_PARTITION");
        assertThat(query.retryPolicy()).isEqualTo("FIXED");
        assertThat(query.retryStatus()).isEqualTo("WAITING");
    }
}
