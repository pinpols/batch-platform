package io.github.pinpols.batch.console.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.model.PageRequest;

/**
 * MAP-06: Console API MyBatis 动态 SQL 参数边界回归测试。
 *
 * <p>使用真实 MyBatis {@link XMLMapperBuilder} 加载 {@code CommonFragments} 与 Console Mapper XML，
 * 持续守护共享分页片段与 M01（{@code JobInstanceMapper.selectByInstanceNos}）空集合边界。
 */
@DisplayName("MAP-06 Console API MyBatis 动态 SQL 参数边界回归守卫")
class ConsoleDynamicSqlParameterBoundaryRegressionTest {

    private static final String COMMON_FRAGMENTS = "io.github.pinpols.batch.common.mapper.CommonFragments";
    private static final String JOB_INSTANCE_MAPPER =
            "io.github.pinpols.batch.console.domain.job.mapper.JobInstanceMapper";
    private static final Pattern DANGLING_IN_PATTERN =
            Pattern.compile("(?is)\\bin\\s*(order\\s+by|limit|group\\s+by|\\))");

    private static Configuration configuration;

    @BeforeAll
    static void loadMappers() throws Exception {
        configuration = new Configuration();
        List<String> resources = List.of("mapper/CommonFragments.xml", "mapper/JobInstanceMapper.xml");
        for (String resource : resources) {
            try (InputStream input =
                    Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
                assertThat(input).as("classpath resource %s", resource).isNotNull();
                new XMLMapperBuilder(input, configuration, resource, configuration.getSqlFragments()).parse();
            }
        }
    }

    @Test
    @DisplayName("CommonFragments.offsetPageClause 在有分页与无分页参数下均正确渲染")
    void shouldRenderCommonOffsetPageClause_forPagedAndUnpagedQueries() {
        assertThat(configuration.getSqlFragments()).containsKey(COMMON_FRAGMENTS + ".offsetPageClause");

        Map<String, Object> pagedParams = new HashMap<>();
        pagedParams.put("tenantId", "tenant-a");
        pagedParams.put("pageRequest", new PageRequest(2, 20));
        BoundSql pagedBound = configuration
                .getMappedStatement(JOB_INSTANCE_MAPPER + ".selectByQuery")
                .getBoundSql(pagedParams);
        String pagedSql = normalize(pagedBound.getSql());
        assertThat(pagedSql).endsWith("limit ? offset ?");
        assertThat(pagedBound.getAdditionalParameter("offset")).isEqualTo(20);

        Map<String, Object> unpagedParams = new HashMap<>();
        unpagedParams.put("tenantId", "tenant-a");
        String unpagedSql = normalize(configuration
                .getMappedStatement(JOB_INSTANCE_MAPPER + ".selectByQuery")
                .getBoundSql(unpagedParams)
                .getSql());
        assertThat(unpagedSql).doesNotContain("limit ? offset ?");
    }

    @Test
    @DisplayName("M01: JobInstanceMapper.selectByInstanceNos 空/null 集合安全短路且不生成悬空 IN")
    void shouldRenderSafeShortCircuit_whenSelectByInstanceNosGivenEmptyOrNull() {
        String emptySql = normalize(renderSelectByInstanceNos("tenant-a", List.of()));
        assertNoDanglingIn(emptySql, "empty list");
        assertThat(emptySql)
                .contains("where tenant_id = ?")
                .contains("and false")
                .endsWith("order by id desc");

        String nullSql = normalize(renderSelectByInstanceNos("tenant-a", null));
        assertNoDanglingIn(nullSql, "null list");
        assertThat(nullSql)
                .contains("where tenant_id = ?")
                .contains("and false")
                .endsWith("order by id desc");
    }

    @Test
    @DisplayName("M01: JobInstanceMapper.selectByInstanceNos 单值与多值保留租户隔离、IN 占位与倒序")
    void shouldRenderValidInClause_whenSelectByInstanceNosGivenNonEmptyValues() {
        String singleSql = normalize(renderSelectByInstanceNos("tenant-a", List.of("INST-1")));
        assertNoDanglingIn(singleSql, "single value");
        assertThat(singleSql)
                .contains("where tenant_id = ?")
                .contains("and instance_no in ( ? )")
                .endsWith("order by id desc");

        String multiSql = normalize(renderSelectByInstanceNos("tenant-a", List.of("INST-1", "INST-2")));
        assertNoDanglingIn(multiSql, "multiple values");
        assertThat(multiSql)
                .contains("where tenant_id = ?")
                .contains("and instance_no in ( ? , ? )")
                .endsWith("order by id desc");
    }

    private static String renderSelectByInstanceNos(String tenantId, List<String> instanceNos) {
        Map<String, Object> params = new HashMap<>();
        params.put("tenantId", tenantId);
        params.put("instanceNos", instanceNos);
        return configuration
                .getMappedStatement(JOB_INSTANCE_MAPPER + ".selectByInstanceNos")
                .getBoundSql(params)
                .getSql();
    }

    private static void assertNoDanglingIn(String normalizedSql, String label) {
        assertThat(normalizedSql).as(label).startsWith("select ").doesNotStartWith("and ");
        assertThat(DANGLING_IN_PATTERN.matcher(normalizedSql).find())
                .as("dangling IN clause in %s: %s", label, normalizedSql)
                .isFalse();
    }

    private static String normalize(String sql) {
        return sql.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}
