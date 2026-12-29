package io.github.pinpols.batch.console.domain.job.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("作业定义维护 Mapper SQL")
class JobDefinitionMapperXmlTest {

    @Test
    @DisplayName("更新参数 schema 时显式转换为 jsonb")
    void shouldCastParamSchemaToJsonb_whenUpdatingJobDefinition() {
        Configuration configuration = new Configuration();
        parseMapper(configuration, "mapper/CommonFragments.xml");
        parseMapper(configuration, "mapper/JobDefinitionMapper.xml");

        String sql = configuration
                .getMappedStatement(
                        "io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper.updateJobDefinitionMaintenance")
                .getBoundSql(Map.of(
                        "defaultParamsSpecified", false,
                        "enabled", true))
                .getSql();

        assertThat(sql).contains("param_schema = ?::jsonb");
    }

    @Test
    @DisplayName("普通编辑未传 enabled 或回滚 executionOnly=true 时不写入 enabled 列，避免触发非空约束或覆盖并发停用")
    void shouldOmitEnabledColumn_whenEnabledIsNullOrExecutionOnly() {
        Configuration configuration = new Configuration();
        parseMapper(configuration, "mapper/CommonFragments.xml");
        parseMapper(configuration, "mapper/JobDefinitionMapper.xml");

        Map<String, Object> ordinaryEditParams = new HashMap<>();
        ordinaryEditParams.put("defaultParamsSpecified", false);
        ordinaryEditParams.put("executionOnly", false);
        ordinaryEditParams.put("enabled", null);
        String ordinaryEditSql = configuration
                .getMappedStatement(
                        "io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper.updateJobDefinitionMaintenance")
                .getBoundSql(ordinaryEditParams)
                .getSql();
        assertThat(ordinaryEditSql).doesNotContain("enabled = ?");
        assertThat(ordinaryEditSql).contains("job_name = ?");
        assertThat(ordinaryEditSql).contains("description = ?");
        assertThat(ordinaryEditSql).contains("biz_type = coalesce(?, biz_type)");
        assertThat(ordinaryEditSql).contains("dag_enabled = coalesce(?, dag_enabled)");

        String rollbackSql = configuration
                .getMappedStatement(
                        "io.github.pinpols.batch.console.domain.job.mapper.JobDefinitionMapper.updateJobDefinitionMaintenance")
                .getBoundSql(Map.of(
                        "defaultParamsSpecified", false,
                        "executionOnly", true,
                        "enabled", true))
                .getSql();
        assertThat(rollbackSql).doesNotContain("enabled = ?");
        assertThat(rollbackSql).doesNotContain("job_name = ?");
        assertThat(rollbackSql).doesNotContain("description = ?");
        assertThat(rollbackSql).contains("biz_type = ?");
        assertThat(rollbackSql).doesNotContain("biz_type = coalesce(?, biz_type)");
    }

    private static void parseMapper(Configuration configuration, String resource) {
        try (InputStream inputStream =
                Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            assertThat(inputStream).as(resource).isNotNull();
            byte[] mapperBytes = inputStream.readAllBytes();
            new XMLMapperBuilder(
                            new ByteArrayInputStream(mapperBytes),
                            configuration,
                            resource,
                            configuration.getSqlFragments())
                    .parse();
        } catch (Exception ex) {
            throw new AssertionError("failed to validate " + resource, ex);
        }
    }
}
