package io.github.pinpols.batch.trigger.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

import java.time.LocalDate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.trigger.application.UpstreamReadinessPort;
import io.github.pinpols.batch.trigger.config.TriggerRuntimeProperties;
import io.github.pinpols.batch.trigger.domain.TriggerDefinitionLoader;
import io.github.pinpols.batch.trigger.domain.command.TriggerLaunchCommand;
import io.github.pinpols.batch.trigger.event.TriggerOutboxDomainEventPublisher;
import io.github.pinpols.batch.trigger.mapper.ExternalEventDeliveryMapper;
import io.github.pinpols.batch.trigger.mapper.TenantStatusMapper;
import io.github.pinpols.batch.trigger.mapper.TriggerMisfirePendingMapper;
import io.github.pinpols.batch.trigger.mapper.TriggerRequestMapper;
import io.github.pinpols.batch.trigger.web.TriggerCommandInputMapper;
import io.github.pinpols.batch.trigger.web.request.TriggerLaunchRequest;

@ExtendWith(MockitoExtension.class)
@DisplayName("Trigger 就绪前置校验:单次字段绑定不改变空值守卫顺序与拒绝语义")
class DefaultTriggerServiceReadinessValidationTest {

    @Mock
    private LaunchAdapterService launchAdapterService;

    @Mock
    private TriggerRequestMapper triggerRequestMapper;

    @Mock
    private ExternalEventDeliveryMapper externalEventDeliveryMapper;

    @Mock
    private TriggerMisfirePendingMapper triggerMisfirePendingMapper;

    @Mock
    private TriggerOutboxDomainEventPublisher triggerOutboxPublisher;

    @Mock
    private TriggerCalendarDefinitionProvider calendarDefinitionProvider;

    @Mock
    private ScheduledOccurrenceRecorder occurrenceRecorder;

    @Mock
    private TenantStatusMapper tenantStatusMapper;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private TransactionStatus transactionStatus;

    @Mock
    private UpstreamReadinessPort upstreamReadiness;

    @Mock
    private TriggerDefinitionLoader triggerDefinitionLoader;

    private DefaultTriggerService service;

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenReturn(transactionStatus);
        lenient().when(tenantStatusMapper.selectStatus(any())).thenReturn("ACTIVE");
        lenient()
                .when(triggerRequestMapper.existsEnabledWorkflowDefinition(any(), any()))
                .thenReturn(true);
        TriggerRuntimeProperties runtimeProperties = new TriggerRuntimeProperties();
        TriggerAdmissionRules admissionRules = new TriggerAdmissionRules(tenantStatusMapper);
        TriggerRequestPersistence persistence = new TriggerRequestPersistence(
                triggerRequestMapper,
                externalEventDeliveryMapper,
                triggerOutboxPublisher,
                occurrenceRecorder,
                transactionManager,
                admissionRules);
        TriggerExternalEventService events = new TriggerExternalEventService(
                triggerRequestMapper, externalEventDeliveryMapper, transactionManager, admissionRules, persistence);
        TriggerScheduledRecoveryService scheduled = new TriggerScheduledRecoveryService(
                launchAdapterService,
                triggerRequestMapper,
                triggerMisfirePendingMapper,
                calendarDefinitionProvider,
                occurrenceRecorder,
                transactionManager,
                upstreamReadiness,
                runtimeProperties,
                triggerDefinitionLoader,
                admissionRules,
                persistence);
        TriggerLaunchQueryService queries =
                new TriggerLaunchQueryService(triggerRequestMapper, externalEventDeliveryMapper, transactionManager);
        service = new DefaultTriggerService(
                launchAdapterService, triggerRequestMapper, admissionRules, persistence, events, scheduled, queries);
    }

    @Test
    @DisplayName("request 为 null 时先于字段读取返回 INVALID_ARGUMENT")
    void shouldRejectNullRequestBeforeReadingFields() {
        assertThatThrownBy(() -> service.launch(new TriggerLaunchCommand(null, "idem-1", "req-1", "trace-1")))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ResultCode.INVALID_ARGUMENT);
    }

    @Test
    @DisplayName("workflowDefinitionId 非正数与非 EVENT 外部事件码保持既有校验顺序")
    void shouldRejectNonPositiveWorkflowIdAndNonEventExternalCode() {
        TriggerLaunchRequest invalidWorkflowId = validRequest();
        invalidWorkflowId.setWorkflowDefinitionId(0L);
        assertThatThrownBy(() -> service.launch(new TriggerLaunchCommand(
                        TriggerCommandInputMapper.toInput(invalidWorkflowId), "idem-2", "req-2", "trace-2")))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ResultCode.INVALID_ARGUMENT);

        TriggerLaunchRequest invalidExternalCode = validRequest();
        invalidExternalCode.setTriggerType(TriggerType.MANUAL);
        invalidExternalCode.setExternalEventCode("EXT_EVT");
        assertThatThrownBy(() -> service.launch(new TriggerLaunchCommand(
                        TriggerCommandInputMapper.toInput(invalidExternalCode), "idem-3", "req-3", "trace-3")))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(ResultCode.INVALID_ARGUMENT);
    }

    private TriggerLaunchRequest validRequest() {
        TriggerLaunchRequest req = new TriggerLaunchRequest();
        req.setTenantId("tenant-readiness");
        req.setWorkflowDefinitionId(101L);
        req.setBizDate(LocalDate.of(2027, 1, 2));
        req.setTriggerType(TriggerType.MANUAL);
        return req;
    }
}
