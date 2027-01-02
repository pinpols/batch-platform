package io.github.pinpols.batch.orchestrator.application.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.RunMode;
import io.github.pinpols.batch.common.enums.TaskStatus;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.orchestrator.application.engine.TaskDispatchOutboxService;
import io.github.pinpols.batch.orchestrator.application.engine.command.TaskDispatchEventCommand;
import io.github.pinpols.batch.orchestrator.config.governance.BatchOrchestratorGovernanceProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.JobInstanceEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobPartitionEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobTaskEntity;
import io.github.pinpols.batch.orchestrator.domain.query.JobTaskQuery;
import io.github.pinpols.batch.orchestrator.mapper.DeadLetterTaskMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobDefinitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobExecutionLogMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobPartitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobStepInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.JobTaskMapper;
import io.github.pinpols.batch.orchestrator.mapper.RetryScheduleMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;

@ExtendWith(MockitoExtension.class)
@DisplayName("手动重放用稳定去重键提交并在成功后返回操作号")
class DefaultRetryGovernanceServiceReplayTest {

    @Mock
    private RetryScheduleMapper retryScheduleMapper;

    @Mock
    private DeadLetterTaskMapper deadLetterTaskMapper;

    @Mock
    private JobDefinitionMapper jobDefinitionMapper;

    @Mock
    private JobTaskMapper jobTaskMapper;

    @Mock
    private JobPartitionMapper jobPartitionMapper;

    @Mock
    private JobInstanceMapper jobInstanceMapper;

    @Mock
    private JobStepInstanceMapper jobStepInstanceMapper;

    @Mock
    private WorkflowRunMapper workflowRunMapper;

    @Mock
    private TaskDispatchOutboxService taskDispatchOutboxService;

    @Mock
    private BatchOrchestratorGovernanceProperties governance;

    @Mock
    private JobExecutionLogMapper jobExecutionLogMapper;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private UnknownExternalOutcomeCloser unknownExternalOutcomeCloser;

    private DefaultRetryGovernanceService service;

    @BeforeEach
    void setUp() {
        RetryRequeueCoordinator coordinator = new RetryRequeueCoordinator(
                retryScheduleMapper,
                jobTaskMapper,
                jobPartitionMapper,
                jobInstanceMapper,
                jobStepInstanceMapper,
                taskDispatchOutboxService,
                workflowRunMapper);
        service = new DefaultRetryGovernanceService(
                retryScheduleMapper,
                deadLetterTaskMapper,
                jobDefinitionMapper,
                jobTaskMapper,
                coordinator,
                governance,
                jobExecutionLogMapper,
                transactionManager,
                unknownExternalOutcomeCloser);
    }

    @Test
    @DisplayName("任务和分区保持各自的稳定重放键")
    void shouldUseStableReplayKeys() {
        JobTaskEntity task = task(5L, null);
        when(jobTaskMapper.selectById("t1", 5L)).thenReturn(task);
        when(jobInstanceMapper.selectById("t1", 10L)).thenReturn(activeInstance());
        when(jobTaskMapper.resetForRetry("t1", 5L, TaskStatus.READY.code(), 0L)).thenReturn(1);

        JobPartitionEntity partition = partition(6L, 10L);
        when(jobPartitionMapper.selectById("t1", 6L)).thenReturn(partition);
        when(jobTaskMapper.selectByQuery(any(JobTaskQuery.class))).thenReturn(List.of(task));
        when(jobPartitionMapper.resetForDispatch("t1", 6L, "READY", 0L)).thenReturn(1);

        assertThat(service.replayTask("t1", 5L)).startsWith("rpl");
        assertThat(service.replayPartition("t1", 6L)).startsWith("rpl");

        ArgumentCaptor<TaskDispatchEventCommand> captor = ArgumentCaptor.forClass(TaskDispatchEventCommand.class);
        verify(taskDispatchOutboxService, times(2)).writeDispatchEvent(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(TaskDispatchEventCommand::eventKey, TaskDispatchEventCommand::runModeOverride)
                .containsExactly(
                        tuple("t1:replay-task:5", RunMode.RETRY), tuple("t1:replay-partition:6", RunMode.RETRY));
    }

    @Test
    @DisplayName("重排失败向调用方传播，不返回操作号")
    void shouldPropagateRetryFailure() {
        when(jobTaskMapper.selectById("t1", 5L)).thenReturn(null);

        assertThatThrownBy(() -> service.replayTask("t1", 5L)).isInstanceOf(BizException.class);
    }

    private static JobTaskEntity task(Long id, Long partitionId) {
        JobTaskEntity task = new JobTaskEntity();
        task.setId(id);
        task.setJobInstanceId(10L);
        task.setJobPartitionId(partitionId);
        task.setTaskSeq(1);
        task.setTaskStatus(TaskStatus.FAILED.code());
        task.setVersion(0L);
        return task;
    }

    private static JobPartitionEntity partition(Long id, Long instanceId) {
        JobPartitionEntity partition = new JobPartitionEntity();
        partition.setId(id);
        partition.setJobInstanceId(instanceId);
        partition.setVersion(0L);
        return partition;
    }

    private static JobInstanceEntity activeInstance() {
        JobInstanceEntity instance = new JobInstanceEntity();
        instance.setId(10L);
        instance.setTenantId("t1");
        instance.setTraceId("trace-10");
        instance.setInstanceStatus(JobInstanceStatus.RUNNING.code());
        return instance;
    }
}
