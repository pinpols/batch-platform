package io.github.pinpols.batch.console.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.console.BatchConsoleApiApplication;
import io.github.pinpols.batch.console.domain.job.application.ConsoleJobDefinitionApplicationService;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionCreateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionRollbackRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDefinitionUpdateRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleJobDefinitionResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDetailResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDiffResponse;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionSummaryResponse;
import io.github.pinpols.batch.testing.AbstractIntegrationTest;

@SpringBootTest(
        classes = BatchConsoleApiApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "batch.kafka.namespace=job-versioning-it")
@DisplayName("BE-JOB-1227-01 作业定义版本管理：规范化去重、乐观锁、Diff 与追加式回滚 PostgreSQL 集成测试")
class JobDefinitionVersioningIntegrationTest extends AbstractIntegrationTest {

    private final ConsoleJobDefinitionApplicationService jobService;
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    JobDefinitionVersioningIntegrationTest(
            ConsoleJobDefinitionApplicationService jobService, JdbcTemplate jdbcTemplate) {
        this.jobService = jobService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Test
    @DisplayName("创建写 v1、非执行属性与等价 JSON 不递增版本、核心变更写 v2、停用后回滚到 v1 生成 v3 且保持停用")
    void shouldManageImmutableJobVersionsAndAppendOnlyRollbackEndToEnd() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        String tenantId = "jv-" + suffix;
        String jobCode = "JOB_VER_" + suffix;

        String insertTenantSql = "INSERT INTO batch.tenant (tenant_id, tenant_name, status) VALUES (?, ?, 'ACTIVE')";
        String insertCalendarSql = """
                INSERT INTO batch.business_calendar (tenant_id, calendar_code, calendar_name, timezone, enabled)
                VALUES (?, 'default_calendar', 'Default', 'Asia/Shanghai', TRUE)
                """;
        jdbcTemplate.update(insertTenantSql, tenantId, "Job Version Test Tenant");
        jdbcTemplate.update(insertCalendarSql, tenantId);

        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(
                        "admin", "N/A", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));

