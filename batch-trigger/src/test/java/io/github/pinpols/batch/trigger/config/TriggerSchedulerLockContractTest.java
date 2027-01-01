package io.github.pinpols.batch.trigger.config;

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

import io.github.pinpols.batch.trigger.application.TriggerLaunchLagMonitor;
import io.github.pinpols.batch.trigger.application.TriggerOutboxRelay;

import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** BE-ARCH-0101：Trigger 后台循环身份与锁分类精确棘轮（无数量下限，class 元数据扫描不受 @Conditional 过滤）。 */
@DisplayName("Trigger 后台循环身份与锁分类精确棘轮")
class TriggerSchedulerLockContractTest {

    private static final String TRIGGER_BASE_PACKAGE = "io.github.pinpols.batch.trigger";

    enum LoopKind {
        SCHEDULED_DISTRIBUTED_LOCK,
        SCHEDULED_PER_INSTANCE_LOCAL,
        PROGRAMMATIC_DISTRIBUTED_LOCK,
        PROGRAMMATIC_PER_INSTANCE_LOCAL
    }

    private static final Map<String, LoopKind> REGISTERED = Map.of(
            "TriggerMisfirePendingReconciler#reconcile", LoopKind.SCHEDULED_DISTRIBUTED_LOCK,
            "ReadinessWaitSweeper#sweep", LoopKind.SCHEDULED_DISTRIBUTED_LOCK,
            "TriggerReconciler#reconcile", LoopKind.SCHEDULED_DISTRIBUTED_LOCK,
            "TriggerOutboxRelay#poll", LoopKind.PROGRAMMATIC_DISTRIBUTED_LOCK,
            "TriggerLaunchLagMonitor#sampleSafely", LoopKind.PROGRAMMATIC_PER_INSTANCE_LOCAL);

    /** 持有 TaskScheduler 但只做一次性延迟触发的非周期类，显式豁免。 */
    private static final Set<String> NON_PERIODIC_SCHEDULER_USERS = Set.of("QuartzMisfireRecoveryListener");

    @Test
    @DisplayName("已发现的 Trigger @Scheduled 身份与锁分类必须与登记清单逐项一致")
    void shouldMatchRegisteredTriggerScheduledLoops() throws Exception {
        Map<String, LoopKind> discovered = discoverScheduledMethods();
        Map<String, LoopKind> registeredScheduled = new TreeMap<>();
        REGISTERED.forEach((identity, kind) -> {
            if (kind == LoopKind.SCHEDULED_DISTRIBUTED_LOCK || kind == LoopKind.SCHEDULED_PER_INSTANCE_LOCAL) {
                registeredScheduled.put(identity, kind);
            }
        });
        assertThat(discovered)
                .as("新增/删除 Trigger @Scheduled 循环必须同步更新登记清单")
                .containsExactlyInAnyOrderEntriesOf(registeredScheduled);
    }

    @Test
    @DisplayName("编程式后台循环必须登记，新增持有 TaskScheduler 的类不得绕过清单")
    void shouldDiscoverProgrammaticTriggerSchedulerUsersAndRequireRegistration() throws Exception {
        Set<String> schedulerUsers = discoverSchedulerHolderClasses();
        Set<String> expected = new TreeSet<>(NON_PERIODIC_SCHEDULER_USERS);
        expected.add(TriggerOutboxRelay.class.getSimpleName());
        expected.add(TriggerLaunchLagMonitor.class.getSimpleName());
        assertThat(schedulerUsers)
                .as("新增持有 TaskScheduler/ScheduledExecutorService 的生产类必须登记为周期循环或显式豁免")
                .containsExactlyInAnyOrderElementsOf(expected);
        assertThat(REGISTERED)
                .containsEntry("TriggerOutboxRelay#poll", LoopKind.PROGRAMMATIC_DISTRIBUTED_LOCK)
                .containsEntry("TriggerLaunchLagMonitor#sampleSafely", LoopKind.PROGRAMMATIC_PER_INSTANCE_LOCAL);
        boolean relayHasLock = Arrays.stream(TriggerOutboxRelay.class.getDeclaredFields())
                .map(Field::getType)
                .anyMatch(LockingTaskExecutor.class::equals);
        assertThat(relayHasLock)
                .as("TriggerOutboxRelay 必须依赖 LockingTaskExecutor")
                .isTrue();
        assertThat(TriggerOutboxRelay.class.getDeclaredMethod("poll")).isNotNull();
        assertThat(TriggerLaunchLagMonitor.class.getDeclaredMethod("sampleSafely"))
                .isNotNull();
    }

    private static Map<String, LoopKind> discoverScheduledMethods() throws Exception {
        Map<String, LoopKind> discovered = new TreeMap<>();
        for (Class<?> type : productionClasses()) {
            for (Class<?> current = type;
                    current != null && current != Object.class;
                    current = current.getSuperclass()) {
                for (Method method : current.getDeclaredMethods()) {
                    if (!AnnotatedElementUtils.hasAnnotation(method, Scheduled.class)) {
                        continue;
                    }
                    discovered.put(
                            type.getSimpleName() + "#" + method.getName(),
                            AnnotatedElementUtils.hasAnnotation(method, SchedulerLock.class)
                                    ? LoopKind.SCHEDULED_DISTRIBUTED_LOCK
                                    : LoopKind.SCHEDULED_PER_INSTANCE_LOCAL);
                }
            }
        }
        return discovered;
    }

    private static Set<String> discoverSchedulerHolderClasses() throws Exception {
        Set<String> holders = new TreeSet<>();
        for (Class<?> type : productionClasses()) {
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

    private static Set<Class<?>> productionClasses() throws Exception {
        ClassLoader classLoader = TriggerSchedulerLockContractTest.class.getClassLoader();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(classLoader);
        SimpleMetadataReaderFactory metadataReaderFactory = new SimpleMetadataReaderFactory(classLoader);
        String resourcePattern = "classpath*:" + TRIGGER_BASE_PACKAGE.replace('.', '/') + "/**/*.class";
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
