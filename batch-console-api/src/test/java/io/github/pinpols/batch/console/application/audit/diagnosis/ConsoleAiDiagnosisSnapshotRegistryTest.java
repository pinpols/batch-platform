package io.github.pinpols.batch.console.application.audit.diagnosis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisOutcome;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.DiagnosisScenario;
import io.github.pinpols.batch.console.domain.audit.diagnosis.contract.EvidenceSnapshot;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

@DisplayName("诊断快照执行事实登记: 容量策略、共享降级、到期、租户隔离与并发")
class ConsoleAiDiagnosisSnapshotRegistryTest {

    private static final Instant NOW = Instant.parse("2026-12-16T12:00:00Z");
    private static final Duration RETENTION = Duration.ofHours(1);

    @Test
    @DisplayName("无共享存储且本地满容时逐出旧条目并发出容量告警")
    void shouldEvictOldEntryAndWarn_whenLocalRegistryFull() {
        MutableClock clock = new MutableClock(NOW);
        ConsoleAiDiagnosisSnapshotRegistry registry = new ConsoleAiDiagnosisSnapshotRegistry(clock, RETENTION, 1, null);
        Logger logger = (Logger) LoggerFactory.getLogger(ConsoleAiDiagnosisSnapshotRegistry.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            record(registry, "ta", "S-a", true, false);
            record(registry, "ta", "S-b", false, true);

            assertThat(registry.localEntryCount()).isEqualTo(1);
            assertThat(registry.find("ta", "S-a").isPresent()
                            ^ registry.find("ta", "S-b").isPresent())
                    .isTrue();
            assertThat(appender.list)
                    .anySatisfy(event -> assertThat(event.getFormattedMessage())
                            .contains("capacity reached")
                            .contains("maxEntries=1"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @DisplayName("本地容量满时通过共享存储仍可找回两项事实")
    void shouldKeepBothFactsReadableViaSharedStore_whenLocalCapacityIsOne() {
        InMemorySharedStore sharedStore = new InMemorySharedStore();
        ConsoleAiDiagnosisSnapshotRegistry registry =
                new ConsoleAiDiagnosisSnapshotRegistry(Clock.fixed(NOW, ZoneOffset.UTC), RETENTION, 1, sharedStore);
        record(registry, "ta", "S-a", true, false);
        record(registry, "ta", "S-b", false, true);

        assertThat(registry.localEntryCount()).isLessThanOrEqualTo(1);
        assertThat(registry.find("ta", "S-a"))
                .get()
                .extracting(
                        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::modelInvoked,
                        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::degraded)
                .containsExactly(true, false);
        assertThat(registry.find("ta", "S-b"))
                .get()
                .extracting(
                        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::modelInvoked,
                        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::degraded)
                .containsExactly(false, true);
    }

    @Test
    @DisplayName("共享存储写失败时降级保留本地事实并记录告警")
    void shouldFallbackToLocalStore_whenSharedWriteFails() {
        ConsoleAiDiagnosisSnapshotRegistry.SharedStore sharedStore =
                mock(ConsoleAiDiagnosisSnapshotRegistry.SharedStore.class);
        doThrow(new IllegalStateException("redis write failed"))
                .when(sharedStore)
                .save(anyString(), any(), any());
        when(sharedStore.find(anyString())).thenReturn(Optional.empty());
        ConsoleAiDiagnosisSnapshotRegistry registry =
                new ConsoleAiDiagnosisSnapshotRegistry(Clock.fixed(NOW, ZoneOffset.UTC), RETENTION, 10, sharedStore);
        Logger logger = (Logger) LoggerFactory.getLogger(ConsoleAiDiagnosisSnapshotRegistry.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            record(registry, "ta", "S-local", true, false);

            assertThat(registry.find("ta", "S-local")).get().satisfies(fact -> {
                assertThat(fact.modelInvoked()).isTrue();
                assertThat(fact.degraded()).isFalse();
            });
            assertThat(appender.list)
                    .anySatisfy(event -> assertThat(event.getFormattedMessage())
                            .contains("shared store")
                            .contains("IllegalStateException"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @DisplayName("本地事实到期失效,远端回填不重置原 expiresAt")
    void shouldExpireWithoutExtendingRemoteExpiry() {
        MutableClock clock = new MutableClock(NOW);
        InMemorySharedStore sharedStore = new InMemorySharedStore();
        ConsoleAiDiagnosisSnapshotRegistry producer =
                new ConsoleAiDiagnosisSnapshotRegistry(clock, Duration.ofSeconds(10), 10, sharedStore);
        record(producer, "ta", "S-shared", true, false);

        clock.set(NOW.plusSeconds(5));
        ConsoleAiDiagnosisSnapshotRegistry consumer =
                new ConsoleAiDiagnosisSnapshotRegistry(clock, Duration.ofSeconds(10), 10, sharedStore);
        assertThat(consumer.find("ta", "S-shared"))
                .get()
                .extracting(ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::expiresAt)
                .isEqualTo(NOW.plusSeconds(10));
        assertThat(consumer.localEntryCount()).isEqualTo(1);

        clock.set(NOW.plusSeconds(11));
        assertThat(consumer.find("ta", "S-shared")).isEmpty();
        assertThat(consumer.localEntryCount()).isZero();
        assertThat(producer.find("ta", "S-shared")).isEmpty();
    }

    @Test
    @DisplayName("不同租户相同引用互不串读,未知引用返回空")
    void shouldIsolateTenantsAndRejectUnknownReference() {
        ConsoleAiDiagnosisSnapshotRegistry registry =
                new ConsoleAiDiagnosisSnapshotRegistry(Clock.fixed(NOW, ZoneOffset.UTC), RETENTION, 10, null);
        record(registry, "ta", "S-same", true, false);
        record(registry, "tb", "S-same", false, true);

        assertThat(registry.find("ta", "S-same"))
                .get()
                .extracting(
                        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::modelInvoked,
                        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::degraded)
                .containsExactly(true, false);
        assertThat(registry.find("tb", "S-same"))
                .get()
                .extracting(
                        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::modelInvoked,
                        ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact::degraded)
                .containsExactly(false, true);
        assertThat(registry.find("tc", "S-same")).isEmpty();
        assertThat(registry.find("ta", "S-unknown")).isEmpty();
        assertThat(registry.find(" ", "S-same")).isEmpty();
        assertThat(registry.find("ta", " ")).isEmpty();
    }

    @Test
    @DisplayName("并发登记与读取不损坏状态且容量保持有界")
    void shouldRemainBoundedAndConsistentUnderConcurrency() throws Exception {
        ConsoleAiDiagnosisSnapshotRegistry registry =
                new ConsoleAiDiagnosisSnapshotRegistry(Clock.fixed(NOW, ZoneOffset.UTC), RETENTION, 64, null);
        int threads = 8;
        int entries = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int worker = t;
            futures.add(pool.submit(() -> {
                start.await();
                for (int i = 0; i < entries; i++) {
                    String ref = "S-worker-" + worker + "-" + i;
                    record(registry, "ta", ref, i % 2 == 0, i % 3 == 0);
                    registry.find("ta", ref);
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(10, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertThat(registry.localEntryCount()).isLessThanOrEqualTo(64);
        assertThat(registry.localEntryCount()).isPositive();
        for (int i = 0; i < entries; i++) {
            registry.find("ta", "S-worker-0-" + i);
        }
        assertThat(registry.localEntryCount()).isLessThanOrEqualTo(64);
    }

    @Test
    @DisplayName("容量为 0 时关闭登记与查询")
    void shouldDisableRegistry_whenMaxEntriesIsZero() {
        ConsoleAiDiagnosisSnapshotRegistry registry =
                new ConsoleAiDiagnosisSnapshotRegistry(Clock.fixed(NOW, ZoneOffset.UTC), RETENTION, 0, null);
        record(registry, "ta", "S-disabled", true, false);

        assertThat(registry.isEnabled()).isFalse();
        assertThat(registry.find("ta", "S-disabled")).isEmpty();
        assertThat(registry.localEntryCount()).isZero();
    }

    private static void record(
            ConsoleAiDiagnosisSnapshotRegistry registry,
            String tenantId,
            String snapshotRef,
            boolean modelInvoked,
            boolean degraded) {
        EvidenceSnapshot snapshot = new EvidenceSnapshot(
                EvidenceSnapshot.CURRENT_SCHEMA_VERSION,
                DiagnosisScenario.JOB_FAILED,
                snapshotRef,
                NOW,
                NOW.plusSeconds(60),
                List.of(),
                List.of(),
                List.of());
        registry.recordOutcome(
                tenantId, new DiagnosisOutcome(snapshot, List.of(), List.of(), degraded, null, modelInvoked));
    }

    private static final class InMemorySharedStore implements ConsoleAiDiagnosisSnapshotRegistry.SharedStore {

        private final Map<String, ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact> facts = new ConcurrentHashMap<>();

        @Override
        public void save(String key, ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact fact, Duration ttl) {
            facts.put(key, fact);
        }

        @Override
        public Optional<ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact> find(String key) {
            return Optional.ofNullable(facts.get(key));
        }
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> now;

        private MutableClock(Instant initial) {
            this.now = new AtomicReference<>(initial);
        }

        void set(Instant instant) {
            now.set(instant);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }
}
