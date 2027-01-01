package io.github.pinpols.batch.orchestrator.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.StepRegistrySnapshotRequest;
import io.github.pinpols.batch.common.dto.StepRegistrySyncReceiptDto;
import io.github.pinpols.batch.orchestrator.application.service.worker.StepRegistrySyncService;

/**
 * 内部 Step 目录快照同步与对账控制器（Phase 2.1 控制面协调入口）。
 *
 * <p>仅接受平台 {@code X-Internal-Secret} 鉴权，不向租户自托管 API Key 暴露。
 */
@RestController
@RequestMapping("/internal/workers/step-registry")
@RequiredArgsConstructor
public class WorkerStepRegistryController {

    private final StepRegistrySyncService stepRegistrySyncService;

    @PutMapping("/{module}")
    public StepRegistrySyncReceiptDto syncStepRegistry(
            @PathVariable String module, @RequestBody StepRegistrySnapshotRequest request) {
        return stepRegistrySyncService.syncSnapshot(module, request);
    }

    @GetMapping("/{module}")
    public StepRegistrySyncReceiptDto getStepRegistry(@PathVariable String module) {
        return stepRegistrySyncService.getSnapshot(module);
    }
}
