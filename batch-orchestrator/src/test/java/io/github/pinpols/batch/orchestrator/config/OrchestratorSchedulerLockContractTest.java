package io.github.pinpols.batch.orchestrator.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ScheduledExecutorService;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;

import io.github.pinpols.batch.orchestrator.infrastructure.mq.OutboxPollScheduler;

import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * ARCH-20261113-04 / BE-ARCH-0101：守卫 Orchestrator 所有后台循环的身份与锁分类。
 *
 * <p>不再使用数量下限：登记清单就是精确基线，新增循环（@Scheduled 或编程式）必须显式登记并通过评审，删除循环时同步缩减清单即可。
 * 使用 class 元数据扫描而不是会评估 @ConditionalOnProperty 的组件扫描，避免条件装配的 @Scheduled 被静默漏检。
 */
@DisplayName("Orchestrator 后台循环身份与锁分类精确棘轮")
class OrchestratorSchedulerLockContractTest {

    private static final String ORCHESTRATOR_BASE_PACKAGE = "io.github.pinpols.batch.orchestrator";

    enum LoopKind {
        SCHEDULED_DISTRIBUTED_LOCK,
        SCHEDULED_PER_INSTANCE_LOCAL,
        PROGRAMMATIC_DISTRIBUTED_LOCK,
        PROGRAMMATIC_PER_INSTANCE_LOCAL
    }

    private record LoopSpec(String identity, LoopKind kind, String owner) {}

    /** 显式后台循环身份清单：新增/删除循环必须同步修改此清单（无数量下限）。 */
    private static final Map<String, LoopSpec> REGISTERED_LOOPS = registeredLoops();

    /** 持有 TaskScheduler 但只做一次性延迟触发的非周期类，显式豁免；新增必须登记为周期循环或加入此豁免。 */
    private static final Set<String> NON_PERIODIC_SCHEDULER_USERS = Set.of("WaitingPartitionDispatchKick");

