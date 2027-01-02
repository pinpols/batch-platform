package io.github.pinpols.batch.worker.dispatchs.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.time.Instant;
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
 * K39–K40 (`DispatchChannelHealthMapper` F147、`FileDispatchMapper` F148)
 * MyBatis {@link XMLMapperBuilder} 集合参数边界回归测试。
 */
@DisplayName("K39-K40 Dispatch Mapper 集合参数边界渲染守卫 (F147-F148)")
class DispatchMapperCollectionBoundaryXmlTest {

    private static final String HEALTH_MAPPER =
            "io.github.pinpols.batch.worker.dispatchs.mapper.DispatchChannelHealthMapper";
    private static final String FILE_DISPATCH_MAPPER =
            "io.github.pinpols.batch.worker.dispatchs.mapper.FileDispatchMapper";

    private static Configuration configuration;

    @BeforeAll
    static void loadMappers() throws Exception {
        configuration = new Configuration();
        List<String> resources = List.of(
                "mapper/CommonFragments.xml",
                "mapper/DispatchChannelHealthMapper.xml",
                "mapper/FileDispatchMapper.xml");
        for (String resource : resources) {
            try (InputStream input =
                    Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
                assertThat(input).as("classpath resource %s", resource).isNotNull();
                new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
    }

    @Test
    @DisplayName("K39/F147: findEnabledProbeChannels 对 null/空 types 零命中，拒绝 null/空白元素，合法值保留启用与到期条件")
    void shouldGuardFindEnabledProbeChannelsTypes() {
        String stmt = HEALTH_MAPPER + ".findEnabledProbeChannels";

        for (Object emptyTypes : Arrays.asList(null, List.of())) {
            String sql = normalize(render(stmt, probeParams(emptyTypes)));
            assertThat(sql)
                    .startsWith("select ")
                    .contains("where c.enabled = true and c.is_deleted = false and false")
                    .doesNotContain("c.channel_type in")
                    .contains("order by h.next_probe_at nulls first, c.tenant_id, c.channel_code limit ?");
        }

        for (Object invalidTypes : Arrays.asList(Arrays.asList("HTTP", null), List.of("HTTP", "  "))) {
            Map<String, Object> params = probeParams(invalidTypes);
            assertThatThrownBy(() -> render(stmt, params))
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasRootCauseMessage(
                            "Mapper collection parameter must not be null, empty, or contain null/blank elements: types");
        }

        String singleSql = normalize(render(stmt, probeParams(List.of("HTTP"))));
        assertThat(singleSql)
                .contains("and c.channel_type in ( ? )")
                .contains("and (h.next_probe_at is null or h.next_probe_at <= ?)")
                .endsWith("limit ?");

        String multiSql = normalize(render(stmt, probeParams(List.of("HTTP", "SFTP"))));
        assertThat(multiSql).contains("and c.channel_type in ( ? , ? )").endsWith("limit ?");
    }

    @Test
    @DisplayName("K40/F148: claimReceiptPollByIds 拒绝 null、空集合与含 null 元素的 ids，保留 SENT/PENDING 竞争条件与 RETURNING")
    void shouldGuardClaimReceiptPollByIds() {
        String stmt = FILE_DISPATCH_MAPPER + ".claimReceiptPollByIds";

        for (Object invalidIds : Arrays.asList(null, List.of(), Arrays.asList(100L, null))) {
            Map<String, Object> params = claimParams(invalidIds);
            assertThatThrownBy(() -> render(stmt, params))
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasRootCauseMessage(
                            "Mapper collection parameter must not be null, empty, or contain null/blank elements: ids");
        }

        String singleSql = normalize(render(stmt, claimParams(List.of(100L))));
        assertThat(singleSql)
                .startsWith("update batch.file_dispatch_record")
                .contains("where id in ( ? )")
                .contains("and dispatch_status = 'sent'")
                .contains("and receipt_status = 'pending'")
                .contains("returning tenant_id, file_id, channel_code, external_request_id, dispatch_attempt");

        String multiSql = normalize(render(stmt, claimParams(List.of(100L, 101L))));
        assertThat(multiSql)
                .contains("where id in ( ? , ? )")
                .contains("and dispatch_status = 'sent'")
                .contains("and receipt_status = 'pending'");
    }

    private static Map<String, Object> probeParams(Object types) {
        Map<String, Object> params = new HashMap<>();
        params.put("types", types);
        params.put("now", Instant.parse("2027-01-02T00:00:00Z"));
        params.put("limit", 20);
        return params;
    }

    private static Map<String, Object> claimParams(Object ids) {
        Map<String, Object> params = new HashMap<>();
        params.put("ids", ids);
        params.put("claimToken", "claim-token-1");
        params.put("claimLeaseSeconds", 60);
        return params;
    }

    private static String render(String statementId, Object params) {
        return configuration.getMappedStatement(statementId).getBoundSql(params).getSql();
    }

    private static String normalize(String sql) {
        return sql.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
