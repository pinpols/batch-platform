package io.github.pinpols.batch.console.domain.job.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.Nullables;
import io.github.pinpols.batch.common.utils.SecretMasking;
import io.github.pinpols.batch.console.domain.job.application.contract.request.JobDependencyRuleRequest;
import io.github.pinpols.batch.console.domain.job.application.contract.response.JobDefinitionVersionDiffResponse.FieldDiff;
import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionEntity;
import io.github.pinpols.batch.console.domain.job.param.JobDefinitionMaintenanceUpdateParam;
import io.github.pinpols.batch.console.domain.job.view.JobDefinitionView;

/**
 * 作业执行核心配置的规范化、哈希计算与字段级对比器。
 *
 * <p>仅纳入影响实际执行的配置字段；排除 jobName、description、enabled 及监控策略等非执行属性，
 * 避免纯启停、改文案、调整阈值或等价 JSON 键序差异产生冗余新版本。
 */
@Component
public class JobExecutionConfigCanonicalizer {

    private static final String NONE = "NONE";

    private final ObjectMapper canonicalMapper;

    public JobExecutionConfigCanonicalizer() {
        this.canonicalMapper = JsonMapper.builder()
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
                .build();
    }

    public record JobExecutionConfigSnapshot(
            String jobType,
            String bizType,
            String queueCode,
            String workerGroup,
            String windowCode,
            Boolean dagEnabled,
            String retryPolicy,
            Integer retryMaxCount,
            Integer timeoutSeconds,
            String shardStrategy,
            String executionMode,
            String watermarkField,
            String executionHandler,
            String paramSchema,
            String defaultParams,
            Integer priority,
            List<JobDependencyRuleRequest> dependencyRules) {}

    public record CanonicalizedConfig(JobExecutionConfigSnapshot snapshot, String canonicalJson, String configHash) {}

    public CanonicalizedConfig fromEntity(JobDefinitionEntity entity, List<JobDependencyRuleRequest> dependencyRules) {
        String retryPolicy = Nullables.coalesce(trimOrNull(entity.getRetryPolicy()), NONE);
        String shardStrategy = Nullables.coalesce(trimOrNull(entity.getShardStrategy()), NONE);
        String executionMode = Nullables.coalesce(trimOrNull(entity.getExecutionMode()), "FULL");
        JobExecutionConfigSnapshot snapshot = new JobExecutionConfigSnapshot(
                trimOrNull(entity.getJobType()),
                trimOrNull(entity.getBizType()),
                trimOrNull(entity.getQueueCode()),
                trimOrNull(entity.getWorkerGroup()),
                trimOrNull(entity.getWindowCode()),
                Boolean.TRUE.equals(entity.getDagEnabled()),
                retryPolicy,
                Nullables.coalesce(entity.getRetryMaxCount(), 0),
                Nullables.coalesce(entity.getTimeoutSeconds(), 0),
                shardStrategy,
                executionMode,
                trimOrNull(entity.getWatermarkField()),
                trimOrNull(entity.getExecutionHandler()),
                canonicalizeJsonOrNull(entity.getParamSchema()),
                canonicalizeJsonOrNull(entity.getDefaultParams()),
                Nullables.coalesce(entity.getPriority(), 5),
                normalizeRules(dependencyRules));
        return canonicalize(snapshot);
    }

    public CanonicalizedConfig fromMaintenance(
            JobDefinitionView existing,
            JobDefinitionMaintenanceUpdateParam param,
            List<JobDependencyRuleRequest> dependencyRules) {
        String effectiveDefaultParams =
                param.isDefaultParamsSpecified() ? param.getDefaultParams() : existing.getDefaultParams();
        String rawBizType = Nullables.coalesce(param.getBizType(), existing.getBizType());
        Boolean rawDagEnabled = Nullables.coalesce(param.getDagEnabled(), existing.getDagEnabled());
        String retryPolicy = Nullables.coalesce(trimOrNull(param.getRetryPolicy()), NONE);
        String shardStrategy = Nullables.coalesce(trimOrNull(param.getShardStrategy()), NONE);
        String executionMode = Nullables.coalesce(trimOrNull(param.getExecutionMode()), "FULL");
        JobExecutionConfigSnapshot snapshot = new JobExecutionConfigSnapshot(
                trimOrNull(existing.getJobType()),
                trimOrNull(rawBizType),
                trimOrNull(param.getQueueCode()),
                trimOrNull(param.getWorkerGroup()),
                trimOrNull(param.getWindowCode()),
                Boolean.TRUE.equals(rawDagEnabled),
                retryPolicy,
                Nullables.coalesce(param.getRetryMaxCount(), 0),
                Nullables.coalesce(param.getTimeoutSeconds(), 0),
                shardStrategy,
                executionMode,
                trimOrNull(param.getWatermarkField()),
                trimOrNull(param.getExecutionHandler()),
                canonicalizeJsonOrNull(param.getParamSchema()),
                canonicalizeJsonOrNull(effectiveDefaultParams),
                Nullables.coalesce(param.getPriority(), 5),
                normalizeRules(dependencyRules));
        return canonicalize(snapshot);
    }

