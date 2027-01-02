package io.github.pinpols.batch.console.domain.observability.realtime;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.console.application.ops.ConsoleOpsSummaryPort;
import io.github.pinpols.batch.console.application.ops.ConsoleOpsSummaryRealtimePort;
import io.github.pinpols.batch.console.config.ConsoleAsyncConfiguration;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.shared.view.ConsoleOpsSummaryResponse;

import jakarta.annotation.PreDestroy;

/**
 * 控制台运维摘要实时流。
 *
 * <p>负责订阅首屏摘要，并在关键写操作后推送最新快照。等待期内的多次触发合并为单次读取；
 * 若在快照查询或发布执行期间再次收到变更，当前轮结束后自动补刷一次，避免遗漏最新状态。
 */
@Service
public class ConsoleOpsSummaryRealtimeStream implements ConsoleOpsSummaryRealtimePort {

    private static final String STREAM = "ops-summary";
    private static final String EVENT_TYPE = "ops-summary-updated";
    private static final long REFRESH_DEBOUNCE_MILLIS = 300L;

    private final ConsoleOpsSummaryPort opsApplicationService;
    private final ConsoleRealtimeEventHub realtimeEventHub;
    private final RealtimeEventBus realtimeEventBusPublisher;
    private final ConsoleRealtimeCursorFactory cursorFactory;
    private final TenantIdResolver tenantGuard;
    private final BatchDateTimeSupport dateTimeSupport;
    // 按租户维护防抖排队/执行中/执行期变脏状态；每轮结束在 finally 中按身份清理或补排一次。
    private final ConcurrentHashMap<String, RefreshSlot> refreshSlots = new ConcurrentHashMap<>();
    private final TaskScheduler scheduler;
    private volatile boolean shuttingDown;

    public ConsoleOpsSummaryRealtimeStream(
            ConsoleOpsSummaryPort opsApplicationService,
            ConsoleRealtimeEventHub realtimeEventHub,
            RealtimeEventBus realtimeEventBusPublisher,
            ConsoleRealtimeCursorFactory cursorFactory,
            TenantIdResolver tenantGuard,
            BatchDateTimeSupport dateTimeSupport,
            @Qualifier(ConsoleAsyncConfiguration.REALTIME_SCHEDULER) TaskScheduler scheduler) {
        this.opsApplicationService = opsApplicationService;
        this.realtimeEventHub = realtimeEventHub;
        this.realtimeEventBusPublisher = realtimeEventBusPublisher;
        this.cursorFactory = cursorFactory;
        this.tenantGuard = tenantGuard;
        this.dateTimeSupport = dateTimeSupport;
        this.scheduler = scheduler;
    }

    public void publishRefresh(String tenantId) {
        publishRefresh(tenantId, false);
    }

