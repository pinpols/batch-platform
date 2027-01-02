package io.github.pinpols.batch.trigger.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.springframework.context.event.ContextClosedEvent;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.SystemException;
import io.github.pinpols.batch.common.lifecycle.BatchLifecyclePhases;

@DisplayName("Trigger 优雅停机协调器:排水状态流转、Quartz standby/start 与生命周期相位契约")
class TriggerGracefulShutdownTest {

    private Scheduler scheduler;
    private TriggerDrainState drainState;
    private TriggerGracefulShutdown shutdown;

    @BeforeEach
    void setUp() {
        scheduler = mock(Scheduler.class);
        drainState = new TriggerDrainState();
        shutdown = new TriggerGracefulShutdown(scheduler, drainState);
    }

    @Test
    @DisplayName("协调器初始不处于排水状态,启动后调度器可正常接受触发")
    void shouldNotBeDrainingInitially() {
        assertThat(shutdown.isDraining()).isFalse();
    }

    @Test
    @DisplayName("开始排水后状态置为排水并把 Quartz 调度器切到 standby,停止产生新触发")
    void shouldStartDraining() throws SchedulerException {
        shutdown.startDraining("test");

        assertThat(shutdown.isDraining()).isTrue();
        verify(scheduler).standby();
    }

    @Test
    @DisplayName("取消排水后重启调度器并清除排水状态,恢复对外触发能力")
    void shouldStopDraining() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(false);

        shutdown.startDraining("test");
        shutdown.stopDraining("cancel");