    public CanonicalizedConfig fromSnapshot(JobExecutionConfigSnapshot raw) {
        String retryPolicy = Nullables.coalesce(trimOrNull(raw.retryPolicy()), NONE);
        String shardStrategy = Nullables.coalesce(trimOrNull(raw.shardStrategy()), NONE);
        String executionMode = Nullables.coalesce(trimOrNull(raw.executionMode()), "FULL");
        JobExecutionConfigSnapshot normalized = new JobExecutionConfigSnapshot(
                trimOrNull(raw.jobType()),
                trimOrNull(raw.bizType()),
                trimOrNull(raw.queueCode()),
                trimOrNull(raw.workerGroup()),
                trimOrNull(raw.windowCode()),
                Boolean.TRUE.equals(raw.dagEnabled()),
                retryPolicy,
                Nullables.coalesce(raw.retryMaxCount(), 0),
                Nullables.coalesce(raw.timeoutSeconds(), 0),
                shardStrategy,
                executionMode,
                trimOrNull(raw.watermarkField()),
                trimOrNull(raw.executionHandler()),
                canonicalizeJsonOrNull(raw.paramSchema()),
                canonicalizeJsonOrNull(raw.defaultParams()),
                Nullables.coalesce(raw.priority(), 5),
                normalizeRules(raw.dependencyRules()));
        return canonicalize(normalized);
    }

    public JobExecutionConfigSnapshot parseSnapshot(String snapshotJson) {
        try {
            JsonNode root = canonicalMapper.readTree(snapshotJson);
            String paramSchema = extractJsonField(root.get("paramSchema"));
            String defaultParams = extractJsonField(root.get("defaultParams"));
            List<JobDependencyRuleRequest> rules = new ArrayList<>();
            JsonNode rulesNode = root.get("dependencyRules");
            if (rulesNode != null && rulesNode.isArray()) {
                for (JsonNode item : rulesNode) {
                    String upstream = item.path("upstreamJobCode").asText(null);
                    String alignment = item.path("bizDateAlignment").asText("SAME_DAY");
                    if (EmptyValues.hasText(upstream)) {
                        rules.add(new JobDependencyRuleRequest(upstream.trim(), alignment));
                    }
                }
            }
            String retryPolicy = Nullables.coalesce(textOrNull(root, "retryPolicy"), NONE);
            String shardStrategy = Nullables.coalesce(textOrNull(root, "shardStrategy"), NONE);
            String executionMode = Nullables.coalesce(textOrNull(root, "executionMode"), "FULL");
            JobExecutionConfigSnapshot snapshot = new JobExecutionConfigSnapshot(
                    textOrNull(root, "jobType"),
                    textOrNull(root, "bizType"),
                    textOrNull(root, "queueCode"),
                    textOrNull(root, "workerGroup"),
                    textOrNull(root, "windowCode"),
                    root.path("dagEnabled").asBoolean(false),
                    retryPolicy,
                    root.path("retryMaxCount").asInt(0),
                    root.path("timeoutSeconds").asInt(0),
                    shardStrategy,
                    executionMode,
                    textOrNull(root, "watermarkField"),
                    textOrNull(root, "executionHandler"),
                    paramSchema,
                    defaultParams,
                    root.path("priority").asInt(5),
                    rules);
            return snapshot;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to process job execution config snapshot JSON", e);
        }
    }

