package io.github.pinpols.batch.orchestrator.application.service.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;

@DisplayName("作业执行快照公共组件：配置冻结、历史快照兼容与身份版本一致性校验")
class JobExecutionSnapshotSupportTest {

    @Test
    @DisplayName("冻结作业定义条目时统一写入身份字段、执行定义及系统流水线元数据")
    void shouldFreezeJobDefinitionEntryWithIdentityAndSystemPipeline() {
        JobDefinitionView importJob = jobDefinition(501L, "tenant-a", "TA_IMPORT_JOB", "IMPORT", 3);

        Map<String, Object> entry = JobExecutionSnapshotSupport.freezeJobDefinitionEntry(importJob);

        assertThat(entry.get(JobExecutionSnapshotSupport.KEY_JOB_DEFINITION_ID)).isEqualTo(501L);
        assertThat(entry.get(JobExecutionSnapshotSupport.KEY_JOB_CODE)).isEqualTo("TA_IMPORT_JOB");
        assertThat(entry.get(JobExecutionSnapshotSupport.KEY_JOB_TYPE)).isEqualTo("IMPORT");
        assertThat(entry.get(JobExecutionSnapshotSupport.KEY_JOB_DEFINITION_VERSION))
                .isEqualTo(3);
        assertThat(entry.get(JobExecutionSnapshotSupport.KEY_EXECUTION_DEFINITION))
                .isSameAs(importJob);
        assertThat(entry.get(JobExecutionSnapshotSupport.KEY_SYSTEM_PIPELINE_CODE))
                .isNotNull();
        assertThat(entry.get(JobExecutionSnapshotSupport.KEY_SYSTEM_PIPELINE_VERSION))
                .isNotNull();
        assertThat(JobExecutionSnapshotSupport.isJobMetadataConsistent(importJob, entry))
                .isTrue();
    }

    @Test
    @DisplayName("作业元数据与执行定义版本或编码不一致时校验返回 false")
    void shouldDetectMetadataMismatch() {
        JobDefinitionView job = jobDefinition(501L, "tenant-a", "TA_GENERAL_JOB", "GENERAL", 2);
        Map<String, Object> metadata = new LinkedHashMap<>(JobExecutionSnapshotSupport.freezeJobDefinitionEntry(job));
        metadata.put(JobExecutionSnapshotSupport.KEY_JOB_DEFINITION_VERSION, 1);

        assertThat(JobExecutionSnapshotSupport.isJobMetadataConsistent(job, metadata))
                .isFalse();
    }

    @Test
    @DisplayName("按定义 ID、编码与版本精确查找冻结快照，版本不匹配时拒绝命中")
    void shouldFindFrozenJobOnlyWhenVersionMatches() {
        WorkflowRunEntity run = v2WorkflowRun(801L, "tenant-a", 901L, 501L, "STEP_EIGHT_JOB", 1);
        WorkflowRunExecutionSnapshot snapshot = JobExecutionSnapshotSupport.parseWorkflowRunSnapshot(run);

        JobDefinitionView matched = JobExecutionSnapshotSupport.findFrozenJob(snapshot, 501L, "STEP_EIGHT_JOB", 1);
        JobDefinitionView mismatched = JobExecutionSnapshotSupport.findFrozenJob(snapshot, 501L, "STEP_EIGHT_JOB", 2);
        JobDefinitionView unique = JobExecutionSnapshotSupport.findUniqueFrozenJob(snapshot, 501L, "STEP_EIGHT_JOB");

        assertThat(matched).isNotNull();
        assertThat(matched.version()).isEqualTo(1);
        assertThat(mismatched).isNull();
        assertThat(unique).isNotNull();
        assertThat(unique.id()).isEqualTo(501L);
        assertThat(JobExecutionSnapshotSupport.resolveFrozenJob(run, 501L, "STEP_EIGHT_JOB", 1)
                        .status())
                .isEqualTo(JobExecutionSnapshotSupport.FrozenJobMatchStatus.MATCHED);
        assertThat(JobExecutionSnapshotSupport.resolveFrozenJob(run, 501L, "STEP_EIGHT_JOB", 2)
                        .status())
                .isEqualTo(JobExecutionSnapshotSupport.FrozenJobMatchStatus.VERSION_MISMATCH);
        assertThat(JobExecutionSnapshotSupport.resolveFrozenJob(null, 501L, "STEP_EIGHT_JOB", 1)
                        .status())
                .isEqualTo(JobExecutionSnapshotSupport.FrozenJobMatchStatus.NO_FROZEN_SNAPSHOT);
    }

