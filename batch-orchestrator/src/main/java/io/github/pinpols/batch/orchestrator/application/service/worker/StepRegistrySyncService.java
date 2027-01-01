package io.github.pinpols.batch.orchestrator.application.service.worker;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.StepRegistryEntryDto;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotDigest;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotRequest;
import io.github.pinpols.batch.common.dto.StepRegistrySyncReceiptDto;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.mapper.OrchestratorStepRegistryMapper;

/**
 * 控制面 Step 目录快照同步与对账服务。
 *
 * <p>单事务内按模块加事务级 advisory lock 原子替换 {@code batch.step_registry}，并返回确定性 SHA-256 摘要回执，供 Worker
 * 在网络超时等未确认结果场景下先对账再决定是否重试。
 */
@Service
@RequiredArgsConstructor
public class StepRegistrySyncService {

    private static final Set<String> ALLOWED_MODULES =
            Set.of("IMPORT", "EXPORT", "DISPATCH", "PROCESS", "ORCHESTRATOR");

    private final OrchestratorStepRegistryMapper stepRegistryMapper;

    @Transactional
    public StepRegistrySyncReceiptDto syncSnapshot(String module, StepRegistrySnapshotRequest request) {
        String normalizedModule = normalizeAndValidateModule(module);
        if (request == null) {
            throw new BizException(ResultCode.INVALID_ARGUMENT, "Step registry snapshot request is required");
        }
        if (EmptyValues.hasText(request.module())
                && !normalizedModule.equals(request.module().trim().toUpperCase(Locale.ROOT))) {
            throw new BizException(
                    ResultCode.INVALID_ARGUMENT,
                    "Step registry module mismatch: path=" + normalizedModule + ", body=" + request.module());
        }
        List<StepRegistryEntryDto> normalizedEntries = normalizeEntries(normalizedModule, request.entries());
        String computedSha256 = StepRegistrySnapshotDigest.compute(normalizedModule, normalizedEntries);
        if (EmptyValues.hasText(request.snapshotSha256())
                && !computedSha256.equalsIgnoreCase(request.snapshotSha256().trim())) {
            throw new BizException(
                    ResultCode.INVALID_ARGUMENT,
                    "Step registry snapshot digest mismatch for module " + normalizedModule);
        }

        stepRegistryMapper.acquireModuleLock(normalizedModule);
        stepRegistryMapper.deleteByModule(normalizedModule);
        for (StepRegistryEntryDto entry : normalizedEntries) {
            stepRegistryMapper.insertEntry(normalizedModule, entry.implCode(), entry.implClass());
        }
        return new StepRegistrySyncReceiptDto(
                normalizedModule, normalizedEntries.size(), computedSha256, Instant.now());
    }

    @Transactional(readOnly = true)
    public StepRegistrySyncReceiptDto getSnapshot(String module) {
        String normalizedModule = normalizeAndValidateModule(module);
        List<StepRegistryEntryDto> entries = stepRegistryMapper.selectByModule(normalizedModule);
        List<StepRegistryEntryDto> safeEntries = entries == null ? List.of() : entries;
        String digest = StepRegistrySnapshotDigest.compute(normalizedModule, safeEntries);
        return new StepRegistrySyncReceiptDto(normalizedModule, safeEntries.size(), digest, Instant.now());
    }

    private static String normalizeAndValidateModule(String module) {
        if (EmptyValues.isBlank(module)) {
            throw new BizException(ResultCode.INVALID_ARGUMENT, "Step registry module is required");
        }
        String normalized = module.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_MODULES.contains(normalized)) {
            throw new BizException(ResultCode.INVALID_ARGUMENT, "Unsupported step registry module: " + module);
        }
        return normalized;
    }

    private static List<StepRegistryEntryDto> normalizeEntries(String module, List<StepRegistryEntryDto> rawEntries) {
        if (EmptyValues.isEmpty(rawEntries)) {
            return List.of();
        }
        Map<String, String> unique = new LinkedHashMap<>();
        for (StepRegistryEntryDto entry : rawEntries) {
            if (entry == null || EmptyValues.isBlank(entry.implCode()) || EmptyValues.isBlank(entry.implClass())) {
                throw new BizException(
                        ResultCode.INVALID_ARGUMENT, "Step registry entry implCode and implClass are required");
            }
            String code = entry.implCode().trim();
            String implClass = entry.implClass().trim();
            String existing = unique.putIfAbsent(code, implClass);
            if (existing != null && !existing.equals(implClass)) {
                throw new BizException(
                        ResultCode.INVALID_ARGUMENT, "Duplicate step implCode '" + code + "' in module " + module);
            }
        }
        return unique.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(Comparator.naturalOrder()))
                .map(e -> new StepRegistryEntryDto(e.getKey(), e.getValue()))
                .toList();
    }
}
