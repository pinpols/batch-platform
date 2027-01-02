package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.pinpols.batch.common.enums.OutboxPublishStatus;
import io.github.pinpols.batch.common.enums.PartitionStatus;
import io.github.pinpols.batch.common.enums.RetryScheduleStatus;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.orchestrator.BatchOrchestratorApplication;
import io.github.pinpols.batch.orchestrator.domain.entity.JobPartitionEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.OutboxEventEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.RetryScheduleEntity;
import io.github.pinpols.batch.orchestrator.domain.param.OutboxEventMarkPublishedBatchParam;
import io.github.pinpols.batch.orchestrator.domain.param.OutboxEventMarkPublishingBatchParam;
import io.github.pinpols.batch.orchestrator.domain.query.OutboxEventQuery;
import io.github.pinpols.batch.orchestrator.domain.query.OutboxPublishClaim;
import io.github.pinpols.batch.orchestrator.domain.query.RetryScheduleQuery;
import io.github.pinpols.batch.orchestrator.mapper.JobPartitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.OutboxEventMapper;
import io.github.pinpols.batch.orchestrator.mapper.RetryScheduleMapper;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

/**
 * MAP-02 真实 PostgreSQL 集成验收：
 *
 * <ul>
 *   <li>候选数 > N 时单轮读取 <= N，连续多轮不漏处理；
 *   <li>保留租户、状态、优先级/时间/ID 排序与认领条件；
 *   <li>即使绕过配置校验直接传 0 / -1 / null，Mapper XML 仍执行有界 LIMIT（不会无界扫表或报 SQL 语法/参数错）。
 * </ul>
 */
