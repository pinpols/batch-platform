package io.github.pinpols.batch.worker.core.support;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotRequest;
import io.github.pinpols.batch.common.dto.StepRegistrySyncReceiptDto;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.worker.core.config.OrchestratorTaskClientProperties;
import io.github.pinpols.batch.worker.core.config.WorkerStepRegistryProperties;

/**
 * 通过控制面内部接口同步 {@code batch.step_registry} 的发布器（Phase 2.1 试点）。
 *
 * <p>支持多 Orchestrator 地址轮转故障转移；未确认结果（超时 / I/O / 5xx / 408 / 429）时必须先调用
 * {@code GET /internal/workers/step-registry/{module}} 对账，远端摘要一致时直接采用对账回执，禁止盲目重发覆盖。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "batch.worker.step-registry", name = "publisher", havingValue = "CONTROL_PLANE")
public class ControlPlaneStepRegistryPublisher implements StepRegistryPublisher {

    private final OrchestratorTaskClientProperties taskClientProperties;
    private final BatchSecurityProperties securityProperties;
    private final WorkerStepRegistryProperties stepRegistryProperties;
    private final ObjectProvider<RestClient.Builder> restClientBuilderProvider;
    private final AtomicReference<List<RestClient>> restClients = new AtomicReference<>();
    private final AtomicInteger endpointCursor = new AtomicInteger();

    public ControlPlaneStepRegistryPublisher(
            OrchestratorTaskClientProperties taskClientProperties,
            BatchSecurityProperties securityProperties,
            WorkerStepRegistryProperties stepRegistryProperties,
            ObjectProvider<RestClient.Builder> restClientBuilderProvider) {
        this.taskClientProperties = taskClientProperties;
        this.securityProperties = securityProperties;
        this.stepRegistryProperties = stepRegistryProperties;
        this.restClientBuilderProvider = restClientBuilderProvider;
    }

    @Override
    public WorkerStepRegistryProperties.PublisherMode mode() {
        return WorkerStepRegistryProperties.PublisherMode.CONTROL_PLANE;
    }

    @Override
    public StepRegistrySyncReceiptDto publish(StepRegistrySnapshotRequest snapshot) {
        int maxAttempts = Math.max(1, stepRegistryProperties.getMaxAttempts());
        long backoffMillis = Math.max(0L, stepRegistryProperties.getRetryBackoffMillis());
        String idempotencyKey = snapshot.module() + ":" + snapshot.snapshotSha256();

        RuntimeException lastException = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                StepRegistrySyncReceiptDto receipt = putSnapshot(snapshot, idempotencyKey);
                if (receipt != null && Objects.equals(snapshot.snapshotSha256(), receipt.snapshotSha256())) {
                    return receipt;
                }
                throw new IllegalStateException("Step registry sync receipt digest mismatch: module="
                        + snapshot.module()
                        + ", expected="
                        + snapshot.snapshotSha256()
                        + ", actual="
                        + (receipt == null ? null : receipt.snapshotSha256()));
            } catch (HttpClientErrorException ex) {
                if (!isUnconfirmedOrRetryableClientError(ex)) {
                    throw ex;
                }
                lastException = ex;
                StepRegistrySyncReceiptDto reconciled = tryReconcile(snapshot);
                if (reconciled != null) {
                    log.info(
                            "step registry unconfirmed PUT ({}) reconciled from control plane without resend: module={}, sha256={}, count={}",
                            ex.getStatusCode().value(),
                            snapshot.module(),
                            reconciled.snapshotSha256(),
                            reconciled.acceptedCount());
                    return reconciled;
                }
                if (attempt < maxAttempts) {
                    sleepQuietly(backoffMillis * attempt);
                }
            } catch (RuntimeException ex) {
                lastException = ex;
                StepRegistrySyncReceiptDto reconciled = tryReconcile(snapshot);
                if (reconciled != null) {
                    log.info(
                            "step registry unconfirmed PUT reconciled from control plane without resend: module={}, sha256={}, count={}",
                            snapshot.module(),
                            reconciled.snapshotSha256(),
                            reconciled.acceptedCount());
                    return reconciled;
                }
                if (attempt < maxAttempts) {
                    log.warn(
                            "step registry sync unconfirmed and remote digest differs, retrying: module={}, attempt={}/{}",
                            snapshot.module(),
                            attempt,
                            maxAttempts,
                            ex);
                    sleepQuietly(backoffMillis * attempt);
                }
            }
        }
        throw new IllegalStateException(
                "Failed to sync step registry snapshot via control plane for module " + snapshot.module(),
                lastException);
    }

    private static boolean isUnconfirmedOrRetryableClientError(HttpClientErrorException ex) {
        int code = ex.getStatusCode().value();
        return code == HttpStatus.REQUEST_TIMEOUT.value() || code == HttpStatus.TOO_MANY_REQUESTS.value();
    }

    private StepRegistrySyncReceiptDto putSnapshot(StepRegistrySnapshotRequest snapshot, String idempotencyKey) {
        RestClient.RequestBodySpec spec = nextClient()
                .put()
                .uri("/internal/workers/step-registry/{module}", snapshot.module())
                .contentType(MediaType.APPLICATION_JSON)
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, idempotencyKey);
        if (EmptyValues.hasText(securityProperties.getInternalSecret())) {
            spec = spec.header(CommonConstants.INTERNAL_SECRET_HEADER, securityProperties.getInternalSecret());
        }
        return spec.body(snapshot).retrieve().body(StepRegistrySyncReceiptDto.class);
    }

    private StepRegistrySyncReceiptDto tryReconcile(StepRegistrySnapshotRequest snapshot) {
        List<RestClient> clients = clients();
        int start = Math.floorMod(endpointCursor.get(), clients.size());
        for (int i = 0; i < clients.size(); i++) {
            RestClient client = clients.get((start + i) % clients.size());
            try {
                RestClient.RequestHeadersSpec<?> spec =
                        client.get().uri("/internal/workers/step-registry/{module}", snapshot.module());
                if (EmptyValues.hasText(securityProperties.getInternalSecret())) {
                    spec = spec.header(CommonConstants.INTERNAL_SECRET_HEADER, securityProperties.getInternalSecret());
                }
                StepRegistrySyncReceiptDto remote = spec.retrieve().body(StepRegistrySyncReceiptDto.class);
                if (remote != null && Objects.equals(snapshot.snapshotSha256(), remote.snapshotSha256())) {
                    return remote;
                }
                return null;
            } catch (RuntimeException reconcileEx) {
                log.warn("step registry reconciliation query failed: module={}", snapshot.module(), reconcileEx);
            }
        }
        return null;
    }

    private RestClient nextClient() {
        List<RestClient> list = clients();
        int idx = Math.floorMod(endpointCursor.getAndIncrement(), list.size());
        return list.get(idx);
    }

    private List<RestClient> clients() {
        List<RestClient> current = restClients.get();
        if (current != null) {
            return current;
        }
        List<String> urls = resolveBaseUrls();
        long connectTimeoutMs = Math.max(100, taskClientProperties.getConnectTimeoutMillis());
        Duration connectTimeout = Duration.ofMillis(connectTimeoutMs);
        HttpClient httpClient =
                HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        long readTimeoutMs = Math.max(100, taskClientProperties.getReadTimeoutMillis());
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));

        List<RestClient> built = new ArrayList<>(urls.size());
        for (String url : urls) {
            RestClient.Builder builder = restClientBuilderProvider.getIfAvailable(RestClient::builder);
            built.add(builder.baseUrl(url).requestFactory(requestFactory).build());
        }
        List<RestClient> immutable = List.copyOf(built);
        return restClients.compareAndSet(null, immutable) ? immutable : restClients.get();
    }

    private List<String> resolveBaseUrls() {
        List<String> urls = new ArrayList<>();
        if (taskClientProperties.getBaseUrls() != null) {
            for (String candidate : taskClientProperties.getBaseUrls()) {
                if (EmptyValues.hasText(candidate)) {
                    urls.add(candidate.trim());
                }
            }
        }
        if (EmptyValues.isEmpty(urls) && EmptyValues.hasText(taskClientProperties.getBaseUrl())) {
            urls.add(taskClientProperties.getBaseUrl().trim());
        }
        if (EmptyValues.isEmpty(urls)) {
            throw new IllegalStateException(
                    "batch.worker.task-client.base-url is required for CONTROL_PLANE step registry sync");
        }
        return urls;
    }

    private static void sleepQuietly(long millis) {
        if (millis <= 0L) {
            return;
        }
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
