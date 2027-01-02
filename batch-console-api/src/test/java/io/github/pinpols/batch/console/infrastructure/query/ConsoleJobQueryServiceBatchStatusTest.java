package io.github.pinpols.batch.console.infrastructure.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.i18n.LocalizedErrorRenderer;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobInstanceResponse;
import io.github.pinpols.batch.console.domain.job.entity.JobInstanceEntity;
import io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobExecutionLogMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobPartitionMapper;
import io.github.pinpols.batch.console.domain.job.mapper.JobStepInstanceMapper;
import io.github.pinpols.batch.console.domain.rbac.support.ConsoleTenantGuard;

@ExtendWith(MockitoExtension.class)
@DisplayName("作业实例批量状态查询服务: 空集合短路、规范化去重与租户隔离")
class ConsoleJobQueryServiceBatchStatusTest {

    @Mock
    private ConsoleTenantGuard tenantGuard;

    @Mock
    private JobDefinitionMapper jobDefinitionMapper;

    @Mock
    private JobInstanceMapper jobInstanceMapper;

    @Mock
    private JobStepInstanceMapper jobStepInstanceMapper;

    @Mock
    private JobPartitionMapper jobPartitionMapper;

    @Mock
    private JobExecutionLogMapper jobExecutionLogMapper;

    @Mock
    private LocalizedErrorRenderer localizedErrorRenderer;

    @Mock
    private BatchTimezoneProvider timezoneProvider;

    private ConsoleJobQueryService service;

    @BeforeEach
    void setUp() {
        service = new ConsoleJobQueryService(
                tenantGuard,
                jobDefinitionMapper,
                jobInstanceMapper,
                jobStepInstanceMapper,
                jobPartitionMapper,
                jobExecutionLogMapper,
                localizedErrorRenderer,
                timezoneProvider);
    }

    @Test
    @DisplayName("null、空列表及全空白实例编号短路返回空列表且不触发 Mapper 查询")
    void shouldShortCircuitToEmptyListWithoutCallingMapper() {
        when(tenantGuard.resolveTenant("tenant-a")).thenReturn("tenant-a");

        assertThat(service.batchInstanceStatus("tenant-a", null)).isEmpty();
        assertThat(service.batchInstanceStatus("tenant-a", List.of())).isEmpty();
        assertThat(service.batchInstanceStatus("tenant-a", List.of("", "   ", "\t")))
                .isEmpty();
        assertThat(service.batchInstanceStatus("tenant-a", Arrays.asList(null, " ", "")))
                .isEmpty();

        verifyNoInteractions(jobInstanceMapper);
    }

    @Test
    @DisplayName("规范化裁剪空白并去重后按解析租户查询并保留返回顺序")
    void shouldNormalizeDeduplicateAndPreserveOrderForResolvedTenant() {
        when(tenantGuard.resolveTenant("requested-tenant")).thenReturn("resolved-tenant");
        JobInstanceEntity newer = instance(20L, "resolved-tenant", "INS-002", "RUNNING");
        JobInstanceEntity older = instance(10L, "resolved-tenant", "INS-001", "SUCCESS");
        when(jobInstanceMapper.selectByInstanceNos("resolved-tenant", List.of("INS-001", "INS-002")))
                .thenReturn(List.of(newer, older));

        List<ConsoleJobInstanceResponse> result = service.batchInstanceStatus(
                "requested-tenant", Arrays.asList(" INS-001 ", "", null, "INS-002", "INS-001", "  "));

        assertThat(result).extracting(ConsoleJobInstanceResponse::id).containsExactly(20L, 10L);
        assertThat(result).extracting(ConsoleJobInstanceResponse::instanceNo).containsExactly("INS-002", "INS-001");
        assertThat(result).extracting(ConsoleJobInstanceResponse::tenantId).containsOnly("resolved-tenant");
        verify(jobInstanceMapper).selectByInstanceNos("resolved-tenant", List.of("INS-001", "INS-002"));
    }

    private static JobInstanceEntity instance(Long id, String tenantId, String instanceNo, String status) {
        JobInstanceEntity entity = new JobInstanceEntity();
        entity.setId(id);
        entity.setTenantId(tenantId);
        entity.setJobCode("JOB_A");
        entity.setInstanceNo(instanceNo);
        entity.setBizDate(LocalDate.of(2027, 1, 2));
        entity.setInstanceStatus(status);
        return entity;
    }
}
