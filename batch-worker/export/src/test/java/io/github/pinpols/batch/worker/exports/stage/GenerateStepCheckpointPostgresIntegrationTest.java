package io.github.pinpols.batch.worker.exports.stage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.io.Resources;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.plugin.ExportDataContext;
import io.github.pinpols.batch.common.plugin.ExportDataPlugin;
import io.github.pinpols.batch.common.utils.PrivateTempFiles;
import io.github.pinpols.batch.testing.TestPostgresContainers;
import io.github.pinpols.batch.worker.core.config.WorkerCheckpointProperties;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineStageProgressRegistry;
import io.github.pinpols.batch.worker.core.infrastructure.checkpoint.DefaultProcessingPositionStore;
import io.github.pinpols.batch.worker.core.infrastructure.checkpoint.ProcessingPosition;
import io.github.pinpols.batch.worker.core.infrastructure.checkpoint.ProcessingPositionStore;
import io.github.pinpols.batch.worker.core.infrastructure.checkpoint.ProcessingStage;
import io.github.pinpols.batch.worker.core.mapper.PipelineProgressMapper;
import io.github.pinpols.batch.worker.core.support.ExecutionContext;
import io.github.pinpols.batch.worker.exports.config.ExportWorkerConfiguration;
import io.github.pinpols.batch.worker.exports.domain.ExportJobContext;
import io.github.pinpols.batch.worker.exports.domain.ExportPayload;
import io.github.pinpols.batch.worker.exports.domain.ExportStageResult;
import io.github.pinpols.batch.worker.exports.plugin.ExportDataPluginRegistry;
import io.github.pinpols.batch.worker.exports.stage.format.DelimitedExportFormat;
import io.github.pinpols.batch.worker.exports.stage.format.ExportFormatStrategyRegistry;
import io.github.pinpols.batch.worker.exports.stage.format.GenerateCursorCodec;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Phase 2.3 Export 真实 PostgreSQL 19 集成测试：验证真实 {@code batch.pipeline_progress} 位点表下的
 * 临时文件落盘、字节位点、cursor 续跑、截断恢复，以及进度展示 publish/clear 异常完全隔离。
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("Phase 2.3 Export GENERATE 真实 PG 19 位点续跑与进度异常隔离")
class GenerateStepCheckpointPostgresIntegrationTest {

    private static final String TENANT = "t1";
    private static final long PIPELINE_INSTANCE_ID = 88001L;

    @Container
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer POSTGRES = TestPostgresContainers.platform();

