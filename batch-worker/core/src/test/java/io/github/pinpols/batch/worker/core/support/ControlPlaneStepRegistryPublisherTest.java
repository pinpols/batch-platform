package io.github.pinpols.batch.worker.core.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.sun.net.httpserver.HttpServer;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.dto.StepRegistryEntryDto;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotDigest;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotRequest;
import io.github.pinpols.batch.common.dto.StepRegistrySyncReceiptDto;
import io.github.pinpols.batch.worker.core.config.OrchestratorTaskClientProperties;
import io.github.pinpols.batch.worker.core.config.WorkerStepRegistryProperties;
import io.github.pinpols.batch.worker.core.mapper.StepRegistryMapper;

@DisplayName("Phase 2.1 Step 目录控制面发布器：对账防重发、双提交者互斥与 JDBC 回退")
class ControlPlaneStepRegistryPublisherTest {

    private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    @DisplayName("PUT 未确认但远端已落库时，先 GET 对账命中摘要直接返回，禁止重复 PUT")
    void shouldReconcileWithoutResend_whenPutUnconfirmedButRemoteMatches() throws Exception {
        List<StepRegistryEntryDto> entries = List.of(
                new StepRegistryEntryDto("EXPORT_GENERATE", "com.example.GenerateStep"),
                new StepRegistryEntryDto("EXPORT_STORE", "com.example.StoreStep"));
        String digest = StepRegistrySnapshotDigest.compute("EXPORT", entries);
        StepRegistrySnapshotRequest request =
                new StepRegistrySnapshotRequest("EXPORT", "export-node-1", digest, entries);

        AtomicInteger putCount = new AtomicInteger();
        AtomicInteger getCount = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/internal/workers/step-registry/EXPORT", exchange -> {
            if ("PUT".equals(exchange.getRequestMethod())) {
                putCount.incrementAndGet();
                // 模拟服务端已提交但网关返回 503（未确认结果）
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            if ("GET".equals(exchange.getRequestMethod())) {
                getCount.incrementAndGet();
                StepRegistrySyncReceiptDto receipt =
                        new StepRegistrySyncReceiptDto("EXPORT", entries.size(), digest, Instant.now());
                byte[] body = MAPPER.writeValueAsBytes(receipt);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
                return;
            }
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
        });
        server.start();
        try {
            ControlPlaneStepRegistryPublisher publisher =
                    newPublisher(server.getAddress().getPort());
            StepRegistrySyncReceiptDto receipt = publisher.publish(request);

            assertThat(receipt.module()).isEqualTo("EXPORT");
            assertThat(receipt.acceptedCount()).isEqualTo(2);
            assertThat(receipt.snapshotSha256()).isEqualTo(digest);
            assertThat(putCount.get()).isEqualTo(1);
            assertThat(getCount.get()).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("PUT 未确认且对账发现远端摘要不一致时，执行退避重试并成功")
    void shouldRetryPut_whenReconcileShowsRemoteDigestMismatch() throws Exception {
        List<StepRegistryEntryDto> entries =
                List.of(new StepRegistryEntryDto("EXPORT_PREPARE", "com.example.PrepareStep"));
        String digest = StepRegistrySnapshotDigest.compute("EXPORT", entries);
        StepRegistrySnapshotRequest request =
                new StepRegistrySnapshotRequest("EXPORT", "export-node-1", digest, entries);

        AtomicInteger putCount = new AtomicInteger();
        AtomicInteger getCount = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/internal/workers/step-registry/EXPORT", exchange -> {
            if ("PUT".equals(exchange.getRequestMethod())) {
                int attempt = putCount.incrementAndGet();
                if (attempt == 1) {
                    exchange.sendResponseHeaders(500, -1);
                    exchange.close();
                    return;
                }
                StepRegistrySyncReceiptDto receipt =
                        new StepRegistrySyncReceiptDto("EXPORT", entries.size(), digest, Instant.now());
                byte[] body = MAPPER.writeValueAsBytes(receipt);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
                return;
            }
            if ("GET".equals(exchange.getRequestMethod())) {
                getCount.incrementAndGet();
                StepRegistrySyncReceiptDto stale =
                        new StepRegistrySyncReceiptDto("EXPORT", 0, "stale-digest", Instant.now());
                byte[] body = MAPPER.writeValueAsBytes(stale);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
                return;
            }
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
        });
        server.start();
        try {
            ControlPlaneStepRegistryPublisher publisher =
                    newPublisher(server.getAddress().getPort());
            StepRegistrySyncReceiptDto receipt = publisher.publish(request);

            assertThat(receipt.snapshotSha256()).isEqualTo(digest);
            assertThat(putCount.get()).isEqualTo(2);
            assertThat(getCount.get()).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("存在两个活跃发布器时快速失败，禁止双提交者并行生效")
    void shouldFailFast_whenMultiplePublishersActive() {
        ApplicationContext ctx = mock(ApplicationContext.class);
        StepRegistryPublisher p1 = mock(StepRegistryPublisher.class);
        StepRegistryPublisher p2 = mock(StepRegistryPublisher.class);

        assertThatThrownBy(() -> new TestStepBeanRegistrar(ctx, List.of(p1, p2)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Expected exactly one active StepRegistryPublisher");
    }

    @Test
    @DisplayName("JDBC 回退发布器保留原 deleteByModule + insertEntry 事务行为")
    void shouldFallbackToJdbcPublisher_whenConfigured() {
        StepRegistryMapper mapper = mock(StepRegistryMapper.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(org.mockito.ArgumentMatchers.any())).thenReturn(new SimpleTransactionStatus());
        JdbcStepRegistryPublisher jdbcPublisher = new JdbcStepRegistryPublisher(mapper, txManager);

        ApplicationContext ctx = mock(ApplicationContext.class);
        when(ctx.getBeansOfType(DummyStep.class)).thenReturn(Map.of("s1", new DummyStep("EXPORT_PREPARE")));

        TestStepBeanRegistrar registrar = new TestStepBeanRegistrar(ctx, List.of(jdbcPublisher));
        registrar.registerStepBeansOnStartup();

        verify(mapper).acquireModuleLock("EXPORT");
        verify(mapper).deleteByModule("EXPORT");
        verify(mapper).insertEntry("EXPORT", "EXPORT_PREPARE", DummyStep.class.getName());
    }

    @Test
    @DisplayName("网关返回 408 Request Timeout 时先执行 GET 对账，摘要一致则不重发 PUT")
    void shouldReconcileWithoutResend_whenPutReturns408RequestTimeout() throws Exception {
        List<StepRegistryEntryDto> entries =
                List.of(new StepRegistryEntryDto("EXPORT_GENERATE", "com.example.GenerateStep"));
        String digest = StepRegistrySnapshotDigest.compute("EXPORT", entries);
        StepRegistrySnapshotRequest request =
                new StepRegistrySnapshotRequest("EXPORT", "export-node-1", digest, entries);

        AtomicInteger putCount = new AtomicInteger();
        AtomicInteger getCount = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/internal/workers/step-registry/EXPORT", exchange -> {
            if ("PUT".equals(exchange.getRequestMethod())) {
                putCount.incrementAndGet();
                exchange.sendResponseHeaders(408, -1);
                exchange.close();
                return;
            }
            if ("GET".equals(exchange.getRequestMethod())) {
                getCount.incrementAndGet();
                StepRegistrySyncReceiptDto receipt =
                        new StepRegistrySyncReceiptDto("EXPORT", entries.size(), digest, Instant.now());
                byte[] body = MAPPER.writeValueAsBytes(receipt);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
                return;
            }
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
        });
        server.start();
        try {
            ControlPlaneStepRegistryPublisher publisher =
                    newPublisher(server.getAddress().getPort());
            StepRegistrySyncReceiptDto receipt = publisher.publish(request);
            assertThat(receipt.snapshotSha256()).isEqualTo(digest);
            assertThat(putCount.get()).isEqualTo(1);
            assertThat(getCount.get()).isEqualTo(1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("配置多个 baseUrls 时首节点故障可轮转故障转移到健康节点")
    void shouldFailoverAcrossBaseUrls_whenPrimaryEndpointFails() throws Exception {
        List<StepRegistryEntryDto> entries = List.of(new StepRegistryEntryDto("EXPORT_STORE", "com.example.StoreStep"));
        String digest = StepRegistrySnapshotDigest.compute("EXPORT", entries);
        StepRegistrySnapshotRequest request =
                new StepRegistrySnapshotRequest("EXPORT", "export-node-1", digest, entries);

        HttpServer badServer = HttpServer.create(new InetSocketAddress(0), 0);
        badServer.createContext("/internal/workers/step-registry/EXPORT", exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        badServer.start();

        HttpServer goodServer = HttpServer.create(new InetSocketAddress(0), 0);
        goodServer.createContext("/internal/workers/step-registry/EXPORT", exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                StepRegistrySyncReceiptDto stale = new StepRegistrySyncReceiptDto("EXPORT", 0, "stale", Instant.now());
                byte[] body = MAPPER.writeValueAsBytes(stale);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
                return;
            }
            StepRegistrySyncReceiptDto receipt =
                    new StepRegistrySyncReceiptDto("EXPORT", entries.size(), digest, Instant.now());
            byte[] body = MAPPER.writeValueAsBytes(receipt);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        goodServer.start();
        try {
            OrchestratorTaskClientProperties taskProps = new OrchestratorTaskClientProperties();
            taskProps.setBaseUrls(List.of(
                    "http://127.0.0.1:" + badServer.getAddress().getPort(),
                    "http://127.0.0.1:" + goodServer.getAddress().getPort()));
            taskProps.setConnectTimeoutMillis(2000);
            taskProps.setReadTimeoutMillis(2000);
            BatchSecurityProperties secProps = new BatchSecurityProperties();
            secProps.setInternalSecret("test-secret");
            WorkerStepRegistryProperties stepProps = new WorkerStepRegistryProperties();
            stepProps.setPublisher(WorkerStepRegistryProperties.PublisherMode.CONTROL_PLANE);
            stepProps.setMaxAttempts(3);
            stepProps.setRetryBackoffMillis(10L);
            @SuppressWarnings("unchecked")
            ObjectProvider<RestClient.Builder> provider = mock(ObjectProvider.class);
            when(provider.getIfAvailable(org.mockito.ArgumentMatchers.any())).thenReturn(RestClient.builder());

            ControlPlaneStepRegistryPublisher publisher =
                    new ControlPlaneStepRegistryPublisher(taskProps, secProps, stepProps, provider);
            StepRegistrySyncReceiptDto receipt = publisher.publish(request);
            assertThat(receipt.snapshotSha256()).isEqualTo(digest);
            assertThat(receipt.acceptedCount()).isEqualTo(1);
        } finally {
            badServer.stop(0);
            goodServer.stop(0);
        }
    }

    @SuppressWarnings("unchecked")
    private static ControlPlaneStepRegistryPublisher newPublisher(int port) {
        OrchestratorTaskClientProperties taskProps = new OrchestratorTaskClientProperties();
        taskProps.setBaseUrl("http://127.0.0.1:" + port);
        taskProps.setConnectTimeoutMillis(2000);
        taskProps.setReadTimeoutMillis(2000);

        BatchSecurityProperties secProps = new BatchSecurityProperties();
        secProps.setInternalSecret("test-secret");

        WorkerStepRegistryProperties stepProps = new WorkerStepRegistryProperties();
        stepProps.setPublisher(WorkerStepRegistryProperties.PublisherMode.CONTROL_PLANE);
        stepProps.setMaxAttempts(3);
        stepProps.setRetryBackoffMillis(10L);

        ObjectProvider<RestClient.Builder> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(org.mockito.ArgumentMatchers.any())).thenReturn(RestClient.builder());

        return new ControlPlaneStepRegistryPublisher(taskProps, secProps, stepProps, provider);
    }

    private record DummyStep(String implCode) {}

    private static final class TestStepBeanRegistrar extends AbstractStepBeanRegistrar<DummyStep> {
        TestStepBeanRegistrar(ApplicationContext applicationContext, List<StepRegistryPublisher> publishers) {
            super(applicationContext, publishers, DummyStep.class, "EXPORT", "export-node-1", DummyStep::implCode);
        }
    }
}