        try {
            // 1. 创建作业定义 -> 自动生成 v1 快照
            JobDefinitionCreateRequest createReq = new JobDefinitionCreateRequest();
            createReq.setTenantId(tenantId);
            createReq.setJobCode(jobCode);
            createReq.setJobName("版本测试作业");
            createReq.setJobType("GENERAL");
            createReq.setBizType("SETTLEMENT");
            createReq.setScheduleType("MANUAL");
            createReq.setTriggerMode("MANUAL");
            createReq.setTimeoutSeconds(600);
            createReq.setRetryPolicy("FIXED");
            createReq.setRetryMaxCount(1);
            createReq.setDefaultParams("{\"b\":2,\"a\":1}");
            createReq.setEnabled(true);

            ConsoleJobDefinitionResponse created = jobService.create(createReq);
            assertThat(created.version()).isEqualTo(1);
            Long jobId = created.id();

            List<JobDefinitionVersionSummaryResponse> afterCreate = jobService.listVersions(jobId, tenantId);
            assertThat(afterCreate).hasSize(1);
            assertThat(afterCreate.getFirst().version()).isEqualTo(1);
            assertThat(afterCreate.getFirst().changeType()).isEqualTo("CREATE");
            assertThat(afterCreate.getFirst().current()).isTrue();

            // 2. 仅修改非执行属性（名称/描述/监控阈值）+ 等价 JSON 键序 -> 版本号保持 v1，不新增快照
            JobDefinitionUpdateRequest metadataAndEquivalentJson = new JobDefinitionUpdateRequest();
            metadataAndEquivalentJson.setTenantId(tenantId);
            metadataAndEquivalentJson.setJobName("仅改名称");
            metadataAndEquivalentJson.setDescription("仅改说明");
            metadataAndEquivalentJson.setSoftRuntimeSeconds(120);
            metadataAndEquivalentJson.setDefaultParams("{ \"a\": 1, \"b\": 2 }");
            metadataAndEquivalentJson.setExpectedVersion(1);

            ConsoleJobDefinitionResponse afterMetadataUpdate = jobService.update(jobId, metadataAndEquivalentJson);
            assertThat(afterMetadataUpdate.version()).isEqualTo(1);
            assertThat(afterMetadataUpdate.jobName()).isEqualTo("仅改名称");
            assertThat(jobService.listVersions(jobId, tenantId)).hasSize(1);

            // 3. 修改执行核心字段（timeoutSeconds + defaultParams）-> 递增至 v2 并追加快照
            JobDefinitionUpdateRequest coreUpdate = new JobDefinitionUpdateRequest();
            coreUpdate.setTenantId(tenantId);
            coreUpdate.setTimeoutSeconds(1800);
            coreUpdate.setDefaultParams("{\"a\":10,\"b\":2}");
            coreUpdate.setExpectedVersion(1);
            coreUpdate.setChangeReason("提升大促超时与批量参数");

            ConsoleJobDefinitionResponse afterCoreUpdate = jobService.update(jobId, coreUpdate);
            assertThat(afterCoreUpdate.version()).isEqualTo(2);
            assertThat(jobService.listVersions(jobId, tenantId)).hasSize(2);

            // 4. 乐观锁冲突验证：持过期 expectedVersion=1 更新必须返回 409 CONFLICT
            JobDefinitionUpdateRequest staleUpdate = new JobDefinitionUpdateRequest();
            staleUpdate.setTenantId(tenantId);
            staleUpdate.setTimeoutSeconds(900);
            staleUpdate.setExpectedVersion(1);
            BizException conflict =
                    catchThrowableOfType(BizException.class, () -> jobService.update(jobId, staleUpdate));
            assertThat(conflict).isNotNull();
            assertThat(conflict.getCode()).isEqualTo(ResultCode.CONFLICT);
            assertThat(conflict.getMessageKey()).isEqualTo("error.job.version_conflict");

            // 5. Diff 验证 v1 vs v2
            JobDefinitionVersionDiffResponse diff = jobService.diffVersions(jobId, tenantId, 1, 2);
            assertThat(diff.identical()).isFalse();
            assertThat(diff.differences())
                    .extracting(JobDefinitionVersionDiffResponse.FieldDiff::field)
                    .containsExactlyInAnyOrder("timeoutSeconds", "defaultParams");

            // 6. 停用作业（纯启停不递增版本），再追加式回滚至 v1 -> 生成 v3 且保持 enabled=false
            jobService.toggle(jobId, tenantId, false);
            assertThat(jobService.detail(jobId, tenantId).version()).isEqualTo(2);
            assertThat(jobService.detail(jobId, tenantId).enabled()).isFalse();

            JobDefinitionRollbackRequest rollbackReq = new JobDefinitionRollbackRequest();
            rollbackReq.setTenantId(tenantId);
            rollbackReq.setExpectedVersion(2);
            rollbackReq.setReason("回滚到稳定基线 v1");
            JobDefinitionVersionDetailResponse rolledBack = jobService.rollbackToVersion(jobId, 1, rollbackReq);

            assertThat(rolledBack.version()).isEqualTo(3);
            assertThat(rolledBack.changeType()).isEqualTo("ROLLBACK");
            assertThat(rolledBack.sourceVersion()).isEqualTo(1);
            assertThat(rolledBack.timeoutSeconds()).isEqualTo(600);
            assertThat(jobService.detail(jobId, tenantId).enabled()).isFalse();
            assertThat(jobService.listVersions(jobId, tenantId))
                    .extracting(JobDefinitionVersionSummaryResponse::version)
                    .containsExactly(3, 2, 1);
        } finally {
            SecurityContextHolder.clearContext();
            jdbcTemplate.update("DELETE FROM batch.workflow_edge WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.workflow_node WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.workflow_definition WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.job_monitoring_policy WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.job_definition_version WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.job_definition WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.business_calendar WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM batch.tenant WHERE tenant_id = ?", tenantId);
        }
    }
}
