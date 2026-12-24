package io.github.pinpols.batch.console.domain.ops.web;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import io.github.pinpols.batch.common.dto.ResponseMeta;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.ops.ConsoleClusterDiagnosticService;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleClusterDiagnosticResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleInstanceDiagnosisResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleOutboxHealthResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleShedLockStatusResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleStalePipelinesResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleStorageRetentionResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleTerminalChildrenHealthResponse;
import io.github.pinpols.batch.console.domain.ops.application.contract.response.ConsoleWorkerConsistencyResponse;
import io.github.pinpols.batch.console.shared.web.ConsoleResponseFactory;
import io.github.pinpols.batch.console.support.web.ConsoleApiExceptionHandler;
import io.github.pinpols.batch.console.support.web.ConsoleRequestMetadataResolver;

@DisplayName("集群诊断接口:诊断与实例诊断两个端点透传服务层结果, 并以成功响应包裹")
@ExtendWith(MockitoExtension.class)
class ConsoleClusterDiagnosticControllerTest {

    @Mock
    private ConsoleClusterDiagnosticService diagnosticService;

    @Mock
    private ConsoleRequestMetadataResolver requestMetadataResolver;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ConsoleResponseFactory responseFactory = new ConsoleResponseFactory(requestMetadataResolver);
        ConsoleApiExceptionHandler exceptionHandler = ConsoleApiExceptionHandler.forStandaloneTest(responseFactory);

        when(requestMetadataResolver.responseMeta())
                .thenReturn(new ResponseMeta("req-1", "trace-1", BatchDateTimeSupport.utcNow()));

        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders.standaloneSetup(
                        new ConsoleClusterDiagnosticController(diagnosticService, responseFactory))
                .setControllerAdvice(exceptionHandler)
                .setValidator(validator)
                .build();
    }

    @Test
    @DisplayName("集群诊断:各分组明细按服务层结果回填, 响应码为成功")
    void shouldReturnDiagnostic() throws Exception {
        // 键与真实 ConsoleClusterDiagnosticService.loadDiagnose
        // 输出一致：shedLock/workers/outbox/terminalChildren。
        when(diagnosticService.diagnose("t1"))
                .thenReturn(new ConsoleClusterDiagnosticResponse(
                        new ConsoleShedLockStatusResponse(2, 1L, List.of()),
                        ConsoleWorkerConsistencyResponse.builder()
                                .onlineWorkers(3L)
                                .healthy(true)
                                .workerGroups(List.of())
                                .build(),
                        new ConsoleOutboxHealthResponse(0L, null, null, List.of(), true),
                        new ConsoleTerminalChildrenHealthResponse(0L, true)));

        mockMvc.perform(get("/api/console/ops/cluster-diagnostic").param("tenantId", "t1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.shedLock.totalLocks").value(2))
                .andExpect(jsonPath("$.data.workers.onlineWorkers").value(3))
                .andExpect(jsonPath("$.data.outbox.healthy").value(true))
                .andExpect(jsonPath("$.data.terminalChildren.terminalInstancesWithActiveChildren")
                        .value(0));
    }

    @Test
    @DisplayName("实例诊断:实例标识与健康标记按服务层结果回填")
    void shouldReturnInstanceDiagnosis() throws Exception {
        when(diagnosticService.instanceDiagnosis("t1", 7L))
                .thenReturn(new ConsoleInstanceDiagnosisResponse(null, 7L, false, null, null, List.of()));

        mockMvc.perform(get("/api/console/ops/cluster-diagnostic/instances/7").param("tenantId", "t1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.healthy").value(false))
                .andExpect(jsonPath("$.data.jobInstanceId").value(7));
    }

    @Test
    @DisplayName("滞留 Pipeline 巡检:返回滞留计数、阈值与样本明细")
    void shouldReturnStalePipelines() throws Exception {
        when(diagnosticService.stalePipelines("t1", 3600L))
                .thenReturn(new ConsoleStalePipelinesResponse(
                        1L,
                        3600L,
                        List.of(new ConsoleStalePipelinesResponse.StalePipelineItem(
                                42L, "IMPORT_DAILY", "IMPORT", BatchDateTimeSupport.utcNow(), 7200L)),
                        false));

        mockMvc.perform(get("/api/console/ops/cluster-diagnostic/stale-pipelines")
                        .param("tenantId", "t1")
                        .param("maxAgeSeconds", "3600"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.staleCount").value(1))
                .andExpect(jsonPath("$.data.healthy").value(false))
                .andExpect(jsonPath("$.data.items[0].jobCode").value("IMPORT_DAILY"));
    }

    @Test
    @DisplayName("存储保留与分区健康巡检:返回候选量、缺失策略与分区摘要")
    void shouldReturnStorageRetention() throws Exception {
        when(diagnosticService.storageRetention("t1"))
                .thenReturn(new ConsoleStorageRetentionResponse(
                        12L,
                        50L,
                        30,
                        7,
                        List.of(),
                        List.of(new ConsoleStorageRetentionResponse.ArchivePolicyItem("job_instance", 1L, 1L, 1L, 90)),
                        List.of(new ConsoleStorageRetentionResponse.PartitionedTableItem(
                                "job_instance", 6L, "job_instance_2026_12", 1200L)),
                        true));

        mockMvc.perform(get("/api/console/ops/cluster-diagnostic/storage-retention")
                        .param("tenantId", "t1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.healthy").value(true))
                .andExpect(jsonPath("$.data.partitionedTables[0].tableName").value("job_instance"));
    }
}
