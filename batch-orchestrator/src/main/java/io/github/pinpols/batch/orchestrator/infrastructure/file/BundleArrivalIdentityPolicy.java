package io.github.pinpols.batch.orchestrator.infrastructure.file;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;

import io.github.pinpols.batch.common.enums.TriggerRequestStatus;
import io.github.pinpols.batch.common.security.CryptoAlgorithms;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.common.utils.PostgresqlJsonbTexts;

/**
 * 束文件到达的纯函数身份解析、冲突校验与投递请求标识策略（无 I/O、无事务）。
 *
 * <p>保留既有 {@code tenantId + workflowDefinitionId + fileGroupCode + bizDate} 目标投递身份契约与
 * {@code trigger_request} 状态映射语义，供 {@link BundleArrivalLauncher} 在事务与围栏边界内调用。
 */
final class BundleArrivalIdentityPolicy {

    /**
     * 可读 requestId 的长度上限，对应 trigger_request.request_id VARCHAR(128)
     * （V5__create_runtime_tables.sql）；超长时改用哈希形式。
     */
    static final int READABLE_REQUEST_ID_MAX_LENGTH = 128;

    private static final String META_BUNDLE_WORKFLOW_CODE = "bundleWorkflowCode";
    private static final String META_BUNDLE_TEMPLATE_CODE = "bundleTemplateCode";
    private static final String META_BUNDLE_TARGET_REF = "bundleTargetRef";
    private static final String META_BUNDLE_EXPORT_TEMPLATES = "bundleExportTemplates";

    private BundleArrivalIdentityPolicy() {}

    record BundleLaunchCandidate(
            String bundleWorkflowCode,
            LocalDate bizDate,
            List<Map<String, Object>> bundleFiles,
            boolean bindingWithoutWorkflowCode,
            boolean workflowCodedMemberWithoutBinding) {}

    static BundleLaunchCandidate collectCandidate(
            String tenantId, String fileGroupCode, List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles) {
        String bundleWorkflowCode = null;
        LocalDate bizDate = null;
        List<Map<String, Object>> bundleFiles = new ArrayList<>();
        boolean bindingWithoutWorkflowCode = false;
        boolean workflowCodedMemberWithoutBinding = false;
        for (FileGovernanceArrivalViews.ArrivalCandidateView file : groupFiles) {
            Map<String, Object> meta = parseMetadata(file.metadataJson());
            String workflowCode = text(meta.get(META_BUNDLE_WORKFLOW_CODE));
            String templateCode = text(meta.get(META_BUNDLE_TEMPLATE_CODE));
            String targetRef = text(meta.get(META_BUNDLE_TARGET_REF));
            List<String> exportTemplates = textList(meta.get(META_BUNDLE_EXPORT_TEMPLATES));
            bundleWorkflowCode = mergeWorkflowCode(tenantId, fileGroupCode, bundleWorkflowCode, workflowCode);
            bizDate = mergeBizDate(tenantId, fileGroupCode, bizDate, toLocalDate(file.bizDate()));
            boolean workflowIsMissingForExportTargets = workflowCode == null
                    && (!EmptyValues.isEmpty(exportTemplates) || templateCode != null || targetRef != null);
            if (workflowIsMissingForExportTargets) {
                bindingWithoutWorkflowCode = true;
            }
            boolean emittedBinding =
                    appendBundleBindings(bundleFiles, file.fileId(), templateCode, targetRef, exportTemplates);
            if (workflowCode != null && !emittedBinding) {
                workflowCodedMemberWithoutBinding = true;
            }
        }
        return new BundleLaunchCandidate(
                bundleWorkflowCode,
                bizDate,
                bundleFiles,
                bindingWithoutWorkflowCode,
                workflowCodedMemberWithoutBinding);
    }

    static void validateCandidate(String tenantId, String fileGroupCode, BundleLaunchCandidate candidate) {
        if (candidate.bindingWithoutWorkflowCode()) {
            throw new IllegalStateException("bundle arrival group has binding without bundleWorkflowCode: tenantId="
                    + tenantId
                    + ", fileGroupCode="
                    + fileGroupCode);
        }
        if (candidate.workflowCodedMemberWithoutBinding()) {
            throw new IllegalStateException("bundle arrival group has bundle member without usable binding: tenantId="
                    + tenantId
                    + ", fileGroupCode="
                    + fileGroupCode
                    + ", workflowCode="
                    + candidate.bundleWorkflowCode());
        }
        if (candidate.bizDate() == null) {
            throw new IllegalStateException(
                    "bundle arrival group missing bizDate: tenantId=" + tenantId + ", fileGroupCode=" + fileGroupCode);
        }
        if (EmptyValues.isEmpty(candidate.bundleFiles())) {
            throw new IllegalStateException(
                    "bundle arrival group has bundleWorkflowCode but no usable bundle binding: tenantId="
                            + tenantId
                            + ", fileGroupCode="
                            + fileGroupCode
                            + ", workflowCode="
                            + candidate.bundleWorkflowCode());
        }
    }

