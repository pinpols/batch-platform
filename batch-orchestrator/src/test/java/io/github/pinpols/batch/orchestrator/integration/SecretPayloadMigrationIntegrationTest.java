package io.github.pinpols.batch.orchestrator.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.pinpols.batch.common.config.BatchKmsProperties;
import io.github.pinpols.batch.common.config.BatchSecurityProperties;
import io.github.pinpols.batch.common.service.BatchObjectCryptoService;
import io.github.pinpols.batch.common.service.SecretPayloadProtector;
import io.github.pinpols.batch.common.startup.SecretPayloadFlywayCallback;
import io.github.pinpols.batch.testing.TestPostgresContainers;

/** 验证平台基线迁移后 secret_version 载荷保护约束生效，且拒绝明文与字段缺失写入。 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("密钥载荷保护迁移:全新迁移后最终约束生效,接受密文并拒绝明文与字段缺失写入")
class SecretPayloadMigrationIntegrationTest {

    private static final String LEGACY_PAYLOAD = "{\"format\":\"PLAINTEXT\",\"token\":\"legacy-plain-token\"}";
    private static final String V210_NULL_CHECK_PAYLOAD = "{\"token\":\"v210-null-check-plain-token\"}";

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = TestPostgresContainers.create("secret_payload_migration");

    @Test
    @DisplayName("全量基线迁移后约束已验证生效,密文写入成功,明文与字段缺失写入均被拒绝")
    void shouldEnforceProtectedPayloadConstraint_whenMigratingPlatformBaseline() {
        final String insertSecretVersionSql = """
            insert into batch.secret_version(
              tenant_id, secret_ref, secret_name, version_no, secret_status,
              current_version, secret_payload
            ) values ('tenant-a', ?, ?, 1, 'DRAFT', false, ?::jsonb)
            """;

        SecretPayloadProtector protector = secretPayloadProtector();
        SecretPayloadFlywayCallback callback = new SecretPayloadFlywayCallback(protector);
        flyway(callback).load().migrate();

        JdbcTemplate jdbc = jdbcTemplate();
        String protectedPayload = protector.protect(LEGACY_PAYLOAD);
        jdbc.update(insertSecretVersionSql, "protected-ref", "Protected Secret", protectedPayload);

        String storedPayload = secretPayload(jdbc, "protected-ref");
        assertThat(storedPayload).contains(SecretPayloadProtector.FORMAT).doesNotContain("legacy-plain-token");
        assertThat(constraintValidated(jdbc)).isTrue();
        assertThatThrownBy(() -> jdbc.update(insertSecretVersionSql, "plain-ref", "Plain Secret", LEGACY_PAYLOAD))
                .hasMessageContaining("ck_secret_version_payload_protected");
        assertThatThrownBy(() -> jdbc.update(
                        insertSecretVersionSql, "missing-fields-ref", "Missing Fields", V210_NULL_CHECK_PAYLOAD))
                .hasMessageContaining("ck_secret_version_payload_protected");
    }

    private static FluentConfiguration flyway(SecretPayloadFlywayCallback callback) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas("batch", "quartz")
                .defaultSchema("batch")
                .locations("classpath:db/migration")
                .callbacks(callback)
                .configuration(Map.of("flyway.postgresql.transactional.lock", "false"));
    }

    private static JdbcTemplate jdbcTemplate() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        return new JdbcTemplate(dataSource);
    }

    private static SecretPayloadProtector secretPayloadProtector() {
        BatchSecurityProperties securityProperties = new BatchSecurityProperties();
        securityProperties.setBypassMode(false);
        BatchKmsProperties kmsProperties = new BatchKmsProperties();
        kmsProperties.setDefaultKeyRef("migration-test");
        kmsProperties.setKeys(Map.of(
                "migration-test",
                Base64.getEncoder()
                        .encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8))));
        return new SecretPayloadProtector(new BatchObjectCryptoService(securityProperties, kmsProperties));
    }

    private static String secretPayload(JdbcTemplate jdbc, String secretRef) {
        final String selectSecretPayloadSql = """
        select secret_payload::text from batch.secret_version where secret_ref = ?
    """;

        return jdbc.queryForObject(selectSecretPayloadSql, String.class, secretRef);
    }

    private static boolean constraintValidated(JdbcTemplate jdbc) {
        final String selectConvalidatedSql = """
        select convalidated
          from pg_constraint
         where conname = 'ck_secret_version_payload_protected'
           and conrelid = 'batch.secret_version'::regclass
        """;

        return Boolean.TRUE.equals(jdbc.queryForObject(selectConvalidatedSql, Boolean.class));
    }
}
