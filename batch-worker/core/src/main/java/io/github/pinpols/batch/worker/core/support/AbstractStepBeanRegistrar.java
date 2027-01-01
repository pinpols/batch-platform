package io.github.pinpols.batch.worker.core.support;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.PlatformTransactionManager;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.dto.StepRegistryEntryDto;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotDigest;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotRequest;
import io.github.pinpols.batch.common.dto.StepRegistrySyncReceiptDto;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.mapper.StepRegistryMapper;

import jakarta.annotation.PreDestroy;

/**
 * 应用启动期把本模块注册到 Spring 上下文的 Step bean 集合同步到 {@code batch.step_registry}。
 *
 * <p>支持两种互斥提交路径：原 JDBC 直写（{@link JdbcStepRegistryPublisher}，保留为回退与非试点 Worker 默认路径）及控制面协调提交
 * （{@link ControlPlaneStepRegistryPublisher}，Phase 2.1 Export 试点）。通过构造器强校验确保同一实例内仅有一个活跃提交者，禁止双写；
 * 冷启动若因编排器晚就绪失败，按有界后台退避补同步。
 */
@Slf4j
public abstract class AbstractStepBeanRegistrar<T> {

    private static final int MAX_BACKGROUND_RESYNC_ATTEMPTS = 5;
    private static final long INITIAL_BACKGROUND_RESYNC_DELAY_SECONDS = 3L;

    private final ApplicationContext applicationContext;
    private final StepRegistryPublisher publisher;
    private final String module;
    private final String workerCode;
    private final List<BeanTypeBinding<?>> bindings;
    private volatile ScheduledExecutorService resyncScheduler;

    /** 单 bean 类型构造器（JDBC 兼容路径）。 */
    protected AbstractStepBeanRegistrar(
            ApplicationContext applicationContext,
            StepRegistryMapper stepRegistryMapper,
            PlatformTransactionManager transactionManager,
            Class<T> stepBeanType,
            String module,
            Function<T, String> implCodeExtractor) {
        this(
                applicationContext,
                List.of(new JdbcStepRegistryPublisher(stepRegistryMapper, transactionManager)),
                module,
                null,
                List.of(new BeanTypeBinding<>(stepBeanType, implCodeExtractor)));
    }

    /** 多 bean 类型构造器（JDBC 兼容路径）。 */
    protected AbstractStepBeanRegistrar(
            ApplicationContext applicationContext,
            StepRegistryMapper stepRegistryMapper,
            PlatformTransactionManager transactionManager,
            String module,
            List<BeanTypeBinding<?>> bindings) {
        this(
                applicationContext,
                List.of(new JdbcStepRegistryPublisher(stepRegistryMapper, transactionManager)),
                module,
                null,
                bindings);
    }

    /** 单 bean 类型构造器（支持互斥 StepRegistryPublisher 策略切换，Phase 2.1 试点入口）。 */
    protected AbstractStepBeanRegistrar(
            ApplicationContext applicationContext,
            List<StepRegistryPublisher> publishers,
            Class<T> stepBeanType,
            String module,
            String workerCode,
            Function<T, String> implCodeExtractor) {
        this(
                applicationContext,
                publishers,
                module,
                workerCode,
                List.of(new BeanTypeBinding<>(stepBeanType, implCodeExtractor)));
    }