    private static Map<String, LoopSpec> registeredLoops() {
        Map<String, LoopSpec> loops = new TreeMap<>();
        registerScheduled(
                loops,
                LoopKind.SCHEDULED_DISTRIBUTED_LOCK,
                "AlertEscalationScheduler#sweep",
                "AlertmanagerReemitScheduler#reemit",
                "AssetFreshnessPolicyScheduler#scan",
                "BatchBacklogMetricsScheduler#sample",
                "BatchDayCutoffScheduler#scheduledAdvance",
                "BatchDayOpenScheduler#scheduledOpen",
                "BatchDayReplayDispatcher#scheduledDispatch",
                "BatchDaySettleScheduler#scheduledSettle",
                "BatchDayWaitingReleaseScheduler#scheduledRelease",
                "CrossDayDependencyReconciler#scheduledReconcile",
                "DeadLetterAutoRetryScheduler#poll",
                "FileGovernanceArchiveCleanupScheduler#cleanupArchivedFiles",
                "FileGovernanceArrivalGroupScheduler#manageFileArrivalGroups",
                "FileGovernanceLatencyScheduler#collectLatencyMetrics",
                "FileGovernanceReconcileScheduler#reconcileObjectStorage",
                "JobDependencyWaitMetricsScheduler#sample",
                "JobDependencyWaitingLaunchReconciler#reconcile",
                "JobInstanceTimeoutEnforcer#enforce",
                "JobMonitoringScheduler#scan",
                "JobSlaScheduler#scanViolations",
                "OutboxArchiveScheduler#scheduledArchive",
                "PartitionLeaseReclaimScheduler#reclaimExpiredPartitions",
                "PartitionLeaseReclaimScheduler#redispatchUnclaimedReadyTasks",
                "PartitionLeaseReclaimScheduler#sweepOrphanRunningTasks",
                "QuotaRuntimeResetScheduler#scheduledReconcile",
                "QuotaRuntimeStateSnapshotScheduler#scheduledSnapshot",
                "ReadinessWaitReconciler#reconcile",
                "ReplayOperationPreviewTokenCleanupScheduler#scheduledCleanup",
                "ResultVersionRetentionScheduler#scheduledScan",
                "RetryScheduleScheduler#poll",
                "RuntimeConsistencyMetricsScheduler#sample",
                "SchedulerQueueBacklogMetricsScheduler#sample",
                "SensorPollScheduler#scheduledScan",
                "StaleCompensationCommandReconciler#reconcile",
                "StaleCreatedLaunchRecoveryScheduler#recover",
                "SuccessInstanceArchiveScheduler#scheduledArchive",
                "TaskTimeoutEnforcer#enforce",
                "TenantSchedulerSnapshotRecorder#persist",
                "TriggerLaunchContinuityMetricsScheduler#sample",
                "TriggerLaunchRecoveryScheduler#recover",
                "TriggerRequestLaunchReconciler#reconcile",
                "UploadSessionCleanupScheduler#cleanupOrphanUploadSessions",
                "WaitingPartitionDispatchScheduler#dispatchWaitingPartitions",
                "WorkerCapabilityTagsAuditScheduler#auditCapabilityTags",
                "WorkerDrainTimeoutScheduler#expireDrains",
                "WorkerHeartbeatTimeoutScheduler#markStaleWorkersOffline",
                "WorkflowArchiveScheduler#scheduledArchive",
                "WorkflowLaunchWaitReconciler#reconcile",
                "WorkflowMonitoringScheduler#scan",
                "WorkflowRunStuckReconciler#reconcile",
                "WorkflowValidatorReconciler#scheduledReconcile");
        registerScheduled(
                loops,
                LoopKind.SCHEDULED_PER_INSTANCE_LOCAL,
                "OrchestratorConfigInvalidationSubscriber#reconcileRevisionGap",
                "RedisShardAssignmentProvider#heartbeat");
        loops.put(
                "OutboxPollScheduler#poll",
                new LoopSpec(
                        "OutboxPollScheduler#poll",
                        LoopKind.PROGRAMMATIC_DISTRIBUTED_LOCK,
                        OutboxPollScheduler.class.getName()));
        return Map.copyOf(loops);
    }

    private static void registerScheduled(Map<String, LoopSpec> loops, LoopKind kind, String... identities) {
        for (String identity : identities) {
            loops.put(identity, new LoopSpec(identity, kind, identity.substring(0, identity.indexOf('#'))));
        }
    }

    @Test
    @DisplayName("基于 class 元数据发现的 @Scheduled 身份集合与锁分类必须与登记清单逐项一致")
    void shouldMatchRegisteredScheduledLoopIdentitiesAndLockClassification() throws Exception {
        Map<String, Boolean> discovered = discoverScheduledMethods(ORCHESTRATOR_BASE_PACKAGE);
        Map<String, LoopKind> registeredScheduled = new TreeMap<>();
        REGISTERED_LOOPS.values().stream()
                .filter(spec -> spec.kind() == LoopKind.SCHEDULED_DISTRIBUTED_LOCK
                        || spec.kind() == LoopKind.SCHEDULED_PER_INSTANCE_LOCAL)
                .forEach(spec -> registeredScheduled.put(spec.identity(), spec.kind()));

        assertThat(discovered.keySet())
                .as("新增 @Scheduled 循环必须登记到 Orchestrator 后台循环清单；删除循环时同步缩减清单")
                .containsExactlyInAnyOrderElementsOf(registeredScheduled.keySet());

        Set<String> mismatched = new TreeSet<>();
        discovered.forEach((identity, locked) -> {
            LoopKind expected = locked ? LoopKind.SCHEDULED_DISTRIBUTED_LOCK : LoopKind.SCHEDULED_PER_INSTANCE_LOCAL;
            if (registeredScheduled.get(identity) != expected) {
                mismatched.add(identity + " expected=" + registeredScheduled.get(identity) + " actual=" + expected);
            }
        });
        assertThat(mismatched).as("锁分类与 @SchedulerLock 实际注解不一致").isEmpty();
    }

