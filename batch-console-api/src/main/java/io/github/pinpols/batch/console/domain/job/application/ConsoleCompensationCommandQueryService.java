package io.github.pinpols.batch.console.domain.job.application;

import java.util.Map;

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
        boolean succeeded = isSuccessStatus(view.getCommandStatus());
        Long newJobInstanceId = succeeded ? resolveNewJobInstanceId(view, summary) : null;
        String newInstanceNo = succeeded ? resolveNewInstanceNo(view, summary) : null;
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
