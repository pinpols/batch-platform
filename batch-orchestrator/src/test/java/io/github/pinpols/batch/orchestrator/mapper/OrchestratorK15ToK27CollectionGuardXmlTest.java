package io.github.pinpols.batch.orchestrator.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.orchestrator.admin.mapper.AdminTestDataCleanupMapper;
import io.github.pinpols.batch.orchestrator.domain.entity.BatchDayReplayEntryEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobPartitionEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobStepInstanceEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobTaskEntity;
import io.github.pinpols.batch.orchestrator.domain.param.RenewLeaseBatchItem;

/**
 * MAP-0102 K15–K27（13 个 Orchestrator Mapper、37 条集合语句）统一 Mapper 层兜底语义验证。
 *
 * <p>使用真实 MyBatis {@link XMLMapperBuilder} 加载映射并渲染 {@link BoundSql}，覆盖：
 *
 * <ul>
 *   <li>拒绝类：null、空集合、含 null 元素、含空白字符串元素均在发 SQL 前抛出 {@link IllegalArgumentException}（不生成 SQL）；
 *   <li>零命中类：null、空集合渲染合法 SQL 且落入恒假谓词（{@code and false} / {@code where false}），含 null/空白元素仍抛出异常；
 *   <li>合法单值与多值：正确生成 {@code IN (?)} / {@code IN (?, ?)} 或 {@code VALUES (...)}，保留原有业务条件与排序。
 * </ul>
 */
@DisplayName("编排器 K15-K27 Mapper 层集合参数兜底语义测试")
class OrchestratorK15ToK27CollectionGuardXmlTest {

    private static Configuration configuration;

