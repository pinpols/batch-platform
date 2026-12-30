package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.console.BatchConsoleApiApplication;

@SpringBootTest(classes = BatchConsoleApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("Outbox 查询契约: 主表无重试记录发现、多状态过滤、关键字检索与租户隔离")
class OutboxQueryContractIntegrationTest extends AbstractMutationIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    @DisplayName("出箱主表可发现无重试记录的 FAILED/GIVE_UP 事件，并按 hasRetryRecord、eventId、keyword 与租户精确分页")
    void shouldDiscoverNoRetryRecordEventsAndSupportMultiStatusAndKeyword() throws Exception {
        String tenant = "outbox-evt-" + System.nanoTime();
        String otherTenant = tenant + "-other";

        Long failedNoRetryId = seedOutboxEvent(tenant, "TASK_DISPATCH", "ev_failed_no_retry", "FAILED", "trc-no-retry");
        Long giveUpNoRetryId = seedOutboxEvent(tenant, "TASK_DISPATCH", "ev_giveup_no_retry", "GIVE_UP", "trc-giveup");
        Long failedWithRetriesId =
                seedOutboxEvent(tenant, "WF_TERMINAL", "ev_failed_with_retry", "FAILED", "trc-with-retry");
        seedRetry(tenant, failedWithRetriesId, "FAILED", 1, "trc-with-retry");
        seedRetry(tenant, failedWithRetriesId, "EXHAUSTED", 2, "trc-with-retry");
        seedOutboxEvent(tenant, "TASK_DISPATCH", "ev_published", "PUBLISHED", "trc-ok");
        seedOutboxEvent(otherTenant, "TASK_DISPATCH", "ev_failed_no_retry", "FAILED", "trc-no-retry");

        String multiStatusBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-events")
                        .queryParam("tenantId", tenant)
                        .queryParam("publishStatuses", "FAILED,GIVE_UP")
                        .queryParam("pageNo", 1)
                        .queryParam("pageSize", 10)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode multiData = JSON.readTree(multiStatusBody).path("data");
        assertThat(multiData.path("total").asLong()).isEqualTo(3);
        assertThat(multiData.path("items").size()).isEqualTo(3);
        JsonNode withRetryItem = multiData.path("items").get(0);
        assertThat(withRetryItem.path("id").asLong()).isEqualTo(failedWithRetriesId);
        assertThat(withRetryItem.path("retryRecordCount").asInt()).isEqualTo(2);
        assertThat(withRetryItem.path("latestRetryStatus").asText()).isEqualTo("EXHAUSTED");
        assertThat(withRetryItem.path("republishable").asBoolean()).isTrue();

        String noRetryBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-events")
                        .queryParam("tenantId", tenant)
                        .queryParam("publishStatuses", "FAILED")
                        .queryParam("publishStatuses", "GIVE_UP")
                        .queryParam("hasRetryRecord", false)
                        .queryParam("pageNo", 1)
                        .queryParam("pageSize", 1)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode noRetryPage1 = JSON.readTree(noRetryBody).path("data");
        assertThat(noRetryPage1.path("total").asLong()).isEqualTo(2);
        assertThat(noRetryPage1.path("items").get(0).path("id").asLong()).isEqualTo(giveUpNoRetryId);
        assertThat(noRetryPage1.path("items").get(0).path("retryRecordCount").asInt())
                .isZero();
        assertThat(noRetryPage1.path("items").get(0).path("latestRetryStatus").isNull())
                .isTrue();
        assertThat(noRetryPage1.path("items").get(0).path("republishable").asBoolean())
                .isTrue();

        String byEventIdBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-events")
                        .queryParam("tenantId", tenant)
                        .queryParam("eventId", failedNoRetryId)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode byEventIdData = JSON.readTree(byEventIdBody).path("data");
        assertThat(byEventIdData.path("total").asLong()).isEqualTo(1);
        assertThat(byEventIdData.path("items").get(0).path("id").asLong()).isEqualTo(failedNoRetryId);

        String keywordBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-events")
                        .queryParam("tenantId", tenant)
                        .queryParam("keyword", "FAILED_NO_RETRY")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode keywordData = JSON.readTree(keywordBody).path("data");
        assertThat(keywordData.path("total").asLong()).isEqualTo(1);
        assertThat(keywordData.path("items").get(0).path("id").asLong()).isEqualTo(failedNoRetryId);

        String cursorFirstBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-events")
                        .queryParam("tenantId", tenant)
                        .queryParam("hasRetryRecord", false)
                        .queryParam("publishStatuses", "FAILED,GIVE_UP")
                        .queryParam("cursor", "")
                        .queryParam("pageSize", 1)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode cursorFirst = JSON.readTree(cursorFirstBody).path("data");
        String nextCursor = cursorFirst.path("nextCursor").asText();
        assertThat(nextCursor).isNotBlank();
        assertThat(cursorFirst.path("items").get(0).path("id").asLong()).isEqualTo(giveUpNoRetryId);

        String cursorSecondBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-events")
                        .queryParam("tenantId", tenant)
                        .queryParam("hasRetryRecord", false)
                        .queryParam("publishStatuses", "FAILED,GIVE_UP")
                        .queryParam("cursor", nextCursor)
                        .queryParam("pageSize", 1)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode cursorSecond = JSON.readTree(cursorSecondBody).path("data");
        assertThat(cursorSecond.path("items").get(0).path("id").asLong()).isEqualTo(failedNoRetryId);
    }

    @Test
    @DisplayName("出箱重试与投递日志支持多状态、关键字和事件 ID 服务端过滤，大样本前导干扰行不影响首屏命中")
    void shouldFilterOutboxRetriesAndDeliveriesAcrossLargeBacklogWithoutClientTruncation() throws Exception {
        String tenant = "outbox-multi-" + System.nanoTime();
        String otherTenant = tenant + "-other";

        Long targetFailedEventId = seedOutboxEvent(tenant, "TASK_DISPATCH", "ev_target_fail", "FAILED", "trc-target-1");
        seedRetry(tenant, targetFailedEventId, "FAILED", 1, "trc-target-1");
        seedDelivery(tenant, targetFailedEventId, "FAILED", "batch.tasks.fail", "trc-target-1");

        Long targetExhaustedEventId =
                seedOutboxEvent(tenant, "WF_TERMINAL", "ev_target_giveup", "GIVE_UP", "trc-target-2");
        seedRetry(tenant, targetExhaustedEventId, "EXHAUSTED", 5, "trc-target-2");
        seedDelivery(tenant, targetExhaustedEventId, "GIVE_UP", "batch.tasks.dead", "trc-target-2");

        // 写入超过默认页大小的 WAITING/PUBLISHED 噪音行，验证服务端先过滤再分页
        for (int i = 0; i < 60; i++) {
            Long noiseEventId = seedOutboxEvent(tenant, "NOISE", "ev-noise-" + i, "PUBLISHED", "trc-noise-" + i);
            seedRetry(tenant, noiseEventId, "WAITING", 1, "trc-noise-" + i);
            seedDelivery(tenant, noiseEventId, "PUBLISHED", "batch.noise", "trc-noise-" + i);
        }
        Long foreignEventId = seedOutboxEvent(otherTenant, "TASK_DISPATCH", "ev_target_fail", "FAILED", "trc-target-1");
        seedRetry(otherTenant, foreignEventId, "FAILED", 1, "trc-target-1");
        seedDelivery(otherTenant, foreignEventId, "FAILED", "batch.tasks.fail", "trc-target-1");

        String retriesCsvBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-retries")
                        .queryParam("tenantId", tenant)
                        .queryParam("retryStatuses", "FAILED,EXHAUSTED")
                        .queryParam("pageNo", 1)
                        .queryParam("pageSize", 10)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode retriesCsvData = JSON.readTree(retriesCsvBody).path("data");
        assertThat(retriesCsvData.path("total").asLong()).isEqualTo(2);
        assertThat(retriesCsvData.path("items").size()).isEqualTo(2);
        assertThat(List.of(
                        retriesCsvData.path("items").get(0).path("retryStatus").asText(),
                        retriesCsvData.path("items").get(1).path("retryStatus").asText()))
                .containsExactly("EXHAUSTED", "FAILED");
        assertThat(retriesCsvData.path("items").get(0).path("traceId").asText()).isEqualTo("trc-target-2");

        String retriesKeywordBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-retries")
                        .queryParam("tenantId", tenant)
                        .queryParam("retryStatuses", "FAILED,EXHAUSTED")
                        .queryParam("keyword", "TRC-TARGET-1")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode retriesKeywordData = JSON.readTree(retriesKeywordBody).path("data");
        assertThat(retriesKeywordData.path("total").asLong()).isEqualTo(1);
        assertThat(retriesKeywordData.path("items").get(0).path("outboxEventId").asLong())
                .isEqualTo(targetFailedEventId);

        String deliveriesCsvBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-deliveries")
                        .queryParam("tenantId", tenant)
                        .queryParam("deliveryStatuses", "FAILED,GIVE_UP")
                        .queryParam("pageNo", 1)
                        .queryParam("pageSize", 10)
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode deliveriesCsvData = JSON.readTree(deliveriesCsvBody).path("data");
        assertThat(deliveriesCsvData.path("total").asLong()).isEqualTo(2);
        assertThat(deliveriesCsvData.path("items").get(0).path("outboxEventId").asLong())
                .isEqualTo(targetExhaustedEventId);
        assertThat(deliveriesCsvData.path("items").get(1).path("outboxEventId").asLong())
                .isEqualTo(targetFailedEventId);

        String deliveriesByEventIdBody = client.get()
                .uri(b -> b.path("/api/console/queries/outbox-deliveries")
                        .queryParam("tenantId", tenant)
                        .queryParam("outboxEventId", targetFailedEventId)
                        .queryParam("keyword", "tasks.fail")
                        .build())
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(String.class)
                .returnResult()
                .getResponseBody();
        JsonNode deliveriesByEventIdData =
                JSON.readTree(deliveriesByEventIdBody).path("data");
        assertThat(deliveriesByEventIdData.path("total").asLong()).isEqualTo(1);
        assertThat(deliveriesByEventIdData
                        .path("items")
                        .get(0)
                        .path("outboxEventId")
                        .asLong())
                .isEqualTo(targetFailedEventId);
    }

    private Long seedOutboxEvent(
            String tenant, String eventType, String eventKey, String publishStatus, String traceId) {
        String insertEventSql = """
                insert into batch.outbox_event
                  (tenant_id, aggregate_type, aggregate_id, event_type, event_key, payload_json,
                   publish_status, publish_attempt, trace_id, priority)
                values (?, 'JOB_INSTANCE', 100, ?, ?, '{}'::jsonb, ?, 1, ?, 5)
                returning id
                """;
        return jdbcTemplate.queryForObject(
                insertEventSql, Long.class, tenant, eventType, eventKey, publishStatus, traceId);
    }

    private void seedRetry(String tenant, Long eventId, String retryStatus, int attempt, String traceId) {
        String insertRetrySql = """
                insert into batch.event_outbox_retry
                  (tenant_id, outbox_event_id, outbox_event_created_at, event_key, retry_status, retry_attempt, trace_id)
                select tenant_id, id, created_at, event_key, ?, ?, ?
                from batch.outbox_event
                where tenant_id = ? and id = ?
                """;
        jdbcTemplate.update(insertRetrySql, retryStatus, attempt, traceId, tenant, eventId);
    }

    private void seedDelivery(String tenant, Long eventId, String deliveryStatus, String targetTopic, String traceId) {
        String insertDeliverySql = """
                insert into batch.event_delivery_log
                  (tenant_id, outbox_event_id, outbox_event_created_at, event_type, event_key,
                   target_topic, delivery_status, delivery_attempt, trace_id)
                select tenant_id, id, created_at, event_type, event_key, ?, ?, 1, ?
                from batch.outbox_event
                where tenant_id = ? and id = ?
                """;
        jdbcTemplate.update(insertDeliverySql, targetTopic, deliveryStatus, traceId, tenant, eventId);
    }
}