        assertThat(shutdown.isDraining()).isFalse();
        verify(scheduler).start();
    }

    @Test
    @DisplayName("调度器处于 standby 且未启动时对外状态报告为 STANDBY,并同时反映是否正在排水")
    void shouldReportSchedulerStatus() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(false);
        when(scheduler.isInStandbyMode()).thenReturn(true);
        when(scheduler.isStarted()).thenReturn(false);

        TriggerGracefulShutdown.TriggerDrainStatus status = shutdown.status();

        assertThat(status.draining()).isFalse();
        assertThat(status.schedulerStatus()).isEqualTo("STANDBY");
    }

    @Test
    @DisplayName("读取调度器状态期间开始排水时，状态报告应反映读取后发生的排水")
    void shouldReadDrainStateAfterSchedulerStatus() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(false);
        when(scheduler.isInStandbyMode()).thenAnswer(invocation -> {
            drainState.startDraining("status-check");
            return true;
        });

        TriggerGracefulShutdown.TriggerDrainStatus status = shutdown.status();

        assertThat(status.draining()).isTrue();
        assertThat(status.drainingSince()).isNotNull();
        assertThat(status.reason()).isEqualTo("status-check");
        assertThat(status.schedulerStatus()).isEqualTo("STANDBY");
    }

    @Test
    @DisplayName("应用上下文关闭事件即触发排水,调度器进入 standby 防止停机期间继续触发")
    void shouldStandbyOnContextClosed() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(false);
        ContextClosedEvent event = mock(ContextClosedEvent.class);

        shutdown.onApplicationEvent(event);

        assertThat(shutdown.isDraining()).isTrue();
        verify(scheduler).standby();
    }

    @Test
    @DisplayName("Quartz 声明为生命周期最早停止且自动启动,确保先于数据源连接池关闭")
    void quartz_stopsAtEarliestLifecyclePhase() {
        assertThat(shutdown.getPhase()).isEqualTo(BatchLifecyclePhases.FIRST_TO_STOP_RELAY);
        assertThat(shutdown.isAutoStartup()).isTrue();
    }

    @Test
    @DisplayName("重复调用 stop 只执行一次 standby,停机流程幂等不重复操作调度器")
    void lifecycleStop_isIdempotent() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(false);

        shutdown.stop();
        shutdown.stop();

        verify(scheduler).standby();
    }

    @Test
    @DisplayName("开始排水时 Quartz standby 抛异常应回滚内存排水状态,防止准入与调度器状态分裂")
    void shouldRollbackDrainState_whenStandbyThrows() throws SchedulerException {
        doThrow(new SchedulerException("standby failed")).when(scheduler).standby();

        assertThatThrownBy(() -> shutdown.startDraining("maintenance"))
                .isInstanceOf(SchedulerException.class)
                .hasMessageContaining("standby failed");

        assertThat(shutdown.isDraining()).isFalse();
        assertThat(shutdown.status().reason()).isEqualTo("maintenance-rollback");
    }

    @Test
    @DisplayName("取消排水时 Quartz start 抛异常应恢复排水状态,防止误对外恢复流量")
    void shouldRestoreDrainState_whenStartThrows() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(false);
        shutdown.startDraining("maintenance");
        doThrow(new SchedulerException("start failed")).when(scheduler).start();

        assertThatThrownBy(() -> shutdown.stopDraining("resume"))
                .isInstanceOf(SchedulerException.class)
                .hasMessageContaining("start failed");

        assertThat(shutdown.isDraining()).isTrue();
        assertThat(shutdown.status().reason()).isEqualTo("resume-rollback");
    }

    @Test
    @DisplayName("人工排水与状态查询将 Quartz 错误翻译为系统错误")
    void shouldTranslateSchedulerFailures_forManualDrainControl() throws SchedulerException {
        SchedulerException statusCause = new SchedulerException("status unavailable");
        when(scheduler.isShutdown()).thenThrow(statusCause);
        assertSystemFailure(shutdown::manualStatus, statusCause);

        SchedulerException standbyCause = new SchedulerException("standby unavailable");
        doThrow(standbyCause).when(scheduler).standby();
        assertSystemFailure(shutdown::enableManualDrain, standbyCause);
        assertThat(shutdown.isDraining()).isFalse();

        Scheduler startScheduler = mock(Scheduler.class);
        TriggerGracefulShutdown stopping = new TriggerGracefulShutdown(startScheduler, new TriggerDrainState());
        when(startScheduler.isShutdown()).thenReturn(false);
        stopping.startDraining("setup");
        SchedulerException startCause = new SchedulerException("start unavailable");
        doThrow(startCause).when(startScheduler).start();
        assertSystemFailure(stopping::disableManualDrain, startCause);
        assertThat(stopping.isDraining()).isTrue();
    }

    @Test
    @DisplayName("人工排水开关与状态读取正常流转并记录 manual 来源")
    void shouldToggleManualDrainAndReadStatus() throws SchedulerException {
        when(scheduler.isShutdown()).thenReturn(false);
        when(scheduler.isInStandbyMode()).thenReturn(true, false);
        when(scheduler.isStarted()).thenReturn(true);

        shutdown.enableManualDrain();
        TriggerGracefulShutdown.TriggerDrainStatus enabled = shutdown.manualStatus();
        assertThat(enabled.draining()).isTrue();
        assertThat(enabled.reason()).isEqualTo("manual-enable");
        assertThat(enabled.schedulerStatus()).isEqualTo("STANDBY");

        shutdown.disableManualDrain();
        TriggerGracefulShutdown.TriggerDrainStatus disabled = shutdown.manualStatus();
        assertThat(disabled.draining()).isFalse();
        assertThat(disabled.reason()).isEqualTo("manual-disable");
        assertThat(disabled.schedulerStatus()).isEqualTo("STARTED");
    }

    private static void assertSystemFailure(Runnable action, SchedulerException cause) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(SystemException.class, error -> {
            assertThat(error.getCode()).isEqualTo(ResultCode.SYSTEM_ERROR);
            assertThat(error).hasCause(cause);
        });
    }

    @Test
    @DisplayName("并发调用 startDraining 与 stopDraining 时按锁串行执行，不出现准入开放但调度器停派的状态分裂")
    void shouldSerializeConcurrentStartAndStopDraining() throws Exception {
        when(scheduler.isShutdown()).thenReturn(false);
        CountDownLatch enteredStandby = new CountDownLatch(1);
        CountDownLatch releaseStandby = new CountDownLatch(1);
        List<String> schedulerOps = new CopyOnWriteArrayList<>();

        doAnswer(invocation -> {
                    schedulerOps.add("standby");
                    enteredStandby.countDown();
                    assertThat(releaseStandby.await(5, TimeUnit.SECONDS)).isTrue();
                    return null;
                })
                .when(scheduler)
                .standby();
        doAnswer(invocation -> {
                    schedulerOps.add("start");
                    return null;
                })
                .when(scheduler)
                .start();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> startDrainFuture = pool.submit(() -> {
                try {
                    shutdown.startDraining("maintenance");
                } catch (SchedulerException ex) {
                    throw new RuntimeException(ex);
                }
            });
            assertThat(enteredStandby.await(5, TimeUnit.SECONDS)).isTrue();

            Future<?> stopDrainFuture = pool.submit(() -> {
                try {
                    shutdown.stopDraining("resume");
                } catch (SchedulerException ex) {
                    throw new RuntimeException(ex);
                }
            });

            // 释放 standby 后，stopDraining 必须在 startDraining 彻底完成后才执行 start()
            releaseStandby.countDown();
            startDrainFuture.get(5, TimeUnit.SECONDS);
            stopDrainFuture.get(5, TimeUnit.SECONDS);

            assertThat(schedulerOps).containsExactly("standby", "start");
            assertThat(shutdown.isDraining()).isFalse();
        } finally {
            pool.shutdownNow();
        }
    }
}