@SpringBootTest(classes = BatchOrchestratorApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DisplayName("真实 PostgreSQL 后台扫描有界读取与多轮排空验证")
class OrchestratorScanLimitIntegrationTest extends AbstractIntegrationTest {

    private final OutboxEventMapper outboxEventMapper;
    private final RetryScheduleMapper retryScheduleMapper;
    private final JobPartitionMapper jobPartitionMapper;
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    OrchestratorScanLimitIntegrationTest(
            OutboxEventMapper outboxEventMapper,
            RetryScheduleMapper retryScheduleMapper,
            JobPartitionMapper jobPartitionMapper,
            JdbcTemplate jdbcTemplate) {
        this.outboxEventMapper = outboxEventMapper;
        this.retryScheduleMapper = retryScheduleMapper;
        this.jobPartitionMapper = jobPartitionMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Test
    @Timeout(60)
    @DisplayName("OutboxEventMapper.selectPending 候选数超上限时单轮不超 N，保留优先级排序且多轮无遗漏排空")
    void outboxSelectPending_shouldBoundSingleRoundPreservePriorityOrderAndDrainAcrossRounds() {
        String tenant = "m02-outbox-" + UUID.randomUUID().toString().substring(0, 10);
        int[] priorities = {1, 9, 5, 9, 3};
        List<Long> insertedIds = new ArrayList<>();
        for (int i = 0; i < priorities.length; i++) {
            OutboxEventEntity event = new OutboxEventEntity();
            event.setTenantId(tenant);
            event.setAggregateType("TASK");
            event.setAggregateId(100L + i);
            event.setEventType("TASK_DISPATCH");
            event.setEventKey(tenant + ":evt:" + i);
            event.setPayloadJson("{\"seq\":" + i + "}");
            event.setPublishStatus(i % 2 == 0 ? OutboxPublishStatus.NEW.code() : OutboxPublishStatus.FAILED.code());
            event.setPublishAttempt(0);
            event.setNextPublishAt(BatchDateTimeSupport.utcNow().minusSeconds(10));
            event.setTraceId("trace-" + tenant);
            event.setPriority(priorities[i]);
            outboxEventMapper.insert(event);
            insertedIds.add(event.getId());
        }
        // 插入 1 条 PUBLISHED 干扰行，不应被扫出
        OutboxEventEntity publishedNoise = new OutboxEventEntity();
        publishedNoise.setTenantId(tenant);
        publishedNoise.setAggregateType("TASK");
        publishedNoise.setAggregateId(999L);
        publishedNoise.setEventType("TASK_DISPATCH");
        publishedNoise.setEventKey(tenant + ":published");
        publishedNoise.setPayloadJson("{}");
        publishedNoise.setPublishStatus(OutboxPublishStatus.PUBLISHED.code());
        publishedNoise.setPublishAttempt(1);
        publishedNoise.setNextPublishAt(BatchDateTimeSupport.utcNow().minusSeconds(10));
        publishedNoise.setTraceId("trace-" + tenant);
        publishedNoise.setPriority(10);
        outboxEventMapper.insert(publishedNoise);

        // 非正/空 batchSize 兜底 LIMIT 100，仍可执行且返回该租户全部 5 条待发记录
        for (Integer fallbackBatch : new Integer[] {null, 0, -1}) {
            List<OutboxEventEntity> fallbackRows = outboxEventMapper.selectPending(OutboxEventQuery.builder()
                    .tenantId(tenant)
                    .pendingStatus1(OutboxPublishStatus.NEW.code())
                    .pendingStatus2(OutboxPublishStatus.FAILED.code())
                    .batchSize(fallbackBatch)
                    .shardTotal(1)
                    .shardIndex(0)
                    .build());
            assertThat(fallbackRows).hasSize(5);
            assertThat(fallbackRows).extracting(OutboxEventEntity::getPriority).containsExactly(9, 9, 5, 3, 1);
        }

        // batchSize = 1：单轮严格返回 1 条（最高优先级 + 最小 id）
        List<OutboxEventEntity> single = outboxEventMapper.selectPending(OutboxEventQuery.builder()
                .tenantId(tenant)
                .pendingStatus1(OutboxPublishStatus.NEW.code())
                .pendingStatus2(OutboxPublishStatus.FAILED.code())
                .batchSize(1)
                .shardTotal(1)
                .shardIndex(0)
                .build());
        assertThat(single).hasSize(1);
        assertThat(single.getFirst().getPriority()).isEqualTo(9);

        // batchSize = 2：连续 3 轮认领并标记 PUBLISHED，每轮 <= 2 且总计恰好排空 5 条不漏不重
        List<Long> drainedIds = new ArrayList<>();
        int rounds = 0;
        while (rounds < 10) {
            List<OutboxEventEntity> batch = outboxEventMapper.selectPending(OutboxEventQuery.builder()
                    .tenantId(tenant)
                    .pendingStatus1(OutboxPublishStatus.NEW.code())
                    .pendingStatus2(OutboxPublishStatus.FAILED.code())
                    .batchSize(2)
                    .shardTotal(1)
                    .shardIndex(0)
                    .build());
            if (batch.isEmpty()) {
                break;
            }
            assertThat(batch.size()).isLessThanOrEqualTo(2);
            List<Long> batchIds = batch.stream().map(OutboxEventEntity::getId).toList();
            List<OutboxPublishClaim> claims =
                    outboxEventMapper.markPublishingBatch(OutboxEventMarkPublishingBatchParam.builder()
                            .tenantId(tenant)
                            .ids(batchIds)
                            .publishingStatus(OutboxPublishStatus.PUBLISHING.code())
                            .pendingStatus1(OutboxPublishStatus.NEW.code())
                            .pendingStatus2(OutboxPublishStatus.FAILED.code())
                            .build());
            assertThat(claims).hasSize(batch.size());
            int updated = outboxEventMapper.markPublishedBatch(OutboxEventMarkPublishedBatchParam.builder()
                    .tenantId(tenant)
                    .ids(batchIds)
                    .status(OutboxPublishStatus.PUBLISHED.code())
                    .publishingStatus(OutboxPublishStatus.PUBLISHING.code())
                    .publishAttempt(1)
                    .build());
            assertThat(updated).isEqualTo(batch.size());
            drainedIds.addAll(batchIds);
            rounds++;
        }
        assertThat(rounds).isEqualTo(3);
        assertThat(drainedIds).containsExactlyInAnyOrderElementsOf(insertedIds);
    }

    @Test
    @Timeout(60)
    @DisplayName("RetryScheduleMapper.selectDueNotPaused 与 selectByQuery 单轮不超 N，保留到期排序且多轮排空")
    void retryScheduleMappers_shouldBoundSingleRoundPreserveDueOrderAndDrainAcrossRounds() {
        String tenant = "m02-retry-" + UUID.randomUUID().toString().substring(0, 10);
        Instant base = BatchDateTimeSupport.utcNow().minusSeconds(300);
        List<Long> insertedDueIds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            RetryScheduleEntity entity = new RetryScheduleEntity();
            entity.setTenantId(tenant);
            entity.setRelatedType("JOB_PARTITION");
            entity.setRelatedId(5000L + i);
            entity.setRetryPolicy("FIXED");
            entity.setRetryCount(1);
            entity.setMaxRetryCount(3);
            entity.setNextRetryAt(base.plusSeconds(i * 10L));
            entity.setRetryStatus(RetryScheduleStatus.WAITING.code());
            entity.setDedupKey(tenant + ":due:" + i);
            retryScheduleMapper.insert(entity);
            insertedDueIds.add(entity.getId());
        }
        // 未到期干扰行
        RetryScheduleEntity future = new RetryScheduleEntity();
        future.setTenantId(tenant);
        future.setRelatedType("JOB_PARTITION");
        future.setRelatedId(9999L);
        future.setRetryPolicy("FIXED");
        future.setRetryCount(1);
        future.setMaxRetryCount(3);
        future.setNextRetryAt(BatchDateTimeSupport.utcNow().plusSeconds(3600));
        future.setRetryStatus(RetryScheduleStatus.WAITING.code());
        future.setDedupKey(tenant + ":future");
        retryScheduleMapper.insert(future);

        Instant now = BatchDateTimeSupport.utcNow();
        // 非正/空 batchSize 仍正常有界返回 5 条（不含未来项）
        for (Integer fallbackBatch : new Integer[] {null, 0, -1}) {
            RetryScheduleQuery q =
                    new RetryScheduleQuery(tenant, RetryScheduleStatus.WAITING.code(), now, fallbackBatch);
            assertThat(retryScheduleMapper.selectDueNotPaused(q))
                    .extracting(RetryScheduleEntity::getId)
                    .containsExactlyElementsOf(insertedDueIds);
            assertThat(retryScheduleMapper.selectByQuery(q))
                    .extracting(RetryScheduleEntity::getId)
                    .containsExactlyElementsOf(insertedDueIds);
        }

        // batchSize = 1：严格 1 条且是最早到期项
        RetryScheduleQuery oneQuery = new RetryScheduleQuery(tenant, RetryScheduleStatus.WAITING.code(), now, 1);
        assertThat(retryScheduleMapper.selectDueNotPaused(oneQuery))
                .extracting(RetryScheduleEntity::getId)
                .containsExactly(insertedDueIds.getFirst());

        // batchSize = 2：3 轮逐批认领并标记 SUCCESS，无遗漏
        List<Long> drainedIds = new ArrayList<>();
        int rounds = 0;
        while (rounds < 10) {
            List<RetryScheduleEntity> batch = retryScheduleMapper.selectDueNotPaused(
                    new RetryScheduleQuery(tenant, RetryScheduleStatus.WAITING.code(), now, 2));
            if (batch.isEmpty()) {
                break;
            }
            assertThat(batch.size()).isLessThanOrEqualTo(2);
            for (RetryScheduleEntity row : batch) {
                assertThat(retryScheduleMapper.markRunning(
                                tenant,
                                row.getId(),
                                RetryScheduleStatus.WAITING.code(),
                                RetryScheduleStatus.RUNNING.code()))
                        .isEqualTo(1);
                assertThat(retryScheduleMapper.markSuccess(
                                tenant,
                                row.getId(),
                                RetryScheduleStatus.RUNNING.code(),
                                RetryScheduleStatus.SUCCESS.code()))
                        .isEqualTo(1);
                drainedIds.add(row.getId());
            }
            rounds++;
        }
        assertThat(rounds).isEqualTo(3);
        assertThat(drainedIds).containsExactlyElementsOf(insertedDueIds);
    }

    @Test
    @Timeout(60)
    @DisplayName("JobPartitionMapper.selectExpiredLeasesGlobal 单轮严格不超 N，保留 ID 升序与状态/过期条件")
    void selectExpiredLeasesGlobal_shouldBoundSingleRoundAndPreserveOrderingAndStatusFilter() {
        String tenant = "m02-lease-" + UUID.randomUUID().toString().substring(0, 10);
        // 清理可能由同库其他用例残留的过期分区，确保全局扫描断言确定性
        jdbcTemplate.update(
                "update batch.job_partition set lease_expire_at = null where lease_expire_at < current_timestamp");

        Long jobInstanceId = insertMinimalJobInstance(tenant);
        Instant expiredAt = BatchDateTimeSupport.utcNow().minusSeconds(120);
        List<Long> expiredIds = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            JobPartitionEntity p = new JobPartitionEntity();
            p.setTenantId(tenant);
            p.setJobInstanceId(jobInstanceId);
            p.setJobInstanceBizDate(LocalDate.of(2026, 11, 15));
            p.setPartitionNo(i + 1);
            p.setPartitionKey("pk-" + i);
            p.setPartitionStatus(i % 2 == 0 ? PartitionStatus.READY.code() : PartitionStatus.RUNNING.code());
            p.setWorkerGroup("DEFAULT");
            p.setWorkerCode("worker-" + i);
            p.setLeaseExpireAt(expiredAt);
            p.setRetryCount(0);
            p.setBusinessKey("bk-" + i);
            p.setIdempotencyKey(tenant + ":p:" + i);
            jobPartitionMapper.insert(p);
            expiredIds.add(p.getId());
        }
        // 终态 SUCCESS 且带过期 lease 的干扰行：不应被扫出
        JobPartitionEntity terminalNoise = new JobPartitionEntity();
        terminalNoise.setTenantId(tenant);
        terminalNoise.setJobInstanceId(jobInstanceId);
        terminalNoise.setJobInstanceBizDate(LocalDate.of(2026, 11, 15));
        terminalNoise.setPartitionNo(99);
        terminalNoise.setPartitionKey("pk-done");
        terminalNoise.setPartitionStatus(PartitionStatus.SUCCESS.code());
        terminalNoise.setWorkerGroup("DEFAULT");
        terminalNoise.setLeaseExpireAt(expiredAt);
        terminalNoise.setRetryCount(0);
        terminalNoise.setBusinessKey("bk-done");
        terminalNoise.setIdempotencyKey(tenant + ":p:done");
        jobPartitionMapper.insert(terminalNoise);

        // 非正/空 batchSize 仍兜底 LIMIT 500 正常返回全部 4 条（按 id 升序）
        for (Integer fallbackBatch : new Integer[] {null, 0, -1}) {
            List<JobPartitionEntity> rows = jobPartitionMapper.selectExpiredLeasesGlobal(
                    PartitionStatus.READY.code(), PartitionStatus.RUNNING.code(), fallbackBatch);
            assertThat(rows).extracting(JobPartitionEntity::getId).containsExactlyElementsOf(expiredIds);
        }

        // batchSize = 1：严格返回 1 条（最小 id）
        List<JobPartitionEntity> one = jobPartitionMapper.selectExpiredLeasesGlobal(
                PartitionStatus.READY.code(), PartitionStatus.RUNNING.code(), 1);
        assertThat(one).extracting(JobPartitionEntity::getId).containsExactly(expiredIds.getFirst());

        // batchSize = 2：单轮严格返回前 2 条；清掉 lease 后第二轮返回剩余 2 条
        List<JobPartitionEntity> round1 = jobPartitionMapper.selectExpiredLeasesGlobal(
                PartitionStatus.READY.code(), PartitionStatus.RUNNING.code(), 2);
        assertThat(round1).extracting(JobPartitionEntity::getId).containsExactly(expiredIds.get(0), expiredIds.get(1));
        for (JobPartitionEntity p : round1) {
            jdbcTemplate.update(
                    "update batch.job_partition set lease_expire_at = null where tenant_id = ? and id = ?",
                    tenant,
                    p.getId());
        }
        List<JobPartitionEntity> round2 = jobPartitionMapper.selectExpiredLeasesGlobal(
                PartitionStatus.READY.code(), PartitionStatus.RUNNING.code(), 2);
        assertThat(round2).extracting(JobPartitionEntity::getId).containsExactly(expiredIds.get(2), expiredIds.get(3));
    }

    private Long insertMinimalJobInstance(String tenant) {
        String insertTenantSql = """
                insert into batch.tenant (tenant_id, tenant_name, status)
                values (?, ?, 'ACTIVE')
                on conflict (tenant_id) do nothing
                """;
        jdbcTemplate.update(insertTenantSql, tenant, tenant);
        String insertJobDefSql = """
                insert into batch.job_definition (
                    tenant_id, job_code, job_name, job_type, schedule_type, timezone, retry_policy
                ) values (?, ?, 'M02 Lease Test', 'GENERAL', 'MANUAL', 'UTC', 'NONE')
                returning id
                """;
        Long jobDefId = jdbcTemplate.queryForObject(
                insertJobDefSql,
                Long.class,
                tenant,
                "M02_JOB_" + UUID.randomUUID().toString().substring(0, 6));
        String insertJobInstanceSql = """
                insert into batch.job_instance (
                    tenant_id, job_definition_id, job_code, instance_no, biz_date,
                    trigger_type, instance_status, queue_code, worker_group, dedup_key, expected_partition_count
                ) values (?, ?, 'M02_JOB', ?, ?, 'MANUAL', 'RUNNING', 'DEFAULT', 'DEFAULT', ?, 4)
                returning id
                """;
        return jdbcTemplate.queryForObject(
                insertJobInstanceSql,
                Long.class,
                tenant,
                jobDefId,
                "inst-" + tenant,
                LocalDate.of(2026, 11, 15),
                "dedup-" + tenant);
    }
}
