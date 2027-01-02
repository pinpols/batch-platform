package io.github.pinpols.batch.common.sql;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;

@DisplayName("SelectSqlAstValidator — schema 白名单校验")
class SelectSqlAstValidatorTest {

    @Test
    @DisplayName("schema 白名单大小写不敏感且忽略空元素")
    void shouldAllowMatchingSchemaCaseInsensitivelyAndIgnoreNullEntries() throws Exception {
        Statement stmt = CCJSqlParserUtil.parse("SELECT id FROM BIZ.orders");

        SelectSqlAstValidator.SchemaViolation violation =
                SelectSqlAstValidator.findSchemaViolation(stmt, Arrays.asList(null, "biz", "reporting"));

        assertThat(violation).isNull();
    }

    @Test
    @DisplayName("缺少 schema 前缀的表名返回无前缀违规")
    void shouldRejectUnqualifiedTableName() throws Exception {
        Statement stmt = CCJSqlParserUtil.parse("SELECT id FROM orders");

        SelectSqlAstValidator.SchemaViolation violation =
                SelectSqlAstValidator.findSchemaViolation(stmt, List.of("biz"));

        assertThat(violation).isEqualTo(new SelectSqlAstValidator.SchemaViolation("orders", true));
    }

    @Test
    @DisplayName("不在白名单内的 schema 返回非法 schema 违规")
    void shouldRejectDisallowedSchema() throws Exception {
        Statement stmt = CCJSqlParserUtil.parse("SELECT id FROM pg_catalog.pg_tables");

        SelectSqlAstValidator.SchemaViolation violation =
                SelectSqlAstValidator.findSchemaViolation(stmt, List.of("biz"));

        assertThat(violation).isEqualTo(new SelectSqlAstValidator.SchemaViolation("pg_catalog", false));
    }
}
