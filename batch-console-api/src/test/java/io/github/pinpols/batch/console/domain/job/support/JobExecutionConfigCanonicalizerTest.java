package io.github.pinpols.batch.console.domain.job.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDiffResponse.FieldDiff;
import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionEntity;
import io.github.pinpols.batch.console.domain.job.param.JobDefinitionMaintenanceUpdateParam;
import io.github.pinpols.batch.console.domain.job.support.JobExecutionConfigCanonicalizer.CanonicalizedConfig;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;

@DisplayName("作业执行核心配置规范化比较与脱敏 Diff")
class JobExecutionConfigCanonicalizerTest {

    private final JobExecutionConfigCanonicalizer canonicalizer = new JobExecutionConfigCanonicalizer();

    @Test
    @DisplayName("JSON 键顺序、空白及空对象差异归一化后产生相同哈希，非执行字段变化不影响哈希")
    void shouldProduceIdenticalHashForEquivalentJsonAndMetadataOnlyChanges() {
        JobDefinitionEntity first = baseJob();
        first.setJobName("原始名称");
        first.setDescription("原始描述");
        first.setEnabled(true);
        first.setDefaultParams("{ \"b\": 2, \"a\": 1 }");
        first.setParamSchema("{}");

        JobDefinitionEntity second = baseJob();
        second.setJobName("修改后的名称");
        second.setDescription("修改后的描述");
        second.setEnabled(false);
        second.setDefaultParams("{\"a\":1,\"b\":2}");
        second.setParamSchema("   ");

        CanonicalizedConfig firstCanonical =
                canonicalizer.fromEntity(first, List.of(new JobDependencyRuleRequest("UP_JOB", "SAME_DAY")));
        CanonicalizedConfig secondCanonical =
                canonicalizer.fromEntity(second, List.of(new JobDependencyRuleRequest(" UP_JOB ", "SAME_DAY")));

        assertThat(firstCanonical.configHash()).isEqualTo(secondCanonical.configHash());
        assertThat(canonicalizer.diff(firstCanonical.snapshot(), secondCanonical.snapshot()))
                .isEmpty();
    }

    @Test
    @DisplayName("执行核心字段变更触发新哈希，字段级 Diff 精确列出变化并脱敏敏感参数")
    void shouldDetectCoreExecutionChangesAndMaskSensitiveParamsInDiff() {
        JobDefinitionEntity v1 = baseJob();
        v1.setTimeoutSeconds(600);
        v1.setDefaultParams("{\"apiKey\":\"secret-old\",\"batchSize\":100}");

        JobDefinitionEntity v2 = baseJob();
        v2.setTimeoutSeconds(1200);
        v2.setDefaultParams("{\"apiKey\":\"secret-new\",\"batchSize\":200}");

        CanonicalizedConfig c1 = canonicalizer.fromEntity(v1, List.of());
        CanonicalizedConfig c2 = canonicalizer.fromEntity(v2, List.of());

        assertThat(c1.configHash()).isNotEqualTo(c2.configHash());
        List<FieldDiff> diffs = canonicalizer.diff(c1.snapshot(), c2.snapshot());
        assertThat(diffs).extracting(FieldDiff::field).containsExactlyInAnyOrder("timeoutSeconds", "defaultParams");
        FieldDiff paramsDiff = diffs.stream()
                .filter(d -> "defaultParams".equals(d.field()))
                .findFirst()
                .orElseThrow();
        assertThat(String.valueOf(paramsDiff.fromValue())).doesNotContain("secret-old");
        assertThat(String.valueOf(paramsDiff.toValue())).doesNotContain("secret-new");
    }

    @Test
    @DisplayName("配置导入或维护更新未传 bizType 与 dagEnabled 时沿用现有值，不产生错误快照或伪版本递增")
    void shouldPreserveExistingBizTypeAndDagEnabledWhenMaintenanceOmitsThem() {
        JobDefinitionView existing = new JobDefinitionView();
        existing.setTenantId("tenant-a");
        existing.setJobCode("BANK_SETTLE");
        existing.setJobType("GENERAL");
        existing.setBizType("BANK");
        existing.setQueueCode("default_queue");
        existing.setWorkerGroup("GENERAL");
        existing.setWindowCode("always_open");
        existing.setDagEnabled(true);
        existing.setRetryPolicy("FIXED");
        existing.setRetryMaxCount(2);
        existing.setTimeoutSeconds(600);
        existing.setShardStrategy("NONE");
        existing.setExecutionMode("FULL");
        existing.setExecutionHandler("com.example.BankSettleHandler");
        existing.setPriority(5);

        JobDefinitionMaintenanceUpdateParam param = new JobDefinitionMaintenanceUpdateParam();
        param.setQueueCode("default_queue");
        param.setWorkerGroup("GENERAL");
        param.setWindowCode("always_open");
        param.setRetryPolicy("FIXED");
        param.setRetryMaxCount(2);
        param.setTimeoutSeconds(600);
        param.setShardStrategy("NONE");
        param.setExecutionMode("FULL");
        param.setExecutionHandler("com.example.BankSettleHandler");
        param.setPriority(5);
        param.setDescription("仅修改描述");

        CanonicalizedConfig before = canonicalizer.fromEntity(existing, List.of());
        CanonicalizedConfig after = canonicalizer.fromMaintenance(existing, param, List.of());

        assertThat(after.snapshot().bizType()).isEqualTo("BANK");
        assertThat(after.snapshot().dagEnabled()).isTrue();
        assertThat(after.configHash()).isEqualTo(before.configHash());
    }

    private static JobDefinitionEntity baseJob() {
        JobDefinitionEntity entity = new JobDefinitionEntity();
        entity.setTenantId("tenant-a");
        entity.setJobCode("DAILY_SETTLE");
        entity.setJobType("GENERAL");
        entity.setBizType("SETTLEMENT");
        entity.setQueueCode("default_queue");
        entity.setWorkerGroup("GENERAL");
        entity.setWindowCode("always_open");
        entity.setDagEnabled(false);
        entity.setRetryPolicy("FIXED");
        entity.setRetryMaxCount(2);
        entity.setTimeoutSeconds(600);
        entity.setShardStrategy("NONE");
        entity.setExecutionMode("FULL");
        entity.setExecutionHandler("com.example.DailySettleHandler");
        entity.setPriority(5);
        return entity;
    }
}
