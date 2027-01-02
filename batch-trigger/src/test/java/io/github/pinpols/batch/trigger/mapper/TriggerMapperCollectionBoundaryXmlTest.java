package io.github.pinpols.batch.trigger.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * K37–K38 (`ScheduledOccurrenceMapper` F144、`TriggerOutboxEventMapper` F145–F146)
 * MyBatis {@link XMLMapperBuilder} 集合参数边界回归测试。
 */
@DisplayName("K37-K38 Trigger Mapper 集合参数边界渲染守卫 (F144-F146)")
class TriggerMapperCollectionBoundaryXmlTest {

    private static final String SCHEDULED_OCCURRENCE_MAPPER =
            "io.github.pinpols.batch.trigger.mapper.ScheduledOccurrenceMapper";
    private static final String TRIGGER_OUTBOX_MAPPER =
            "io.github.pinpols.batch.trigger.mapper.TriggerOutboxEventMapper";

    private static Configuration configuration;

    @BeforeAll
    static void loadMappers() throws Exception {
        configuration = new Configuration();
        List<String> resources = List.of(
                "mapper/CommonFragments.xml",
                "mapper/ScheduledOccurrenceMapper.xml",
                "mapper/TriggerOutboxEventMapper.xml");
        for (String resource : resources) {
            try (InputStream input =
                    Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
                assertThat(input).as("classpath resource %s", resource).isNotNull();
                new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
    }

    @Test
    @DisplayName("K37/F144: insertPlannedBatch 拒绝 null、空集合与含 null 元素的 fires，并支持单/多行插入")
    void shouldGuardInsertPlannedBatchFires() {
        String stmt = SCHEDULED_OCCURRENCE_MAPPER + ".insertPlannedBatch";

        for (Object invalidFires :
                Arrays.asList(null, List.of(), Arrays.asList(fireRow("2027-01-02T01:00:00Z"), null))) {
            Map<String, Object> params = plannedBatchParams(invalidFires);
            assertThatThrownBy(() -> render(stmt, params))
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasRootCauseMessage(
                            "Mapper collection parameter must not be null, empty, or contain null/blank elements: fires");
        }

        String singleSql = normalize(render(stmt, plannedBatchParams(List.of(fireRow("2027-01-02T01:00:00Z")))));
        assertThat(singleSql)
                .startsWith("insert into batch.scheduled_occurrence")
                .contains("values (?, ?, ?, ?, ?, ?, ?, ?) on conflict");

        String multiSql = normalize(render(
                stmt, plannedBatchParams(List.of(fireRow("2027-01-02T01:00:00Z"), fireRow("2027-01-02T02:00:00Z")))));
        assertThat(multiSql)
                .startsWith("insert into batch.scheduled_occurrence")
                .contains("values (?, ?, ?, ?, ?, ?, ?, ?) , (?, ?, ?, ?, ?, ?, ?, ?) on conflict");
    }

    @Test
    @DisplayName("K38/F145: markPublishedBatch 拒绝 null、空集合与含 null 元素的 ids，保留 claimToken 守卫")
    void shouldGuardMarkPublishedBatchIds() {
        String stmt = TRIGGER_OUTBOX_MAPPER + ".markPublishedBatch";

        for (Object invalidIds : Arrays.asList(null, List.of(), Arrays.asList(10L, null))) {
            Map<String, Object> params = markPublishedParams(invalidIds);
            assertThatThrownBy(() -> render(stmt, params))
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasRootCauseMessage(
                            "Mapper collection parameter must not be null, empty, or contain null/blank elements: ids");
        }

        String singleSql = normalize(render(stmt, markPublishedParams(List.of(10L))));
        assertThat(singleSql)
                .startsWith("update batch.trigger_outbox_event")
                .contains("where id in ( ? )")
                .contains("and publish_status = ?")
                .contains("and publish_claim_token = ?::uuid");

        String multiSql = normalize(render(stmt, markPublishedParams(List.of(10L, 11L))));
        assertThat(multiSql).contains("where id in ( ? , ? )").contains("and publish_claim_token = ?::uuid");
    }

    @Test
    @DisplayName("K38/F146: countByStatuses 拒绝 null、空集合、含 null 或空白元素的 statuses")
    void shouldGuardCountByStatuses() {
        String stmt = TRIGGER_OUTBOX_MAPPER + ".countByStatuses";

        for (Object invalidStatuses :
                Arrays.asList(null, List.of(), Arrays.asList("NEW", null), List.of("NEW", "  "))) {
            Map<String, Object> params = new HashMap<>();
            params.put("statuses", invalidStatuses);
            assertThatThrownBy(() -> render(stmt, params))
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasRootCauseMessage(
                            "Mapper collection parameter must not be null, empty, or contain null/blank elements: statuses");
        }

        Map<String, Object> singleParams = Map.of("statuses", List.of("NEW"));
        assertThat(normalize(render(stmt, singleParams)))
                .contains("from batch.trigger_outbox_event where publish_status in ( ? )");

        Map<String, Object> multiParams = Map.of("statuses", List.of("NEW", "FAILED"));
        assertThat(normalize(render(stmt, multiParams)))
                .contains("from batch.trigger_outbox_event where publish_status in ( ? , ? )");
    }

    private static Map<String, Object> plannedBatchParams(Object fires) {
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", "tenant-a");
        params.put("workflowDefinitionId", 10L);
        params.put("workflowCode", "WF_A");
        params.put("scheduleVersion", 1);
        params.put("calendarCode", "CN_WORKDAY");
        params.put("targetStatus", "PLANNED");
        params.put("fires", fires);
        return params;
    }

    private static Map<String, Object> fireRow(String instantIso) {
        return Map.of(
                "scheduledFireTime", Instant.parse(instantIso),
                "bizDate", LocalDate.parse("2027-01-02"));
    }

    private static Map<String, Object> markPublishedParams(Object ids) {
        Map<String, Object> params = new HashMap<>();
        params.put("ids", ids);
        params.put("status", "PUBLISHED");
        params.put("publishingStatus", "PUBLISHING");
        params.put("claimToken", "00000000-0000-0000-0000-000000000001");
        return params;
    }

    private static String render(String statementId, Object params) {
        return configuration.getMappedStatement(statementId).getBoundSql(params).getSql();
    }

    private static String normalize(String sql) {
        return sql.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