    @Test
    @DisplayName("按节点解析父工作流冻结定义时严格校验租户、工作流 ID 与节点作业编码")
    void shouldResolveNodeFrozenJobWithStrictIdentityChecks() {
        WorkflowRunEntity run = v2WorkflowRun(801L, "tenant-a", 901L, 501L, "STEP_EIGHT_JOB", 1);
        WorkflowRunExecutionSnapshot snapshot = JobExecutionSnapshotSupport.parseWorkflowRunSnapshot(run);

        JobDefinitionView resolved =
                JobExecutionSnapshotSupport.resolveNodeFrozenJob(run, snapshot, "STEP_8", "tenant-a", "STEP_EIGHT_JOB");
        JobDefinitionView wrongTenant =
                JobExecutionSnapshotSupport.resolveNodeFrozenJob(run, snapshot, "STEP_8", "tenant-b", "STEP_EIGHT_JOB");
        JobDefinitionView wrongJob =
                JobExecutionSnapshotSupport.resolveNodeFrozenJob(run, snapshot, "STEP_8", "tenant-a", "OTHER_JOB");

        assertThat(resolved).isNotNull();
        assertThat(resolved.version()).isEqualTo(1);
        assertThat(wrongTenant).isNull();
        assertThat(wrongJob).isNull();
    }

    @Test
    @DisplayName("历史空快照与非 v2 快照保持兼容，不触发空指针或误判为 v2")
    void shouldPreserveCompatibilityForBlankOrLegacySnapshot() {
        WorkflowRunEntity emptyRun = new WorkflowRunEntity();
        emptyRun.setId(802L);
        emptyRun.setTenantId("tenant-a");
        emptyRun.setExecutionSnapshot(null);

        WorkflowRunExecutionSnapshot parsed = JobExecutionSnapshotSupport.parseWorkflowRunSnapshot(emptyRun);

        assertThat(parsed).isNull();
        assertThat(JobExecutionSnapshotSupport.hasFrozenJobDefinitions(parsed)).isFalse();
        assertThat(JobExecutionSnapshotSupport.isSchemaV2OrHigher(parsed)).isFalse();
        assertThat(JobExecutionSnapshotSupport.findFrozenJob(parsed, 501L, "STEP_EIGHT_JOB", 1))
                .isNull();
    }

    private static JobDefinitionView jobDefinition(
            Long id, String tenantId, String jobCode, String jobType, Integer version) {
        return JobDefinitionView.builder()
                .id(id)
                .tenantId(tenantId)
                .jobCode(jobCode)
                .jobName("name-" + jobCode)
                .jobType(jobType)
                .bizType("SETTLEMENT")
                .triggerMode("MANUAL")
                .calendarCode("default_calendar")
                .queueCode("default-queue")
                .workerGroup("WORKER")
                .priority(5)
                .dagEnabled(false)
                .timeoutSeconds(60)
                .retryMaxCount(0)
                .retryPolicy("NONE")
                .executionMode("FULL")
                .enabled(true)
                .version(version)
                .build();
    }

    private static WorkflowRunEntity v2WorkflowRun(
            Long runId,
            String tenantId,
            Long workflowDefinitionId,
            Long jobDefinitionId,
            String jobCode,
            Integer jobVersion) {
        WorkflowRunEntity run = new WorkflowRunEntity();
        run.setId(runId);
        run.setTenantId(tenantId);
        run.setWorkflowDefinitionId(workflowDefinitionId);
        run.setWorkflowVersionSnapshot(1);
        run.setExecutionSnapshot("""
                {
                  "schemaVersion": 2,
                  "workflowDefinitionId": %d,
                  "workflowVersion": 1,
                  "workflowCalendarCode": "default_calendar",
                  "nodes": [
                    {"tenantId":"%s","workflowDefinitionId":%d,"nodeCode":"START","nodeType":"START","enabled":true},
                    {"tenantId":"%s","workflowDefinitionId":%d,"nodeCode":"STEP_8","nodeType":"JOB","relatedJobCode":"%s","enabled":true},
                    {"tenantId":"%s","workflowDefinitionId":%d,"nodeCode":"END","nodeType":"END","enabled":true}
                  ],
                  "edges": [
                    {"tenantId":"%s","workflowDefinitionId":%d,"fromNodeCode":"START","toNodeCode":"STEP_8","edgeType":"SUCCESS","enabled":true},
                    {"tenantId":"%s","workflowDefinitionId":%d,"fromNodeCode":"STEP_8","toNodeCode":"END","edgeType":"SUCCESS","enabled":true}
                  ],
                  "jobDefinitions": {
                    "STEP_8": {
                      "jobDefinitionId": %d,
                      "jobCode": "%s",
                      "jobType": "GENERAL",
                      "jobDefinitionVersion": %d,
                      "executionDefinition": {
                        "id": %d,
                        "tenantId": "%s",
                        "jobCode": "%s",
                        "jobType": "GENERAL",
                        "version": %d,
                        "windowCode": "night_frozen_window",
                        "enabled": true
                      }
                    }
                  }
                }
                """.formatted(
                        workflowDefinitionId,
                        tenantId,
                        workflowDefinitionId,
                        tenantId,
                        workflowDefinitionId,
                        jobCode,
                        tenantId,
                        workflowDefinitionId,
                        tenantId,
                        workflowDefinitionId,
                        tenantId,
                        workflowDefinitionId,
                        jobDefinitionId,
                        jobCode,
                        jobVersion,
                        jobDefinitionId,
                        tenantId,
                        jobCode,
                        jobVersion));
        return run;
    }
}