    @Test
    @DisplayName("编程式后台循环必须登记，新增持有 TaskScheduler 的类不得绕过清单")
    void shouldDiscoverProgrammaticSchedulerUsersAndRequireRegistration() throws Exception {
        Set<String> schedulerUsers = discoverSchedulerHolderClasses(ORCHESTRATOR_BASE_PACKAGE);
        Set<String> expected = new TreeSet<>(NON_PERIODIC_SCHEDULER_USERS);
        expected.add(OutboxPollScheduler.class.getSimpleName());
        assertThat(schedulerUsers)
                .as("新增持有 TaskScheduler/ScheduledExecutorService 的生产类必须登记为周期循环或显式豁免")
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(REGISTERED_LOOPS)
                .containsEntry(
                        "OutboxPollScheduler#poll",
                        new LoopSpec(
                                "OutboxPollScheduler#poll",
                                LoopKind.PROGRAMMATIC_DISTRIBUTED_LOCK,
                                OutboxPollScheduler.class.getName()));
        boolean hasLockingTaskExecutor = Arrays.stream(OutboxPollScheduler.class.getDeclaredFields())
                .map(Field::getType)
                .anyMatch(LockingTaskExecutor.class::equals);
        assertThat(hasLockingTaskExecutor)
                .as("OutboxPollScheduler 必须通过 LockingTaskExecutor 持有分布式锁")
                .isTrue();
        assertThat(OutboxPollScheduler.class.getDeclaredMethod("poll")).isNotNull();
    }

    private static Map<String, Boolean> discoverScheduledMethods(String basePackage) throws Exception {
        Map<String, Boolean> discovered = new TreeMap<>();
        for (Class<?> type : productionClasses(basePackage)) {
            for (Class<?> current = type;
                    current != null && current != Object.class;
                    current = current.getSuperclass()) {
                for (Method method : current.getDeclaredMethods()) {
                    if (!AnnotatedElementUtils.hasAnnotation(method, Scheduled.class)) {
                        continue;
                    }
                    String identity = type.getSimpleName() + "#" + method.getName();
                    discovered.put(identity, AnnotatedElementUtils.hasAnnotation(method, SchedulerLock.class));
                }
            }
        }
        return discovered;
    }

    private static Set<String> discoverSchedulerHolderClasses(String basePackage) throws Exception {
        Set<String> holders = new TreeSet<>();
        for (Class<?> type : productionClasses(basePackage)) {
            for (Field field : type.getDeclaredFields()) {
                if (TaskScheduler.class.isAssignableFrom(field.getType())
                        || ScheduledExecutorService.class.isAssignableFrom(field.getType())) {
                    holders.add(type.getSimpleName());
                    break;
                }
            }
        }
        return holders;
    }

    private static Set<Class<?>> productionClasses(String basePackage) throws Exception {
        ClassLoader classLoader = OrchestratorSchedulerLockContractTest.class.getClassLoader();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(classLoader);
        SimpleMetadataReaderFactory metadataReaderFactory = new SimpleMetadataReaderFactory(classLoader);
        String resourcePattern = "classpath*:" + basePackage.replace('.', '/') + "/**/*.class";
        Set<Class<?>> classes = new TreeSet<>((left, right) -> left.getName().compareTo(right.getName()));
        for (Resource resource : resolver.getResources(resourcePattern)) {
            MetadataReader metadataReader = metadataReaderFactory.getMetadataReader(resource);
            String className = metadataReader.getClassMetadata().getClassName();
            if (className.endsWith("Test") || className.contains("$")) {
                continue;
            }
            classes.add(Class.forName(className, false, classLoader));
        }
        return classes;
    }
}
