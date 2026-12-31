package io.github.pinpols.batch.console.domain.job.application;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.domain.job.application.contract.response.ConsoleCompensationCommandStatusResponse;
import io.github.pinpols.batch.console.domain.job.mapper.CompensationCommandReadMapper;
import io.github.pinpols.batch.console.domain.job.view.CompensationCommandStatusView;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;

/**
 * 补偿/重跑命令状态只读查询服务。
 *
 * <p>按租户作用域读取 {@code batch.compensation_command}，为前端重跑回执提供命令状态与新生成的 {@code newJobInstanceId}。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConsoleCompensationCommandQueryService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    /** 必然生成新作业实例的补偿类型（缺省 summary 时的兜底依据）。 */
    private static final Set<String> NEW_INSTANCE_COMPENSATION_TYPES = Set.of("JOB", "BATCH", "WORKFLOW_NODE");

    /** 执行结果明确创建了新作业实例的动作类型。 */
    private static final Set<String> NEW_INSTANCE_ACTIONS =
            Set.of("JOB_RERUN", "BATCH_RERUN", "DLQ_VERIFIED_UNKNOWN_OUTCOME_NEW_WORKFLOW");

    /** 原地重试/重投动作，复用原实例且不会创建新的作业实例。 */
    private static final Set<String> IN_PLACE_ACTIONS =
            Set.of("STEP_RERUN", "PARTITION_RETRY", "FILE_REPROCESS", "DLQ_REPLAY");

    private final CompensationCommandReadMapper compensationCommandReadMapper;
    private final ObjectMapper objectMapper;
    private final TenantIdResolver tenantGuard;

    public ConsoleCompensationCommandStatusResponse getByCommandNo(String tenantId, String commandNo) {
        String resolvedTenantId = tenantGuard.resolveTenant(tenantId);
        CompensationCommandStatusView view =
                compensationCommandReadMapper.selectByTenantAndCommandNo(resolvedTenantId, commandNo);
        if (view == null) {
            throw BizException.of(ResultCode.NOT_FOUND, ResultCode.NOT_FOUND.detailKey(), commandNo);
        }
        Map<String, Object> summary = parseSummary(view.getResultSummary(), commandNo);
        boolean producesNewInstance =
                isSuccessStatus(view.getCommandStatus()) && createsNewJobInstance(view.getCompensationType(), summary);
        Long newJobInstanceId = producesNewInstance ? resolveNewJobInstanceId(view, summary) : null;
        String newInstanceNo = producesNewInstance ? resolveNewInstanceNo(view, summary) : null;
        String traceId = EmptyValues.hasText(extractString(summary, "newTraceId"))
                ? extractString(summary, "newTraceId")
                : view.getTraceId();
        return new ConsoleCompensationCommandStatusResponse(
                view.getCommandNo(),
                view.getTenantId(),
                view.getCompensationType(),
                view.getCommandStatus(),
                view.getJobCode(),
                view.getBizDate(),
                newJobInstanceId,
                newInstanceNo,
                traceId,
                view.getErrorCode(),
                view.getErrorMessage(),
                view.getCreatedAt(),
                view.getFinishedAt());
    }

    private Map<String, Object> parseSummary(String raw, String commandNo) {
        if (EmptyValues.isBlank(raw)) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(raw, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (JsonProcessingException e) {
            log.warn(
                    "Failed to parse compensation_command result_summary (commandNo={}): {}",
                    LogSanitizer.value(commandNo),
                    SwallowedExceptionLogger.summary(e));
            return Map.of();
        }
    }

    private static boolean isSuccessStatus(String status) {
        if (EmptyValues.isBlank(status)) {
            return false;
        }
        String normalized = status.trim();
        return "SUCCESS".equalsIgnoreCase(normalized) || "SUCCEEDED".equalsIgnoreCase(normalized);
    }

    /**
     * 按实际执行动作与补偿类型判定是否创建了新作业实例，避免 STEP/PARTITION 等原地补偿把原关联实例误报为新实例。
     */
    private static boolean createsNewJobInstance(String compensationType, Map<String, Object> summary) {
        String action = extractString(summary, "action");
        if (action != null) {
            String normalizedAction = action.trim().toUpperCase(Locale.ROOT);
            if (IN_PLACE_ACTIONS.contains(normalizedAction)) {
                return false;
            }
            if (NEW_INSTANCE_ACTIONS.contains(normalizedAction)) {
                return true;
            }
        }
        if (EmptyValues.isBlank(compensationType)) {
            return false;
        }
        return NEW_INSTANCE_COMPENSATION_TYPES.contains(compensationType.trim().toUpperCase(Locale.ROOT));
    }

    private static Long resolveNewJobInstanceId(CompensationCommandStatusView view, Map<String, Object> summary) {
        Object targetId = summary.get("targetJobInstanceId");
        if (targetId instanceof Number number) {
            return number.longValue();
        }
        if (targetId instanceof String text && EmptyValues.hasText(text)) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                // 无法解析为整数时回退至 relatedJobInstanceId
            }
        }
        return view.getRelatedJobInstanceId();
    }

    private static String resolveNewInstanceNo(CompensationCommandStatusView view, Map<String, Object> summary) {
        String fromSummary = extractString(summary, "newInstanceNo");
        if (EmptyValues.hasText(fromSummary)) {
            return fromSummary;
        }
        return EmptyValues.hasText(view.getRelatedInstanceNo()) ? view.getRelatedInstanceNo() : null;
    }

    private static String extractString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof String text && EmptyValues.hasText(text) ? text : null;
    }
}
