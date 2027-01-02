package io.github.pinpols.batch.trigger.observability;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.JobListener;
import org.quartz.Trigger;
import org.quartz.TriggerListener;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.utils.EmptyValues;

/**
 * Quartz JobListener + TriggerListener，记录 fire / misfire / 执行耗时三类指标。
 *
 * <p>{@code start} 时间戳从 {@code jobToBeExecuted} 起算，按单次触发实例标识（{@code fireInstanceId}）写入
 * {@link #startTimes}；{@code jobWasExecuted} / {@code jobExecutionVetoed} 按同一标识取出并移除，避免同一
 * {@link JobKey} 并发重叠执行时相互覆盖或误删计时起点。
 */
@Slf4j
@RequiredArgsConstructor
public class QuartzMetricsListener implements JobListener, TriggerListener {

    static final String NAME = "quartzMetricsListener";

    private final QuartzMetrics metrics;
    private final ConcurrentMap<String, Long> startTimes = new ConcurrentHashMap<>();

    @Override
    public String getName() {
        return NAME;
    }

    // ── JobListener ─────────────────────────────────────────────

    @Override
    public void jobToBeExecuted(JobExecutionContext context) {
        startTimes.put(resolveExecutionKey(context), System.nanoTime());
    }

    @Override
    public void jobExecutionVetoed(JobExecutionContext context) {
        // veto 路径不记 fire，但要清掉对应单次执行的 start 防泄漏
        startTimes.remove(resolveExecutionKey(context));
    }

    @Override
    public void jobWasExecuted(JobExecutionContext context, JobExecutionException jobException) {
        JobKey key = context.getJobDetail().getKey();
        Long start = startTimes.remove(resolveExecutionKey(context));
        String group = key.getGroup();
        metrics.fireCounter(group).increment();
        if (start != null) {
            metrics.recordExecution(group, start);
        }
    }

    int activeTrackedExecutions() {
        return startTimes.size();
    }

    private static String resolveExecutionKey(JobExecutionContext context) {
        String fireInstanceId = context.getFireInstanceId();
        if (EmptyValues.hasText(fireInstanceId)) {
            return fireInstanceId;
        }
        return context.getJobDetail().getKey().toString();
    }

    // ── TriggerListener ─────────────────────────────────────────

    @Override
    public void triggerFired(Trigger trigger, JobExecutionContext context) {
        // 不在这里计 fire — 用 jobWasExecuted 计，因为 trigger fire 后可能被 veto
    }

    @Override
    public boolean vetoJobExecution(Trigger trigger, JobExecutionContext context) {
        return false;
    }

    @Override
    public void triggerMisfired(Trigger trigger) {
        metrics.misfireCounter(trigger.getKey().getGroup()).increment();
    }

    @Override
    public void triggerComplete(
            Trigger trigger,
            JobExecutionContext context,
            Trigger.CompletedExecutionInstruction triggerInstructionCode) {
        // 不需要在 trigger 端再记一次
    }
}