    static String deliveryRequestId(
            String tenantId, Long workflowDefinitionId, String fileGroupCode, LocalDate bizDate) {
        String readable =
                "bundle-arrival-" + tenantId + "-" + workflowDefinitionId + "-" + fileGroupCode + "-" + bizDate;
        if (readable.length() <= READABLE_REQUEST_ID_MAX_LENGTH) {
            return readable;
        }
        List<String> identityComponents =
                List.of(tenantId, workflowDefinitionId.toString(), fileGroupCode, bizDate.toString());
        String identity = JsonUtils.toJson(identityComponents);
        try {
            MessageDigest sha256Digest = MessageDigest.getInstance(CryptoAlgorithms.SHA_256);
            byte[] identityBytes = identity.getBytes(StandardCharsets.UTF_8);
            byte[] digest = sha256Digest.digest(identityBytes);
            String digestHex = HexFormat.of().formatHex(digest);
            return "bundle-arrival-sha256-" + digestHex;
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    static BundleArrivalLauncher.LaunchOutcome mapPersistedTriggerStatus(String requestStatusCode) {
        TriggerRequestStatus status = TriggerRequestStatus.fromCodeOrNull(requestStatusCode);
        if (status == TriggerRequestStatus.WAITING) {
            return BundleArrivalLauncher.LaunchOutcome.WAITING;
        }
        if (status == TriggerRequestStatus.LAUNCHED) {
            return BundleArrivalLauncher.LaunchOutcome.LAUNCHED;
        }
        boolean requestWasNotAcceptedForLaunch = status == TriggerRequestStatus.REJECTED
                || status == TriggerRequestStatus.GIVE_UP
                || status == TriggerRequestStatus.DUPLICATE;
        if (requestWasNotAcceptedForLaunch) {
            return BundleArrivalLauncher.LaunchOutcome.REJECTED;
        }
        return null;
    }

    static boolean isTerminalBatchDayStatus(String status) {
        return "SETTLED".equals(status)
                || "FAILED".equals(status)
                || "SKIPPED".equals(status)
                || "MANUAL_RELEASED".equals(status);
    }

    private static String mergeWorkflowCode(
            String tenantId, String fileGroupCode, String existingWorkflowCode, String workflowCode) {
        if (workflowCode == null) {
            return existingWorkflowCode;
        }
        if (existingWorkflowCode == null) {
            return workflowCode;
        }
        if (!existingWorkflowCode.equals(workflowCode)) {
            throw new IllegalStateException("bundle arrival group mixes bundleWorkflowCode: tenantId="
                    + tenantId
                    + ", fileGroupCode="
                    + fileGroupCode);
        }
        return existingWorkflowCode;
    }

    private static LocalDate mergeBizDate(
            String tenantId, String fileGroupCode, LocalDate existingBizDate, LocalDate fileBizDate) {
        if (fileBizDate == null) {
            return existingBizDate;
        }
        if (existingBizDate == null) {
            return fileBizDate;
        }
        if (!existingBizDate.equals(fileBizDate)) {
            throw new IllegalStateException(
                    "bundle arrival group mixes bizDate: tenantId=" + tenantId + ", fileGroupCode=" + fileGroupCode);
        }
        return existingBizDate;
    }

    private static boolean appendBundleBindings(
            List<Map<String, Object>> bundleFiles,
            Long fileId,
            String templateCode,
            String targetRef,
            List<String> exportTemplates) {
        if (EmptyValues.isNotEmpty(exportTemplates)) {
            for (String tpl : exportTemplates) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("templateCode", tpl);
                bundleFiles.add(entry);
            }
            return true;
        }
        boolean bundleBindingIsIncomplete = fileId == null || (templateCode == null && targetRef == null);
        if (bundleBindingIsIncomplete) {
            return false;
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("sourceFileId", fileId);
        if (templateCode != null) {
            entry.put("templateCode", templateCode);
        }
        if (targetRef != null) {
            entry.put("targetRef", targetRef);
        }
        bundleFiles.add(entry);
        return true;
    }

    private static Map<String, Object> parseMetadata(Object metadataJson) {
        // metadata_json 来自 selectArrivalGroupFiles 的 jsonb 列：PG 驱动可能返回 PGobject 而非 String。
        String json = metadataJson instanceof String text ? text : PostgresqlJsonbTexts.tryExtract(metadataJson);
        if (EmptyValues.isBlank(json)) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = JsonUtils.fromJson(json, new TypeReference<Map<String, Object>>() {});
            return parsed == null ? Map.of() : parsed;
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String rawText = String.valueOf(value);
        String trimmedText = rawText.trim();
        return EmptyValues.isEmpty(trimmedText) ? null : trimmedText;
    }

    /** 把 metadata 里的字符串列表字段（如 bundleExportTemplates）归一成非空 trim 后的列表；非 List 或空返回空表。 */
    private static List<String> textList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            String s = text(item);
            if (s != null) {
                result.add(s);
            }
        }
        return result;
    }

    private static LocalDate toLocalDate(Object value) {
        if (value instanceof LocalDate d) {
            return d;
        }
        if (value instanceof Date sqlDate) {
            return sqlDate.toLocalDate();
        }
        if (value == null) {
            return null;
        }
        try {
            String dateText = String.valueOf(value);
            String trimmedDateText = dateText.trim();
            return LocalDate.parse(trimmedDateText);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
