package io.github.pinpols.batch.trigger.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.quartz.JobDetail;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

@DisplayName("Quartz 指标监听器：按单次执行实例标识隔离并发计时、否决与异常回收")
class QuartzMetricsListenerTest {

    @Test
    @DisplayName("同一 JobKey 并发交错开始与结束时，记录两份独立耗时样本且状态完全释放")
    void shouldRecordIndependentTimersForOverlappingExecutionsOfSameJobKey() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        QuartzMetrics metrics = new QuartzMetrics(registry);
        QuartzMetricsListener listener = new QuartzMetricsListener(metrics);

        JobKey sharedKey = JobKey.jobKey("ta:WF:WF_DAILY", "batch-trigger");
        JobExecutionContext ctxA = mockContext(sharedKey, "fire-a");
        JobExecutionContext ctxB = mockContext(sharedKey, "fire-b");

        listener.jobToBeExecuted(ctxA);
        listener.jobToBeExecuted(ctxB);
        assertThat(listener.activeTrackedExecutions()).isEqualTo(2);

        listener.jobWasExecuted(ctxA, null);
        assertThat(listener.activeTrackedExecutions()).isEqualTo(1);

        listener.jobWasExecuted(ctxB, new JobExecutionException("boom"));
        assertThat(listener.activeTrackedExecutions()).isZero();

        assertThat(metrics.fireCounter("batch-trigger").count()).isEqualTo(2.0d);
        assertThat(registry.get("batch.trigger.quartz.execution.duration")
                        .tag("group", "batch-trigger")
                        .timer()
                        .count())
                .isEqualTo(2L);
    }

    @Test
    @DisplayName("同一 JobKey 否决其中一次执行时，仅清除被否决实例起点，不影响另一次执行计时")
    void shouldNotRemoveSiblingStartTimeWhenOneExecutionIsVetoed() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        QuartzMetrics metrics = new QuartzMetrics(registry);
        QuartzMetricsListener listener = new QuartzMetricsListener(metrics);

        JobKey sharedKey = JobKey.jobKey("ta:WF:WF_DAILY", "batch-trigger");
        JobExecutionContext ctxA = mockContext(sharedKey, "fire-a");
        JobExecutionContext ctxB = mockContext(sharedKey, "fire-b");

        listener.jobToBeExecuted(ctxA);
        listener.jobToBeExecuted(ctxB);
        listener.jobExecutionVetoed(ctxA);
        assertThat(listener.activeTrackedExecutions()).isEqualTo(1);

        listener.jobWasExecuted(ctxB, null);
        assertThat(listener.activeTrackedExecutions()).isZero();

        assertThat(metrics.fireCounter("batch-trigger").count()).isEqualTo(1.0d);
        assertThat(registry.get("batch.trigger.quartz.execution.duration")
                        .tag("group", "batch-trigger")
                        .timer()
                        .count())
                .isEqualTo(1L);
    }

    private static JobExecutionContext mockContext(JobKey jobKey, String fireInstanceId) {
        JobDetail detail = mock(JobDetail.class);
        when(detail.getKey()).thenReturn(jobKey);
        JobExecutionContext context = mock(JobExecutionContext.class);
        when(context.getJobDetail()).thenReturn(detail);
        when(context.getFireInstanceId()).thenReturn(fireInstanceId);
        return context;
    }
}
