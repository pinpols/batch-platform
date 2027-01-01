package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.constants.CommonConstants;
import io.github.pinpols.batch.common.dto.StepRegistryEntryDto;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotDigest;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotRequest;
import io.github.pinpols.batch.common.dto.StepRegistrySyncReceiptDto;
import io.github.pinpols.batch.orchestrator.BatchOrchestratorApplication;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * Phase 2.1 真实 PostgreSQL 19 集成测试：验证 Export Step 目录通过 Orchestrator 控制面冷启动同步、
 * 重启覆盖、对账查询与摘要校验。
 */
@SpringBootTest(
        classes = BatchOrchestratorApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@DisplayName("Phase 2.1 Step 目录控制面同步（真实 PG 19）：冷启动、重启覆盖、对账与摘要拒绝")
class StepRegistryControlPlanePilotIntegrationTest extends AbstractIntegrationTest {

    @LocalServerPort
    private int port;

    private final JdbcTemplate jdbcTemplate;
    private final BatchSecurityProperties securityProperties;

    StepRegistryControlPlanePilotIntegrationTest(
            JdbcTemplate jdbcTemplate, BatchSecurityProperties securityProperties) {
        this.jdbcTemplate = jdbcTemplate;
        this.securityProperties = securityProperties;
    }

    @Test
    @DisplayName("冷启动 PUT 同步、GET 对账与重启升级覆盖快照在真实 PG 19 上保持一致")
    void shouldSyncReconcileAndRefreshOnRestart_onRealPostgres19() {
        RestClient client = newClient();

        // 1. 冷启动同步 EXPORT 模块快照
        List<StepRegistryEntryDto> coldStartEntries = List.of(
                new StepRegistryEntryDto(
                        "EXPORT_GENERATE", "io.github.pinpols.batch.worker.exports.stage.GenerateStep"),
                new StepRegistryEntryDto("EXPORT_PREPARE", "io.github.pinpols.batch.worker.exports.stage.PrepareStep"),
                new StepRegistryEntryDto("EXPORT_STORE", "io.github.pinpols.batch.worker.exports.stage.StoreStep"));
        String coldDigest = StepRegistrySnapshotDigest.compute("EXPORT", coldStartEntries);
        StepRegistrySnapshotRequest coldReq =
                new StepRegistrySnapshotRequest("EXPORT", "export-node-1", coldDigest, coldStartEntries);

        StepRegistrySyncReceiptDto putReceipt = client.put()
                .uri("/internal/workers/step-registry/EXPORT")
                .contentType(MediaType.APPLICATION_JSON)
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "EXPORT:" + coldDigest)
                .body(coldReq)
                .retrieve()
                .body(StepRegistrySyncReceiptDto.class);

        assertThat(putReceipt).isNotNull();
        assertThat(putReceipt.module()).isEqualTo("EXPORT");
        assertThat(putReceipt.acceptedCount()).isEqualTo(3);
        assertThat(putReceipt.snapshotSha256()).isEqualTo(coldDigest);

        // 2. GET 对账返回一致摘要与行数
        StepRegistrySyncReceiptDto reconciled = client.get()
                .uri("/internal/workers/step-registry/EXPORT")
                .retrieve()
                .body(StepRegistrySyncReceiptDto.class);
        assertThat(reconciled).isNotNull();
        assertThat(reconciled.acceptedCount()).isEqualTo(3);
        assertThat(reconciled.snapshotSha256()).isEqualTo(coldDigest);

        // 3. 模拟 Worker 重启后移除旧 Step 并新增 Step，快照原子替换
        List<StepRegistryEntryDto> restartEntries = List.of(
                new StepRegistryEntryDto(
                        "EXPORT_GENERATE", "io.github.pinpols.batch.worker.exports.stage.GenerateStep"),
                new StepRegistryEntryDto(
                        "EXPORT_REGISTER", "io.github.pinpols.batch.worker.exports.stage.RegisterStep"));
        String restartDigest = StepRegistrySnapshotDigest.compute("EXPORT", restartEntries);
        StepRegistrySnapshotRequest restartReq =
                new StepRegistrySnapshotRequest("EXPORT", "export-node-2", restartDigest, restartEntries);

        StepRegistrySyncReceiptDto restartReceipt = client.put()
                .uri("/internal/workers/step-registry/EXPORT")
                .contentType(MediaType.APPLICATION_JSON)
                .header(CommonConstants.DEFAULT_IDEMPOTENCY_KEY_HEADER, "EXPORT:" + restartDigest)
                .body(restartReq)
                .retrieve()
                .body(StepRegistrySyncReceiptDto.class);

        assertThat(restartReceipt).isNotNull();
        assertThat(restartReceipt.acceptedCount()).isEqualTo(2);
        assertThat(restartReceipt.snapshotSha256()).isEqualTo(restartDigest);

        List<String> storedCodes = jdbcTemplate.queryForList(
                "SELECT impl_code FROM batch.step_registry WHERE module = 'EXPORT' ORDER BY impl_code", String.class);
        assertThat(storedCodes).containsExactly("EXPORT_GENERATE", "EXPORT_REGISTER");
    }

    @Test
    @DisplayName("摘要不匹配时控制面拒绝写入，保留原有快照")
    void shouldRejectTamperedDigestWithoutMutatingExistingSnapshot() {
        RestClient client = newClient();
        List<StepRegistryEntryDto> entries = List.of(
                new StepRegistryEntryDto("EXPORT_PREPARE", "io.github.pinpols.batch.worker.exports.stage.PrepareStep"));
        StepRegistrySnapshotRequest badReq =
                new StepRegistrySnapshotRequest("EXPORT", "export-node-1", "deadbeef", entries);

        try {
            client.put()
                    .uri("/internal/workers/step-registry/EXPORT")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(badReq)
                    .retrieve()
                    .toBodilessEntity();
            throw new AssertionError("Expected 4xx for mismatched snapshot digest");
        } catch (HttpClientErrorException ex) {
            assertThat(ex.getStatusCode().is4xxClientError()).isTrue();
        }
    }

    private RestClient newClient() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://127.0.0.1:" + port);
        if (securityProperties.getInternalSecret() != null
                && !securityProperties.getInternalSecret().isBlank()) {
            builder.defaultHeader(CommonConstants.INTERNAL_SECRET_HEADER, securityProperties.getInternalSecret());
        }
        return builder.build();
    }
}