    private void publishRefresh(String tenantId, boolean force) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        Runnable publish = () -> {
            if (force) {
                publishSummarySnapshot(resolvedTenantId);
                return;
            }
            scheduleCoalescedRefresh(resolvedTenantId);
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publish.run();
                }
            });
            return;
        }
        publish.run();
    }

    public SseEmitter subscribe(String tenantId, Long heartbeatMillis) {
        return subscribe(tenantId, heartbeatMillis, true);
    }

    public SseEmitter subscribe(String tenantId, Long heartbeatMillis, boolean initialSnapshot) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        SseEmitter emitter = realtimeEventHub.subscribeAllEvents(resolvedTenantId, STREAM, heartbeatMillis);
        if (initialSnapshot) {
            try {
                publishRefresh(resolvedTenantId, true);
            } catch (RuntimeException | Error ex) {
                // 首帧查询或发布失败时控制器尚未返回 emitter，按订阅身份幂等撤销以释放名额、指标与心跳。
                realtimeEventHub.close(emitter);
                throw ex;
            }
        }
        return emitter;
    }

    @PreDestroy
    void shutdown() {
        shuttingDown = true;
        // scheduler 由 Spring 容器管理 (consoleRealtimeScheduler bean) — 这里只取消未触发的 debounce 任务。
        for (RefreshSlot slot : refreshSlots.values()) {
            ScheduledFuture<?> future = slot.future.getAndSet(null);
            if (future != null) {
                future.cancel(true);
            }
        }
        refreshSlots.clear();
    }

    private void scheduleCoalescedRefresh(String tenantId) {
        if (shuttingDown) {
            return;
        }
        refreshSlots.compute(tenantId, (key, existing) -> {
            if (shuttingDown) {
                return null;
            }
            if (existing != null) {
                if (existing.phase == RefreshPhase.QUEUED) {
                    ScheduledFuture<?> scheduled = existing.future.get();
                    if (scheduled == null || !scheduled.isDone()) {
                        return existing;
                    }
                } else {
                    existing.phase = RefreshPhase.RUNNING_DIRTY;
                    return existing;
                }
            }
            return createAndScheduleSlot(tenantId);
        });
    }

    private RefreshSlot createAndScheduleSlot(String tenantId) {
        RefreshSlot slot = new RefreshSlot(RefreshPhase.QUEUED);
        Instant scheduledAt = Instant.now().plus(Duration.ofMillis(REFRESH_DEBOUNCE_MILLIS));
        ScheduledFuture<?> future = scheduler.schedule(() -> executeRefreshSlot(tenantId, slot), scheduledAt);
        slot.future.set(future);
        if (shuttingDown) {
            ScheduledFuture<?> raced = slot.future.getAndSet(null);
            if (raced != null) {
                raced.cancel(true);
            }
        }
        return slot;
    }

    private void executeRefreshSlot(String tenantId, RefreshSlot slot) {
        boolean started = transitionToRunning(tenantId, slot);
        if (!started) {
            return;
        }
        try {
            publishSummarySnapshot(tenantId);
        } finally {
            completeOrReschedule(tenantId, slot);
        }
    }

    private boolean transitionToRunning(String tenantId, RefreshSlot slot) {
        AtomicReference<Boolean> started = new AtomicReference<>(Boolean.FALSE);
        refreshSlots.computeIfPresent(tenantId, (key, current) -> {
            if (current != slot || shuttingDown) {
                return current;
            }
            current.phase = RefreshPhase.RUNNING;
            started.set(Boolean.TRUE);
            return current;
        });
        return Boolean.TRUE.equals(started.get());
    }

    private void completeOrReschedule(String tenantId, RefreshSlot slot) {
        try {
            refreshSlots.computeIfPresent(tenantId, (key, current) -> {
                if (current != slot) {
                    return current;
                }
                if (shuttingDown) {
                    return null;
                }
                if (current.phase == RefreshPhase.RUNNING_DIRTY) {
                    return createAndScheduleSlot(tenantId);
                }
                return null;
            });
        } catch (RuntimeException | Error ex) {
            // 补刷调度抛错时 computeIfPresent 不会移除旧槽；按槽位身份精准清理，防止滞留 RUNNING_DIRTY 阻塞后续事件。
            refreshSlots.remove(tenantId, slot);
            throw ex;
        }
    }

    private void publishSummarySnapshot(String tenantId) {
        ConsoleOpsSummaryResponse summary = opsApplicationService.summary(tenantId);
        if (summary == null) {
            return;
        }
        String cursor = cursorFactory.nextCursor();
        Instant emittedAt = dateTimeSupport.nowInstant();
        ConsoleSseEvent event = new ConsoleSseEvent(tenantId, STREAM, EVENT_TYPE, cursor, summary, emittedAt);
        realtimeEventHub.publish(event);
        realtimeEventBusPublisher.publish(event);
    }

    public void publishSnapshot(String tenantId) {
        publishSummarySnapshot(tenantId);
    }

    private enum RefreshPhase {
        QUEUED,
        RUNNING,
        RUNNING_DIRTY
    }

    private static final class RefreshSlot {
        private RefreshPhase phase;
        private final AtomicReference<ScheduledFuture<?>> future = new AtomicReference<>();

        private RefreshSlot(RefreshPhase phase) {
            this.phase = phase;
        }
    }
}
