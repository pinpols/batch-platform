package io.github.pinpols.batch.console.domain.ops.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.InputStream;
import java.util.List;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.ResultMap;
import org.apache.ibatis.mapping.ResultMapping;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.model.PageRequest;
import io.github.pinpols.batch.console.domain.ops.query.OutboxEventQuery;
import io.github.pinpols.batch.console.domain.ops.view.OutboxEventRow;
import io.github.pinpols.batch.console.domain.ops.view.OutboxEventStatusStat;

@DisplayName("Outbox 主表投影与查询 SQL: 构造参数类型与无重试记录过滤一致")
class ConsoleOutboxEventReadMapperXmlTest {

    private static final String MAPPER = "mapper/ConsoleOutboxEventReadMapper.xml";
    private static final String NAMESPACE =
            "io.github.pinpols.batch.console.domain.ops.mapper.ConsoleOutboxEventReadMapper";

    /**
     * MyBatis 按 &lt;arg javaType&gt; 精确查找构造器；别名 long 指包装类型 Long，原始类型需写 _long。
     * 写错时只有运行到该查询才抛 NoSuchMethodException（Outbox 状态统计接口因此返回 500）。
     */
    @Test
    @DisplayName("resultMap 声明的构造参数类型能找到 OutboxEventStatusStat 和 OutboxEventRow 的构造器")
    void shouldResolveRecordConstructorFromDeclaredArgTypes() throws Exception {
        Configuration configuration = parseMapper();
        assertConstructorMatches(configuration, "OutboxEventStatusStatMap", OutboxEventStatusStat.class);
        assertConstructorMatches(configuration, "OutboxEventRowMap", OutboxEventRow.class);
    }

    @Test
    @DisplayName("多状态与无重试记录条件在列表查询和总数查询中保持一致")
    void shouldGenerateConsistentSqlForMultiStatusAndNoRetryRecordFilter() throws Exception {
        Configuration configuration = parseMapper();
        OutboxEventQuery query = OutboxEventQuery.builder()
                .tenantId("tenant-a")
                .eventId(42L)
                .publishStatus("NEW")
                .publishStatuses(List.of("FAILED", "GIVE_UP"))
                .keyword("order_1")
                .hasRetryRecord(false)
                .pageRequest(new PageRequest(1, 20))
                .build();

        String selectSql = configuration
                .getMappedStatement(NAMESPACE + ".selectByQuery")
                .getBoundSql(query)
                .getSql();
        String countSql = configuration
                .getMappedStatement(NAMESPACE + ".countByQuery")
                .getBoundSql(query)
                .getSql();

        for (String sql : List.of(selectSql, countSql)) {
            assertThat(sql).contains("where e.tenant_id = ?");
            assertThat(sql).contains("and e.id = ?");
            assertThat(sql).contains("and e.publish_status in");
            assertThat(sql).doesNotContain("and e.publish_status = ?");
            assertThat(sql).contains("and not exists");
            assertThat(sql).contains("strpos(lower(concat_ws(");
        }
    }

    private static Configuration parseMapper() throws Exception {
        Configuration configuration = new Configuration();
        try (InputStream inputStream =
                Thread.currentThread().getContextClassLoader().getResourceAsStream(MAPPER)) {
            assertThat(inputStream).as(MAPPER).isNotNull();
            new XMLMapperBuilder(inputStream, configuration, MAPPER, configuration.getSqlFragments()).parse();
        }
        return configuration;
    }

    private static void assertConstructorMatches(Configuration configuration, String resultMapId, Class<?> recordType) {
        ResultMap resultMap = configuration.getResultMap(NAMESPACE + "." + resultMapId);
        Class<?>[] argTypes = resultMap.getConstructorResultMappings().stream()
                .map(ResultMapping::getJavaType)
                .toArray(Class<?>[]::new);

        assertThatCode(() -> recordType.getDeclaredConstructor(argTypes)).doesNotThrowAnyException();
    }
}
