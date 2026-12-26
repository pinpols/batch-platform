package io.github.pinpols.batch.trigger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.pinpols.batch.common.enums.OutboxPublishStatus;
import io.github.pinpols.batch.common.persistence.entity.TriggerOutboxEventEntity;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;
import io.github.pinpols.batch.trigger.BatchTriggerApplication;
import io.github.pinpols.batch.trigger.domain.param.TriggerOutboxEventClaimPendingBatchParam;
import io.github.pinpols.batch.trigger.domain.param.TriggerOutboxEventMarkFailedParam;
import io.github.pinpols.batch.trigger.mapper.TriggerOutboxEventMapper;

@SpringBootTest(classes = BatchTriggerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DisplayName("Trigger Outbox 原子领取与轮次围栏:退避期不可提前重领、双连接互不争抢、旧投递者不得回写")
class TriggerOutboxClaimFenceMapperIntegrationTest extends AbstractIntegrationTest {

    private final TriggerOutboxEventMapper mapper;
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate requiresNewTx;

    @Autowired
    TriggerOutboxClaimFenceMapperIntegrationTest(
            TriggerOutboxEventMapper mapper, JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager) {
        this.mapper = mapper;
        this.jdbcTemplate = jdbcTemplate;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    @Transactional
    @DisplayName("状态从 PUBLISHING 回收再领取后，旧成功/失败回写均应被拒绝")
    void shouldRejectStalePublisherAfterReclaim() {
        String tenantId = "outbox-fence-" + UUID.randomUUID();
        String requestId = "request-" + UUID.randomUUID();
        TriggerOutboxEventEntity event =
                seedOutboxEvent(tenantId, requestId, "{}", Instant.now().minusSeconds(10));

        String firstToken = UUID.randomUUID().toString();
        List<TriggerOutboxEventEntity> firstClaim = mapper.claimPendingBatch(claimDue(Instant.now(), firstToken));
        assertThat(firstClaim).extracting(TriggerOutboxEventEntity::getId).contains(event.getId());

        String expireClaimSql = """
                update batch.trigger_outbox_event
                set updated_at = CURRENT_TIMESTAMP - interval '1 day' where id = ?
                """;
        jdbcTemplate.update(expireClaimSql, event.getId());
        int recovered = mapper.resetStalePublishing(
                OutboxPublishStatus.PUBLISHING.code(),
                OutboxPublishStatus.FAILED.code(),
                "stale publishing test recovery",
                60);
        assertThat(recovered).isGreaterThanOrEqualTo(1);

        String secondToken = UUID.randomUUID().toString();
        List<TriggerOutboxEventEntity> secondClaim = mapper.claimPendingBatch(claimDue(Instant.now(), secondToken));
        assertThat(secondClaim).extracting(TriggerOutboxEventEntity::getId).contains(event.getId());

        String selectStatusSql = "select publish_status from batch.trigger_outbox_event where id = ?";
        String currentStatus = jdbcTemplate.queryForObject(selectStatusSql, String.class, event.getId());
        assertThat(currentStatus).isEqualTo(OutboxPublishStatus.PUBLISHING.code());
        String selectTokenSql = "select publish_claim_token::text from batch.trigger_outbox_event where id = ?";
        String currentToken = jdbcTemplate.queryForObject(selectTokenSql, String.class, event.getId());
        assertThat(currentToken).isEqualTo(secondToken);

        TriggerOutboxEventMarkFailedParam staleFailure = TriggerOutboxEventMarkFailedParam.builder()
                .id(event.getId())
                .status(OutboxPublishStatus.FAILED.code())
                .lastError("old publisher failure")
                .nextPublishAt(Instant.now())
                .publishingStatus(OutboxPublishStatus.PUBLISHING.code())
                .claimToken(firstToken)
                .build();
        assertThat(mapper.markFailed(staleFailure)).isZero();

        int staleUpdated = mapper.markPublishedBatch(
                List.of(event.getId()),
                OutboxPublishStatus.PUBLISHED.code(),
                OutboxPublishStatus.PUBLISHING.code(),
                firstToken);
        assertThat(staleUpdated).isZero();

        int currentUpdated = mapper.markPublishedBatch(
                List.of(event.getId()),
                OutboxPublishStatus.PUBLISHED.code(),
                OutboxPublishStatus.PUBLISHING.code(),
                secondToken);
        assertThat(currentUpdated).isEqualTo(1);

        TriggerOutboxEventEntity published =
                mapper.selectByTenantAndRequest(tenantId, requestId).get(0);
        assertThat(published.getPublishStatus()).isEqualTo(OutboxPublishStatus.PUBLISHED.code());
        assertThat(published.getPublishAttempt()).isZero();
        assertThat(published.getPublishClaimToken()).isNull();

        String archiveSql = """
                insert into archive.trigger_outbox_event_archive
                select * from batch.trigger_outbox_event where id = ?
                """;
        int archived = jdbcTemplate.update(archiveSql, event.getId());
        assertThat(archived).isEqualTo(1);
        String selectArchivedStatusSql = "select publish_status from archive.trigger_outbox_event_archive where id = ?";
        String archivedStatus = jdbcTemplate.queryForObject(selectArchivedStatusSql, String.class, event.getId());
        assertThat(archivedStatus).isEqualTo(OutboxPublishStatus.PUBLISHED.code());
    }

    @Test
    @DisplayName("双连接并发领取不重叠，失败退避期内禁止提前重领，到期后返回最新 publish_attempt 并可收敛 GIVE_UP")
    void shouldPreventEarlyReclaimDuringBackoffAndReturnLatestAttempt() throws Exception {
        String tenantId = "outbox-backoff-" + UUID.randomUUID();
        String requestId = "request-" + UUID.randomUUID();
        Instant baseNow = Instant.now();
        TriggerOutboxEventEntity seeded =
                requiresNewTx.execute(status -> seedOutboxEvent(tenantId, requestId, "{}", baseNow.minusSeconds(5)));
        assertThat(seeded).isNotNull();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch connAClaimed = new CountDownLatch(1);
            CountDownLatch connBDone = new CountDownLatch(1);
            String tokenA = UUID.randomUUID().toString();
            String tokenB = UUID.randomUUID().toString();

            Future<List<TriggerOutboxEventEntity>> futureA = pool.submit(() -> requiresNewTx.execute(status -> {
                List<TriggerOutboxEventEntity> claimed = mapper.claimPendingBatch(claimDue(baseNow, tokenA));
                connAClaimed.countDown();
                try {
                    assertThat(connBDone.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                return claimed;
            }));

            assertThat(connAClaimed.await(10, TimeUnit.SECONDS)).isTrue();
            // 连接 A 尚未提交时，连接 B 因 FOR UPDATE SKIP LOCKED 应跳过该行、不阻塞且不重复领取。
            List<TriggerOutboxEventEntity> connBClaim =
                    requiresNewTx.execute(status -> mapper.claimPendingBatch(claimDue(baseNow, tokenB)));
            connBDone.countDown();
            List<TriggerOutboxEventEntity> connAClaim = futureA.get(10, TimeUnit.SECONDS);

            assertThat(connAClaim).extracting(TriggerOutboxEventEntity::getId).contains(seeded.getId());
            assertThat(connBClaim).extracting(TriggerOutboxEventEntity::getId).doesNotContain(seeded.getId());

            // 模拟本轮投递失败：递增 publish_attempt（0→1）并写入未来退避时间（+60s）。
            Instant retryAt = baseNow.plusSeconds(60);
            int failedRows =
                    requiresNewTx.execute(status -> mapper.markFailed(TriggerOutboxEventMarkFailedParam.builder()
                            .id(seeded.getId())
                            .status(OutboxPublishStatus.FAILED.code())
                            .lastError("transient kafka failure")
                            .nextPublishAt(retryAt)
                            .publishingStatus(OutboxPublishStatus.PUBLISHING.code())
                            .claimToken(tokenA)
                            .build()));
            assertThat(failedRows).isEqualTo(1);

            // 退避期内再次领取必须返回空，禁止提前重领。
            String earlyToken = UUID.randomUUID().toString();
            List<TriggerOutboxEventEntity> earlyClaim = requiresNewTx.execute(
                    status -> mapper.claimPendingBatch(claimDue(baseNow.plusSeconds(10), earlyToken)));
            assertThat(earlyClaim).extracting(TriggerOutboxEventEntity::getId).doesNotContain(seeded.getId());

            // 退避到期后领取必须返回最新 publish_attempt=1（而不是旧候选的 0）。
            String dueToken = UUID.randomUUID().toString();
            List<TriggerOutboxEventEntity> dueClaim = requiresNewTx.execute(
                    status -> mapper.claimPendingBatch(claimDue(retryAt.plusSeconds(1), dueToken)));
            TriggerOutboxEventEntity reclaimed = dueClaim.stream()
                    .filter(item -> seeded.getId().equals(item.getId()))
                    .findFirst()
                    .orElseThrow();
            assertThat(reclaimed.getPublishAttempt()).isEqualTo(1);
            assertThat(reclaimed.getPublishClaimToken()).isEqualTo(dueToken);

            // 达到上限后转 GIVE_UP，清空 claim_token 且不再被领取。
            int giveUpRows =
                    requiresNewTx.execute(status -> mapper.markFailed(TriggerOutboxEventMarkFailedParam.builder()
                            .id(seeded.getId())
                            .status(OutboxPublishStatus.GIVE_UP.code())
                            .lastError("max attempts reached")
                            .nextPublishAt(retryAt.plusSeconds(2))
                            .publishingStatus(OutboxPublishStatus.PUBLISHING.code())
                            .claimToken(dueToken)
                            .build()));
            assertThat(giveUpRows).isEqualTo(1);

            List<TriggerOutboxEventEntity> afterGiveUp = requiresNewTx.execute(status -> mapper.claimPendingBatch(
                    claimDue(retryAt.plusSeconds(120), UUID.randomUUID().toString())));
            assertThat(afterGiveUp).extracting(TriggerOutboxEventEntity::getId).doesNotContain(seeded.getId());
        } finally {
            pool.shutdownNow();
            cleanupTenant(tenantId);
        }
    }

    @Test
    @Transactional
    @DisplayName("JSONB 字面量 null 载荷置 GIVE_UP 后，超时回收与后续领取均不得再重领")
    void shouldPersistJsonNullPayloadAndNeverReclaimAfterGiveUp() {
        String tenantId = "outbox-null-" + UUID.randomUUID();
        String requestId = "request-" + UUID.randomUUID();
        Instant now = Instant.now();
        TriggerOutboxEventEntity event = seedOutboxEvent(tenantId, requestId, "null", now.minusSeconds(5));

        String claimToken = UUID.randomUUID().toString();
        List<TriggerOutboxEventEntity> claimed = mapper.claimPendingBatch(claimDue(now, claimToken));
        TriggerOutboxEventEntity claimedRow = claimed.stream()
                .filter(item -> event.getId().equals(item.getId()))
                .findFirst()
                .orElseThrow();
        assertThat(claimedRow.getPayload()).isEqualTo("null");

        int updated = mapper.markFailed(TriggerOutboxEventMarkFailedParam.builder()
                .id(event.getId())
                .status(OutboxPublishStatus.GIVE_UP.code())
                .lastError("payload deserialize: payload deserialized to null")
                .nextPublishAt(now)
                .publishingStatus(OutboxPublishStatus.PUBLISHING.code())
                .claimToken(claimToken)
                .build());
        assertThat(updated).isEqualTo(1);

        jdbcTemplate.update(
                "update batch.trigger_outbox_event set updated_at = CURRENT_TIMESTAMP - interval '1 day' where id = ?",
                event.getId());
        mapper.resetStalePublishing(
                OutboxPublishStatus.PUBLISHING.code(), OutboxPublishStatus.FAILED.code(), "stale recovery check", 60);

        List<TriggerOutboxEventEntity> afterReset = mapper.claimPendingBatch(
                claimDue(now.plusSeconds(60), UUID.randomUUID().toString()));
        assertThat(afterReset).extracting(TriggerOutboxEventEntity::getId).doesNotContain(event.getId());

        TriggerOutboxEventEntity persisted =
                mapper.selectByTenantAndRequest(tenantId, requestId).get(0);
        assertThat(persisted.getPublishStatus()).isEqualTo(OutboxPublishStatus.GIVE_UP.code());
        assertThat(persisted.getPublishClaimToken()).isNull();
    }

    private TriggerOutboxEventEntity seedOutboxEvent(
            String tenantId, String requestId, String payloadJson, Instant nextPublishAt) {
        jdbcTemplate.update(
                "insert into batch.tenant (tenant_id, tenant_name, status) values (?, ?, 'ACTIVE')",
                tenantId,
                tenantId);
        String insertWorkflowSql = """
                insert into batch.workflow_definition (tenant_id, workflow_code, workflow_name, calendar_code)
                values (?, ?, ?, 'TEST_CAL') returning id
                """;
        Long workflowId = jdbcTemplate.queryForObject(
                insertWorkflowSql, Long.class, tenantId, "workflow-" + requestId, "Workflow " + requestId);
        String insertRequestSql = """
                insert into batch.trigger_request
                  (tenant_id, request_id, trigger_type, workflow_definition_id, biz_date,
                   dedup_key, request_status, trace_id)
                values (?, ?, 'MANUAL', ?, ?, ?, 'ACCEPTED', ?)
                """;
        jdbcTemplate.update(
                insertRequestSql,
                tenantId,
                requestId,
                workflowId,
                LocalDate.of(2026, 10, 27),
                "dedup-" + requestId,
                "trace-" + requestId);
        TriggerOutboxEventEntity event = new TriggerOutboxEventEntity();
        event.setTenantId(tenantId);
        event.setRequestId(requestId);
        event.setPayload(payloadJson);
        event.setPublishAttempt(0);
        event.setNextPublishAt(nextPublishAt);
        mapper.insert(event);
        return event;
    }

    private void cleanupTenant(String tenantId) {
        requiresNewTx.executeWithoutResult(status -> {
            jdbcTemplate.update("delete from batch.trigger_outbox_event where tenant_id = ?", tenantId);
            jdbcTemplate.update("delete from batch.trigger_request where tenant_id = ?", tenantId);
            jdbcTemplate.update("delete from batch.workflow_definition where tenant_id = ?", tenantId);
            jdbcTemplate.update("delete from batch.tenant where tenant_id = ?", tenantId);
        });
    }

    private static TriggerOutboxEventClaimPendingBatchParam claimDue(Instant now, String token) {
        return TriggerOutboxEventClaimPendingBatchParam.builder()
                .now(now)
                .limit(100)
                .publishingStatus(OutboxPublishStatus.PUBLISHING.code())
                .pendingStatus1(OutboxPublishStatus.NEW.code())
                .pendingStatus2(OutboxPublishStatus.FAILED.code())
                .claimToken(token)
                .build();
    }
}