    protected AbstractStepBeanRegistrar(
            ApplicationContext applicationContext,
            List<StepRegistryPublisher> publishers,
            String module,
            String workerCode,
            List<BeanTypeBinding<?>> bindings) {
        if (publishers == null || publishers.size() != 1) {
            int count = publishers == null ? 0 : publishers.size();
            throw new IllegalStateException(
                    "Expected exactly one active StepRegistryPublisher for module " + module + ", found: " + count);
        }
        this.applicationContext = applicationContext;
        this.publisher = publishers.getFirst();
        this.module = module;
        this.workerCode = workerCode;
        this.bindings = List.copyOf(bindings);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void registerStepBeansOnStartup() {
        LinkedHashSet<String> registeredCodes = new LinkedHashSet<>();
        StepRegistrySnapshotRequest request;
        try {
            request = buildSnapshot(registeredCodes);
        } catch (Exception ex) {
            log.error("step registry snapshot collection failed: module={}, mode={}", module, publisher.mode(), ex);
            return;
        }
        if (!tryPublishSnapshot(request, registeredCodes)) {
            scheduleBoundedResync(request, registeredCodes);
        }
    }

    @PreDestroy
    public void shutdownResyncScheduler() {
        ScheduledExecutorService scheduler = this.resyncScheduler;
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    private StepRegistrySnapshotRequest buildSnapshot(LinkedHashSet<String> registeredCodes) {
        Map<String, String> registeredOwners = new LinkedHashMap<>();
        List<StepRegistryEntryDto> entries = new ArrayList<>();
        for (BeanTypeBinding<?> binding : bindings) {
            collectOne(binding, registeredCodes, registeredOwners, entries);
        }
        entries.sort(Comparator.comparing(StepRegistryEntryDto::implCode));
        String snapshotSha256 = StepRegistrySnapshotDigest.compute(module, entries);
        return new StepRegistrySnapshotRequest(module, workerCode, snapshotSha256, List.copyOf(entries));
    }

    private boolean tryPublishSnapshot(StepRegistrySnapshotRequest request, LinkedHashSet<String> registeredCodes) {
        try {
            StepRegistrySyncReceiptDto receipt = publisher.publish(request);
            if (request.entries().isEmpty()) {
                log.info(
                        "step registry snapshot refreshed: module={}, mode={}, count=0 (no beans found)",
                        module,
                        publisher.mode());
                return true;
            }
            log.info(
                    "step registry snapshot refreshed: module={}, mode={}, count={}, sha256={}, implCodes={}",
                    module,
                    publisher.mode(),
                    receipt == null ? request.entries().size() : receipt.acceptedCount(),
                    receipt == null ? request.snapshotSha256() : receipt.snapshotSha256(),
                    registeredCodes);
            return true;
        } catch (Exception ex) {
            log.error("step registry snapshot failed: module={}, mode={}", module, publisher.mode(), ex);
            return false;
        }
    }

    private void scheduleBoundedResync(StepRegistrySnapshotRequest request, LinkedHashSet<String> registeredCodes) {
        shutdownResyncScheduler();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "step-registry-resync-" + module.toLowerCase());
            t.setDaemon(true);
            return t;
        });
        this.resyncScheduler = scheduler;
        AtomicInteger attempt = new AtomicInteger(0);
        scheduleNextResync(scheduler, request, registeredCodes, attempt);
    }

    private void scheduleNextResync(
            ScheduledExecutorService scheduler,
            StepRegistrySnapshotRequest request,
            LinkedHashSet<String> registeredCodes,
            AtomicInteger attempt) {
        int nextAttempt = attempt.incrementAndGet();
        if (nextAttempt > MAX_BACKGROUND_RESYNC_ATTEMPTS) {
            log.warn(
                    "step registry background resync exhausted after {} attempts: module={}",
                    MAX_BACKGROUND_RESYNC_ATTEMPTS,
                    module);
            scheduler.shutdown();
            return;
        }
        long delaySeconds = INITIAL_BACKGROUND_RESYNC_DELAY_SECONDS * nextAttempt;
        scheduler.schedule(
                () -> {
                    if (tryPublishSnapshot(request, registeredCodes)) {
                        scheduler.shutdown();
                    } else {
                        scheduleNextResync(scheduler, request, registeredCodes, attempt);
                    }
                },
                delaySeconds,
                TimeUnit.SECONDS);
    }

    private <B> void collectOne(
            BeanTypeBinding<B> binding,
            LinkedHashSet<String> registeredCodes,
            Map<String, String> registeredOwners,
            List<StepRegistryEntryDto> entries) {
        Map<String, B> beans = applicationContext.getBeansOfType(binding.beanType());
        for (B bean : beans.values()) {
            String code = binding.implCodeExtractor().apply(bean);
            if (EmptyValues.isBlank(code)) {
                continue;
            }
            String owner = bean.getClass().getName();
            String existingOwner = registeredOwners.putIfAbsent(code, owner);
            if (existingOwner != null) {
                throw new IllegalStateException("duplicate step implCode '"
                        + code
                        + "' in module "
                        + module
                        + ": "
                        + existingOwner
                        + " and "
                        + owner);
            }
            registeredCodes.add(code);
            entries.add(new StepRegistryEntryDto(code, owner));
        }
    }

    /** 单个 bean 类型 + 其 impl_code 提取器的绑定。 */
    public record BeanTypeBinding<B>(Class<B> beanType, Function<B, String> implCodeExtractor) {}
}