    @Test
    @DisplayName("页 2 崩溃后从真实 PG 19 字节位点+cursor 截断续写，且进度 publish/clear 抛错不阻断位点与完成")
    void shouldResumeFromRealPostgresCheckpointAndIsolateProgressFailures() throws Exception {
        DriverManagerDataSource ds =
                new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        String createSchemaSql = "create schema if not exists batch";
        String createInstanceSql = """
                create table if not exists batch.pipeline_instance (
                    id bigint primary key, tenant_id varchar(64) not null, started_at timestamptz)
                """;
        String createProgressSql = """
                create table if not exists batch.pipeline_progress (
                    id bigserial primary key, tenant_id varchar(64) not null,
                    pipeline_instance_id bigint not null, stage varchar(32) not null,
                    position_marker varchar(512), processed_count bigint not null default 0,
                    completed boolean not null default false, completed_at timestamptz,
                    created_at timestamptz not null default current_timestamp,
                    updated_at timestamptz not null default current_timestamp,
                    unique (tenant_id, pipeline_instance_id, stage))
                """;
        jdbc.execute(createSchemaSql);
        jdbc.execute(createInstanceSql);
        jdbc.execute(createProgressSql);
        jdbc.update(
                "insert into batch.pipeline_instance (id, tenant_id) values (?, ?) on conflict (id) do nothing",
                PIPELINE_INSTANCE_ID,
                TENANT);

        Configuration cfg = new Configuration(new Environment("export-pg-it", new JdbcTransactionFactory(), ds));
        String resource = "mapper/PipelineProgressMapper.xml";
        try (InputStream input = Resources.getResourceAsStream(resource)) {
            new XMLMapperBuilder(input, cfg, resource, cfg.getSqlFragments()).parse();
        }
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(cfg);

        AtomicInteger page2Calls = new AtomicInteger(0);
        ExportDataPlugin pagedPlugin = new ExportDataPlugin() {
            @Override
            public String id() {
                return "pg_export_test";
            }

            @Override
            public Map<String, Object> loadBatch(ExportDataContext ctx) {
                return Map.of("id", 1L, "batch_no", "B-PG-01", "total_count", 4L);
            }

            @Override
            public DetailPage loadDetailPage(ExportDataContext ctx, Long batchId, int pageSize, Object cursor) {
                if (cursor == null) {
                    return new DetailPage(
                            List.of(Map.of("id", 1, "name", "A1"), Map.of("id", 2, "name", "A2")), "cursor-page-2");
                }
                if ("cursor-page-2".equals(cursor)) {
                    if (page2Calls.incrementAndGet() == 1) {
                        throw new IllegalStateException("simulated crash loading page 2");
                    }
                    return new DetailPage(List.of(Map.of("id", 3, "name", "A3"), Map.of("id", 4, "name", "A4")), null);
                }
                return new DetailPage(List.of(), null);
            }
        };

        PipelineStageProgressRegistry failingProgress = new PipelineStageProgressRegistry() {
            @Override
            public void publish(
                    ExecutionContext context,
                    String stageCode,
                    Long rowsProcessed,
                    Long totalRowsHint,
                    Milestone milestone) {
                throw new IllegalStateException("simulated export progress failure");
            }

            @Override
            public void clear(ExecutionContext context, String stageCode) {
                throw new IllegalStateException("simulated export progress clear failure");
            }
        };

        ObjectMapper mapper = new ObjectMapper();
        WorkerCheckpointProperties checkpointProps = new WorkerCheckpointProperties();
        checkpointProps.setEnabled(true);
        ExportWorkerConfiguration workerCfg = new ExportWorkerConfiguration(
                "export-pg-it", "EXPORT", TENANT, 15000L, "t", "g", List.of(), 1000L, null);

        Path deterministicFile = PrivateTempFiles.resolveUnderTempRoot("file-batch-export")
                .resolve("inst-" + PIPELINE_INSTANCE_ID + ".csv");
        Files.deleteIfExists(deterministicFile);

        try (SqlSession session = factory.openSession(true)) {
            ProcessingPositionStore realPgStore = new DefaultProcessingPositionStore(
                    session.getMapper(PipelineProgressMapper.class),
                    new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class));
            GenerateRuntimeSupport runtimeSupport = new GenerateRuntimeSupport(
                    checkpointProps, realPgStore, new GenerateCursorCodec(), failingProgress);
            GenerateStep step = new GenerateStep(
                    new ExportDataPluginRegistry(List.of(pagedPlugin)),
                    new ExportFormatStrategyRegistry(List.of(new DelimitedExportFormat(mapper))),
                    workerCfg,
                    mapper,
                    runtimeSupport);

            // 1. 首次执行：页 1 落盘并推进真实 PG 19 位点，页 2 崩溃
            ExportStageResult first = step.execute(newExportContext());
            assertThat(first.success()).isFalse();
            ProcessingPosition afterCrash = realPgStore.load(TENANT, PIPELINE_INSTANCE_ID, ProcessingStage.GENERATE);
            assertThat(afterCrash.processedCount()).isEqualTo(2L);
            assertThat(afterCrash.completed()).isFalse();

            // 2. 重派续跑：从真实 PG 19 位点+cursor 截断续写，即使进度 publish/clear 均抛错仍成功完成
            ExportJobContext resumedCtx = newExportContext();
            ExportStageResult resumed = step.execute(resumedCtx);
            assertThat(resumed.success()).isTrue();
            assertThat(resumedCtx.getAttributes().get(PipelineRuntimeKeys.RECORD_COUNT))
                    .isEqualTo(4L);
            Path generatedFile =
                    Path.of(String.valueOf(resumedCtx.getAttributes().get(PipelineRuntimeKeys.GENERATED_FILE_PATH)));
            List<String> lines = Files.readAllLines(generatedFile);
            // 1 行表头 + 4 行明细，不重不漏
            assertThat(lines).hasSize(5);
            assertThat(realPgStore
                            .load(TENANT, PIPELINE_INSTANCE_ID, ProcessingStage.GENERATE)
                            .completed())
                    .isTrue();

            // 3. 重复重派：已完成且文件字节指纹一致，幂等跳过不重生成
            ExportJobContext dupCtx = newExportContext();
            ExportStageResult dup = step.execute(dupCtx);
            assertThat(dup.success()).isTrue();
            assertThat(dupCtx.getAttributes().get(PipelineRuntimeKeys.RECORD_COUNT))
                    .isEqualTo(4L);
        } finally {
            Files.deleteIfExists(deterministicFile);
        }
    }

    private static ExportJobContext newExportContext() {
        ExportJobContext ctx = new ExportJobContext();
        ctx.setTenantId(TENANT);
        ctx.setJobCode("EXPORT_PG_IT");
        ctx.setBizDate("2027-01-01");
        ctx.setWorkerId("export-pg-it");
        ExportPayload payload =
                new ExportPayload(null, null, "TMPL_PG", "B-PG-01", null, null, null, null, null, null, Map.of());
        Map<String, Object> attrs = new HashMap<>();
        attrs.put("exportPayload", payload);
        attrs.put(PipelineRuntimeKeys.PIPELINE_INSTANCE_ID, PIPELINE_INSTANCE_ID);
        attrs.put(PipelineRuntimeKeys.EXPORT_FILE_FORMAT_TYPE, "DELIMITED");
        attrs.put(
                PipelineRuntimeKeys.TEMPLATE_CONFIG,
                Map.of("export_data_ref", "pg_export_test", "pageSize", 2, "columns", List.of("id", "name")));
        ctx.setAttributes(attrs);
        return ctx;
    }
}