    @BeforeAll
    static void loadMappers() throws Exception {
        configuration = new Configuration();
        List<String> resources = List.of(
                "mapper/CommonFragments.xml",
                "mapper/AdminTestDataCleanupMapper.xml",
                "mapper/BatchDayInstanceMapper.xml",
                "mapper/BatchDayReplayEntryMapper.xml",
                "mapper/BatchDayReplaySessionMapper.xml",
                "mapper/DeadLetterTaskMapper.xml",
                "mapper/DispatchSecretBindingMapper.xml",
                "mapper/DownstreamAdmissionMapper.xml",
                "mapper/FileGovernanceMapper.xml",
                "mapper/JobInstanceMapper.xml",
                "mapper/JobPartitionMapper.xml",
                "mapper/JobStepInstanceMapper.xml",
                "mapper/JobTaskMapper.xml",
                "mapper/OutboxEventMapper.xml");
        for (String resource : resources) {
            try (InputStream input =
                    Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
                assertThat(input).as(resource).isNotNull();
                new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
    }

    @Test
    @DisplayName("K15 F044 AdminTestDataCleanupMapper.cleanupByTenantIdsTarget 在选表前拒绝非法 tenantIds")
    void shouldRejectInvalidTenantIdsForK15F044() {
        String stmtId = AdminTestDataCleanupMapper.class.getName() + ".cleanupByTenantIdsTarget";
        assertRejectsStringCollection(stmtId, "tenantIds", Map.of("target", "OUTBOX_EVENT"));
        String singleSql = renderSql(stmtId, mapOf("target", "OUTBOX_EVENT", "tenantIds", List.of("t1")));
        assertThat(singleSql).contains("delete from batch.outbox_event where tenant_id in");
        String multiSql = renderSql(stmtId, mapOf("target", "JOB_TASK", "tenantIds", List.of("t1", "t2")));
        assertThat(multiSql).contains("delete from batch.job_task where tenant_id in");
    }

    @Test
    @DisplayName("K16 F045 BatchDayInstanceMapper.selectByDayStatusIn 拒绝非法 dayStatuses")
    void shouldRejectInvalidDayStatusesForK16F045() {
        String stmtId = BatchDayInstanceMapper.class.getName() + ".selectByDayStatusIn";
        assertRejectsStringCollection(stmtId, "dayStatuses", Map.of());
        String sql = renderSql(stmtId, mapOf("dayStatuses", List.of("OPEN", "CUTOFF")));
        assertThat(sql).contains("where day_status in").contains("order by biz_date desc");
    }

    @Test
    @DisplayName("K17 F046-F049 BatchDayReplayEntryMapper 分句处理拒绝与零命中（含 F049 两处分支）")
    void shouldGuardAllStatementsForK17F046ToF049() {
        String insertId = BatchDayReplayEntryMapper.class.getName() + ".insertBatch";
        assertRejectsObjectCollection(insertId, "records", Map.of());
        BatchDayReplayEntryEntity entry = new BatchDayReplayEntryEntity(
                null,
                1L,
                "t1",
                "JOB_A",
                10L,
                null,
                "PENDING",
                null,
                null,
                null,
                null,
                null,
                Instant.now(),
                Instant.now());
        String insertSql = renderSql(insertId, mapOf("records", List.of(entry, entry)));
        assertThat(insertSql)
                .contains("insert into batch.batch_day_replay_entry")
                .contains("values");

        String failId = BatchDayReplayEntryMapper.class.getName() + ".failRejectedLaunches";
        Map<String, Object> failBase =
                mapOf("tenantId", "t1", "sessionId", 1L, "failedStatus", "FAILED", "now", Instant.now());
        assertRejectsStringCollection(failId, "rejectedStatuses", failBase);
        String failSql = renderSql(failId, withParam(failBase, "rejectedStatuses", List.of("REJECTED", "FAILED")));
        assertThat(failSql).contains("tr.request_status in");

        String assetId = BatchDayReplayEntryMapper.class.getName() + ".selectAssetPartitionImpacts";
        assertZeroHitStringCollection(assetId, "businessKeys", mapOf("tenantId", "t1"), "and false", "business_key in");
        String assetSql = renderSql(assetId, mapOf("tenantId", "t1", "businessKeys", List.of("bk-1", "bk-2")));
        assertThat(assetSql).contains("and business_key in").doesNotContain("and false");

        String dispatchId = BatchDayReplayEntryMapper.class.getName() + ".selectDispatchImpacts";
        assertZeroHitLongCollection(
                dispatchId, "sourceInstanceIds", mapOf("tenantId", "t1"), "and false", "related_job_instance_id in");
        String emptyDispatchSql = renderSql(dispatchId, mapOf("tenantId", "t1", "sourceInstanceIds", List.of()));
        assertThat(countOccurrences(emptyDispatchSql, "and false")).isEqualTo(2);
        String validDispatchSql =
                renderSql(dispatchId, mapOf("tenantId", "t1", "sourceInstanceIds", List.of(10L, 20L)));
        assertThat(countOccurrences(validDispatchSql, "related_job_instance_id in"))
                .isEqualTo(2);
    }

    @Test
    @DisplayName("K18 F050 BatchDayReplaySessionMapper.updateStatus 拒绝非法 expectedStatuses")
    void shouldRejectInvalidExpectedStatusesForK18F050() {
        String stmtId = BatchDayReplaySessionMapper.class.getName() + ".updateStatus";
        Map<String, Object> base = mapOf("tenantId", "t1", "id", 1L, "toStatus", "RUNNING", "now", Instant.now());
        assertRejectsStringCollection(stmtId, "expectedStatuses", base);
        String sql = renderSql(stmtId, withParam(base, "expectedStatuses", List.of("PENDING_APPROVAL")));
        assertThat(sql).contains("and status in");
    }

    @Test
    @DisplayName("K19 F051-F052 DeadLetterTaskMapper 拒绝非法 statuses 与 replayStatuses")
    void shouldRejectInvalidStatusesForK19F051ToF052() {
        String countId = DeadLetterTaskMapper.class.getName() + ".countByReplayStatuses";
        assertRejectsStringCollection(countId, "statuses", Map.of());
        assertThat(renderSql(countId, mapOf("statuses", List.of("NEW", "FAILED"))))
                .contains("where replay_status in");

        String dueId = DeadLetterTaskMapper.class.getName() + ".selectDueAutoRetriesByStatuses";
        assertRejectsStringCollection(dueId, "replayStatuses", mapOf("limit", 10));
        assertThat(renderSql(dueId, mapOf("replayStatuses", List.of("NEW"), "limit", 10)))
                .contains("where dead_letter.replay_status in");
    }

    @Test
    @DisplayName("K20 F053 DispatchSecretBindingMapper.selectCurrentByChannels 对空 channelCodes 零命中")
    void shouldZeroHitEmptyChannelCodesForK20F053() {
        String stmtId = DispatchSecretBindingMapper.class.getName() + ".selectCurrentByChannels";
        assertZeroHitStringCollection(
                stmtId, "channelCodes", mapOf("tenantId", "t1"), "and false", "channel.channel_code in");
        String sql = renderSql(stmtId, mapOf("tenantId", "t1", "channelCodes", List.of("SFTP_A", "SFTP_B")));
        assertThat(sql).contains("and channel.channel_code in").doesNotContain("and false");
    }

    @Test
    @DisplayName("K21 F054 DownstreamAdmissionMapper.isAnyDispatchChannelBlocked 拒绝非法 channelCodes")
    void shouldRejectInvalidChannelCodesForK21F054() {
        String stmtId = DownstreamAdmissionMapper.class.getName() + ".isAnyDispatchChannelBlocked";
        assertRejectsStringCollection(stmtId, "channelCodes", mapOf("tenantId", "t1"));
        String sql = renderSql(stmtId, mapOf("tenantId", "t1", "channelCodes", List.of("CH1")));
        assertThat(sql).contains("and channel_code in");
    }

    @Test
    @DisplayName("K22 F055-F056 FileGovernanceMapper 拒绝非法 allowedStates 与 pipelineInstanceIds")
    void shouldRejectInvalidCollectionsForK22F055ToF056() {
        String metaId = FileGovernanceMapper.class.getName() + ".updateArrivalGroupMetadataIfInStates";
        Map<String, Object> metaBase = mapOf("tenantId", "t1", "fileId", 1L, "metadataJson", "{}");
        assertRejectsStringCollection(metaId, "allowedStates", metaBase);
        assertThat(renderSql(metaId, withParam(metaBase, "allowedStates", List.of("WAITING_ARRIVAL"))))
                .contains("in");

        String failStepsId = FileGovernanceMapper.class.getName() + ".markRunningPipelineStepsFailedForInstances";
        Map<String, Object> failBase = mapOf(
                "tenantId",
                "t1",
                "failedStatus",
                "FAILED",
                "errorCode",
                "ERR",
                "errorMessage",
                "msg",
                "pendingStatus",
                "PENDING",
                "runningStatus",
                "RUNNING",
                "retryingStatus",
                "RETRYING",
                "failedPipelineStatus",
                "FAILED");
        assertRejectsLongCollection(failStepsId, "pipelineInstanceIds", failBase);
        assertThat(renderSql(failStepsId, withParam(failBase, "pipelineInstanceIds", List.of(101L, 102L))))
                .contains("and pi.id in");
    }

    @Test
    @DisplayName("K23 F057-F059/F062 JobInstanceMapper 分句零命中与拒绝")
    void shouldGuardAllStatementsForK23F057ToF059AndF062() {
        String byIds = JobInstanceMapper.class.getName() + ".selectByIds";
        assertZeroHitLongCollection(byIds, "ids", mapOf("tenantId", "t1"), "and false", "and id in");
        assertThat(renderSql(byIds, mapOf("tenantId", "t1", "ids", List.of(1L, 2L))))
                .contains("and id in")
                .doesNotContain("and false");

        String byGroups = JobInstanceMapper.class.getName() + ".countActiveByFairShareGroups";
        assertZeroHitStringCollection(byGroups, "fairShareGroups", Map.of(), "and false", "tqp.fair_share_group in");
        assertThat(renderSql(byGroups, mapOf("fairShareGroups", List.of("G1"))))
                .contains("and tqp.fair_share_group in")
                .doesNotContain("and false");

        String byQueues = JobInstanceMapper.class.getName() + ".countActiveByTenantAndQueueCodes";
        assertZeroHitStringCollection(
                byQueues, "queueCodes", mapOf("tenantId", "t1"), "and false", "and queue_code in");
        assertThat(renderSql(byQueues, mapOf("tenantId", "t1", "queueCodes", List.of("Q1", "Q2"))))
                .contains("and queue_code in")
                .doesNotContain("and false");

        String closeSteps = JobInstanceMapper.class.getName() + ".closeRunningPipelineStepsForTerminalInstance";
        Map<String, Object> closeBase = mapOf(
                "tenantId", "t1", "id", 1L, "interruptedStepStatus", "CANCELLED", "terminalInstanceStatus", "SUCCESS");
        assertRejectsStringCollection(closeSteps, "terminalStatusCodes", closeBase);
        assertThat(renderSql(closeSteps, withParam(closeBase, "terminalStatusCodes", List.of("SUCCESS", "FAILED"))))
                .contains("and job.instance_status in");
    }

    @Test
    @DisplayName("K24 F063-F065 JobPartitionMapper 拒绝空批次与零命中 queueCodes")
    void shouldGuardAllStatementsForK24F063ToF065() {
        String insertId = JobPartitionMapper.class.getName() + ".insertBatch";
        assertRejectsObjectCollection(insertId, "list", Map.of());
        JobPartitionEntity partition = new JobPartitionEntity();
        partition.setTenantId("t1");
        assertThat(renderSql(insertId, mapOf("list", List.of(partition))))
                .contains("insert into batch.job_partition")
                .contains("values");

        String renewId = JobPartitionMapper.class.getName() + ".renewLeaseBatch";
        Map<String, Object> renewBase = mapOf("leaseExpireAt", Instant.now(), "runningStatus", "RUNNING");
        assertRejectsObjectCollection(renewId, "items", renewBase);
        RenewLeaseBatchItem item = RenewLeaseBatchItem.builder()
                .tenantId("t1")
                .taskId(1L)
                .workerCode("w1")
                .invocationId("inv-1")
                .build();
        assertThat(renderSql(renewId, withParam(renewBase, "items", List.of(item))))
                .contains("update batch.job_partition p")
                .contains("(values");

        String backlogId = JobPartitionMapper.class.getName() + ".summarizeQueueBacklogByTenantAndQueueCodes";
        Map<String, Object> backlogBase = mapOf(
                "tenantId",
                "t1",
                "createdStatus",
                "CREATED",
                "waitingStatus",
                "WAITING",
                "readyStatus",
                "READY",
                "runningStatus",
                "RUNNING",
                "retryingStatus",
                "RETRYING");
        assertZeroHitStringCollection(backlogId, "queueCodes", backlogBase, "where false", "effective_queue_code in");
        assertThat(renderSql(backlogId, withParam(backlogBase, "queueCodes", List.of("DEFAULT"))))
                .contains("where effective_queue_code in")
                .doesNotContain("where false");
    }

    @Test
    @DisplayName("K25 F066 JobStepInstanceMapper.insertBatch 拒绝非法 list")
    void shouldRejectInvalidListForK25F066() {
        String stmtId = JobStepInstanceMapper.class.getName() + ".insertBatch";
        assertRejectsObjectCollection(stmtId, "list", Map.of());
        JobStepInstanceEntity step = new JobStepInstanceEntity();
        step.setTenantId("t1");
        assertThat(renderSql(stmtId, mapOf("list", List.of(step))))
                .contains("insert into batch.job_step_instance")
                .contains("values");
    }

    @Test
    @DisplayName("K26 F067-F068 JobTaskMapper 拒绝空 list 与零命中 jobPartitionIds")
    void shouldGuardAllStatementsForK26F067ToF068() {
        String insertId = JobTaskMapper.class.getName() + ".insertBatch";
        assertRejectsObjectCollection(insertId, "list", Map.of());
        JobTaskEntity task = new JobTaskEntity();
        task.setTenantId("t1");
        assertThat(renderSql(insertId, mapOf("list", List.of(task))))
                .contains("insert into batch.job_task")
                .contains("values");

        String byPartitionsId = JobTaskMapper.class.getName() + ".selectByPartitionsAndSeq";
        Map<String, Object> base = mapOf("tenantId", "t1", "taskSeq", 1);
        assertZeroHitLongCollection(byPartitionsId, "jobPartitionIds", base, "and false", "and job_partition_id in");
        assertThat(renderSql(byPartitionsId, withParam(base, "jobPartitionIds", List.of(10L, 20L))))
                .contains("and job_partition_id in")
                .doesNotContain("and false");
    }

    @Test
    @DisplayName("K27 F071-F083 OutboxEventMapper 全部 13 条批量语句拒绝非法集合（含双集合独立校验）")
    void shouldRejectInvalidCollectionsForK27F071ToF083() {
        String ns = OutboxEventMapper.class.getName() + ".";

        Map<String, Object> claimBase = mapOf(
                "tenantId",
                "t1",
                "publishingStatus",
                "PUBLISHING",
                "pendingStatus1",
                "NEW",
                "pendingStatus2",
                "FAILED");
        assertRejectsLongCollection(ns + "markPublishingBatch", "ids", claimBase);
        assertThat(renderSql(ns + "markPublishingBatch", withParam(claimBase, "ids", List.of(1L, 2L))))
                .contains("and id in");

        Map<String, Object> outcomeBase = mapOf(
                "tenantId",
                "t1",
                "status",
                "PUBLISHED",
                "publishingStatus",
                "PUBLISHING",
                "publishAttempt",
                1,
                "nextPublishAt",
                Instant.now());
        for (String stmt : List.of("markPublishedBatch", "markFailedBatch", "markGiveUpBatch")) {
            assertRejectsLongCollection(ns + stmt, "ids", outcomeBase);
            assertThat(renderSql(ns + stmt, withParam(outcomeBase, "ids", List.of(1L))))
                    .contains("and id in");
        }

        // F075 resetStatus & F076 countResettable：ids 与 fromStatuses 任一为空均拒绝
        for (String stmt : List.of("resetStatus", "countResettable")) {
            Map<String, Object> validBase =
                    mapOf("tenantId", "t1", "targetStatus", "NEW", "fromStatuses", List.of("FAILED"));
            assertRejectsLongCollection(ns + stmt, "ids", validBase);
            Map<String, Object> validIdsBase = mapOf("tenantId", "t1", "targetStatus", "NEW", "ids", List.of(1L));
            assertRejectsStringCollection(ns + stmt, "fromStatuses", validIdsBase);
            String sql = renderSql(
                    ns + stmt,
                    mapOf(
                            "tenantId",
                            "t1",
                            "targetStatus",
                            "NEW",
                            "ids",
                            List.of(1L, 2L),
                            "fromStatuses",
                            List.of("FAILED", "GIVE_UP")));
            assertThat(sql).contains("and id in").contains("and publish_status in");
        }

        // F077 countByStatuses
        assertRejectsStringCollection(ns + "countByStatuses", "statuses", Map.of());
        assertThat(renderSql(ns + "countByStatuses", mapOf("statuses", List.of("NEW", "FAILED"))))
                .contains("where publish_status in");

        // F078 archiveOutboxEventsByIds & F083 deleteByIds
        for (String stmt : List.of("archiveOutboxEventsByIds", "deleteByIds")) {
            assertRejectsLongCollection(ns + stmt, "ids", Map.of());
            assertThat(renderSql(ns + stmt, mapOf("ids", List.of(1L, 2L)))).contains("where id in");
        }

        // F079-F082 outboxIds 归档与删除
        for (String stmt : List.of(
                "archiveEventDeliveryLogsByOutboxIds",
                "archiveEventOutboxRetriesByOutboxIds",
                "deleteEventDeliveryLogsByOutboxIds",
                "deleteEventOutboxRetriesByOutboxIds")) {
            assertRejectsLongCollection(ns + stmt, "outboxIds", Map.of());
            assertThat(renderSql(ns + stmt, mapOf("outboxIds", List.of(1L, 2L))))
                    .contains("outbox_event_id in");
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static void assertRejectsStringCollection(String stmtId, String param, Map<String, Object> base) {
        assertRejects(stmtId, withParam(base, param, null));
        assertRejects(stmtId, withParam(base, param, List.of()));
        assertRejects(stmtId, withParam(base, param, listWithNull("A")));
        assertRejects(stmtId, withParam(base, param, List.of("A", "   ")));
    }

    private static void assertRejectsLongCollection(String stmtId, String param, Map<String, Object> base) {
        assertRejects(stmtId, withParam(base, param, null));
        assertRejects(stmtId, withParam(base, param, List.of()));
        assertRejects(stmtId, withParam(base, param, listWithNull(1L)));
    }

    private static void assertRejectsObjectCollection(String stmtId, String param, Map<String, Object> base) {
        assertRejects(stmtId, withParam(base, param, null));
        assertRejects(stmtId, withParam(base, param, List.of()));
        assertRejects(stmtId, withParam(base, param, listWithNull(new Object())));
    }

    private static void assertZeroHitStringCollection(
            String stmtId, String param, Map<String, Object> base, String falsePredicate, String inFragment) {
        String nullSql = renderSql(stmtId, withParam(base, param, null));
        assertThat(nullSql).contains(falsePredicate).doesNotContain(inFragment);
        String emptySql = renderSql(stmtId, withParam(base, param, List.of()));
        assertThat(emptySql).contains(falsePredicate).doesNotContain(inFragment);
        assertRejects(stmtId, withParam(base, param, listWithNull("A")));
        assertRejects(stmtId, withParam(base, param, List.of("A", "  ")));
    }

    private static void assertZeroHitLongCollection(
            String stmtId, String param, Map<String, Object> base, String falsePredicate, String inFragment) {
        String nullSql = renderSql(stmtId, withParam(base, param, null));
        assertThat(nullSql).contains(falsePredicate).doesNotContain(inFragment);
        String emptySql = renderSql(stmtId, withParam(base, param, List.of()));
        assertThat(emptySql).contains(falsePredicate).doesNotContain(inFragment);
        assertRejects(stmtId, withParam(base, param, listWithNull(1L)));
    }

    private static void assertRejects(String stmtId, Map<String, Object> params) {
        assertThatThrownBy(() -> configuration.getMappedStatement(stmtId).getBoundSql(params))
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
    }

    private static String renderSql(String stmtId, Map<String, Object> params) {
        BoundSql boundSql = configuration.getMappedStatement(stmtId).getBoundSql(params);
        return boundSql.getSql().toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }

    private static Map<String, Object> withParam(Map<String, Object> base, String key, Object value) {
        Map<String, Object> copy = new HashMap<>(base);
        copy.put(key, value);
        return copy;
    }

    private static <T> List<T> listWithNull(T first) {
        return new ArrayList<>(Arrays.asList(first, null));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
