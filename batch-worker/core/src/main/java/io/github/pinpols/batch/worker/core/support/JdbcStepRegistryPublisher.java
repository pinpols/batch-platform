package io.github.pinpols.batch.worker.core.support;

import java.time.Instant;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.dto.StepRegistryEntryDto;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotDigest;
import io.github.pinpols.batch.common.dto.StepRegistrySnapshotRequest;
import io.github.pinpols.batch.common.dto.StepRegistrySyncReceiptDto;
import io.github.pinpols.batch.worker.core.config.WorkerStepRegistryProperties;
import io.github.pinpols.batch.worker.core.mapper.StepRegistryMapper;

/**
 * 原 JDBC 直写 {@code batch.step_registry} 实现；作为非试点 Worker 默认路径及 Export 试点回退路径保留。
 * 与 {@link ControlPlaneStepRegistryPublisher} 通过配置互斥注册，禁止双提交者并行生效。
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(
        prefix = "batch.worker.step-registry",
        name = "publisher",
        havingValue = "JDBC",
        matchIfMissing = true)
public class JdbcStepRegistryPublisher implements StepRegistryPublisher {

    private final StepRegistryMapper stepRegistryMapper;
    private final PlatformTransactionManager transactionManager;

    @Override
    public WorkerStepRegistryProperties.PublisherMode mode() {
        return WorkerStepRegistryProperties.PublisherMode.JDBC;
    }

    @Override
    public StepRegistrySyncReceiptDto publish(StepRegistrySnapshotRequest snapshot) {
        List<StepRegistryEntryDto> entries = snapshot.entries() == null ? List.of() : snapshot.entries();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            stepRegistryMapper.acquireModuleLock(snapshot.module());
            stepRegistryMapper.deleteByModule(snapshot.module());
            for (StepRegistryEntryDto entry : entries) {
                stepRegistryMapper.insertEntry(snapshot.module(), entry.implCode(), entry.implClass());
            }
        });
        String sha256 = StepRegistrySnapshotDigest.compute(snapshot.module(), entries);
        return new StepRegistrySyncReceiptDto(snapshot.module(), entries.size(), sha256, Instant.now());
    }
}