    public List<FieldDiff> diff(JobExecutionConfigSnapshot from, JobExecutionConfigSnapshot to) {
        List<FieldDiff> diffs = new ArrayList<>();
        compare(diffs, "jobType", from.jobType(), to.jobType());
        compare(diffs, "bizType", from.bizType(), to.bizType());
        compare(diffs, "queueCode", from.queueCode(), to.queueCode());
        compare(diffs, "workerGroup", from.workerGroup(), to.workerGroup());
        compare(diffs, "windowCode", from.windowCode(), to.windowCode());
        compare(diffs, "dagEnabled", from.dagEnabled(), to.dagEnabled());
        compare(diffs, "retryPolicy", from.retryPolicy(), to.retryPolicy());
        compare(diffs, "retryMaxCount", from.retryMaxCount(), to.retryMaxCount());
        compare(diffs, "timeoutSeconds", from.timeoutSeconds(), to.timeoutSeconds());
        compare(diffs, "shardStrategy", from.shardStrategy(), to.shardStrategy());
        compare(diffs, "executionMode", from.executionMode(), to.executionMode());
        compare(diffs, "watermarkField", from.watermarkField(), to.watermarkField());
        compare(diffs, "executionHandler", from.executionHandler(), to.executionHandler());
        compare(diffs, "paramSchema", from.paramSchema(), to.paramSchema());
        compare(
                diffs,
                "defaultParams",
                SecretMasking.maskSensitiveJson(from.defaultParams()),
                SecretMasking.maskSensitiveJson(to.defaultParams()));
        compare(diffs, "priority", from.priority(), to.priority());
        compare(diffs, "dependencyRules", from.dependencyRules(), to.dependencyRules());
        return diffs;
    }

    public JobExecutionConfigSnapshot maskedForDisplay(JobExecutionConfigSnapshot snapshot) {
        String maskedDefaultParams = SecretMasking.maskSensitiveJson(snapshot.defaultParams());
        return new JobExecutionConfigSnapshot(
                snapshot.jobType(),
                snapshot.bizType(),
                snapshot.queueCode(),
                snapshot.workerGroup(),
                snapshot.windowCode(),
                snapshot.dagEnabled(),
                snapshot.retryPolicy(),
                snapshot.retryMaxCount(),
                snapshot.timeoutSeconds(),
                snapshot.shardStrategy(),
                snapshot.executionMode(),
                snapshot.watermarkField(),
                snapshot.executionHandler(),
                snapshot.paramSchema(),
                maskedDefaultParams,
                snapshot.priority(),
                snapshot.dependencyRules());
    }

    private CanonicalizedConfig canonicalize(JobExecutionConfigSnapshot snapshot) {
        try {
            String json = canonicalMapper.writeValueAsString(snapshot);
            String hash = sha256Hex(json);
            return new CanonicalizedConfig(snapshot, json, hash);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to process job execution config snapshot JSON", e);
        }
    }

    private String canonicalizeJsonOrNull(String rawJson) {
        if (!EmptyValues.hasText(rawJson)) {
            return null;
        }
        String trimmed = rawJson.trim();
        try {
            JsonNode tree = canonicalMapper.readTree(trimmed);
            if (tree == null || tree.isNull()) {
                return null;
            }
            Object normalizedObj = canonicalMapper.treeToValue(tree, Object.class);
            String canonical = canonicalMapper.writeValueAsString(normalizedObj);
            return "{}".equals(canonical) ? null : canonical;
        } catch (JsonProcessingException e) {
            return trimmed;
        }
    }

    private String extractJsonField(JsonNode node) throws JsonProcessingException {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return canonicalizeJsonOrNull(node.asText());
        }
        return canonicalizeJsonOrNull(canonicalMapper.writeValueAsString(node));
    }

    private static String textOrNull(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        return trimOrNull(node.asText());
    }

    private static List<JobDependencyRuleRequest> normalizeRules(List<JobDependencyRuleRequest> rules) {
        if (EmptyValues.isEmpty(rules)) {
            return List.of();
        }
        List<JobDependencyRuleRequest> normalized = new ArrayList<>();
        for (JobDependencyRuleRequest rule : rules) {
            if (rule == null || !EmptyValues.hasText(rule.upstreamJobCode())) {
                continue;
            }
            String alignment = EmptyValues.hasText(rule.bizDateAlignment())
                    ? rule.bizDateAlignment().trim()
                    : "SAME_DAY";
            normalized.add(new JobDependencyRuleRequest(rule.upstreamJobCode().trim(), alignment));
        }
        return List.copyOf(normalized);
    }

    private static String trimOrNull(String value) {
        return EmptyValues.hasText(value) ? value.trim() : null;
    }

    private static void compare(List<FieldDiff> diffs, String field, Object fromVal, Object toVal) {
        if (!Objects.equals(fromVal, toVal)) {
            diffs.add(new FieldDiff(field, fromVal, toVal));
        }
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
