package io.github.pinpols.batch.console.domain.file.infrastructure;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.config.S3StorageProperties;
import io.github.pinpols.batch.common.storage.BatchObjectStore;
import io.github.pinpols.batch.common.storage.ErrorRecordPayloadStore;
import io.github.pinpols.batch.console.domain.file.mapper.FileErrorRecordMapper;

/**
 * 生产坏行外移孤儿对象清理服务（Phase 2.2）。
 *
 * <p>遵循「静默期过滤 + 活跃实例保护 → 二次复核 PG {@code file_error_record} 引用集」顺序，确保仅删除确认无引用的孤儿对象。
 */
@Service
@RequiredArgsConstructor
public class FileErrorPayloadOrphanCleanupService {

    private static final Duration DEFAULT_GRACE_WINDOW = Duration.ofMinutes(15);

    private final BatchObjectStore objectStore;
    private final S3StorageProperties s3StorageProperties;
    private final FileErrorRecordMapper fileErrorRecordMapper;

    public ErrorRecordPayloadStore.OrphanCleanupResult cleanupOrphans(
            String tenantId, Long fileId, Set<Long> activePipelineInstanceIds) {
        return cleanupOrphans(tenantId, fileId, Instant.now().minus(DEFAULT_GRACE_WINDOW), activePipelineInstanceIds);
    }

    public ErrorRecordPayloadStore.OrphanCleanupResult cleanupOrphans(
            String tenantId, Long fileId, Instant graceCutoff, Set<Long> activePipelineInstanceIds) {
        ErrorRecordPayloadStore payloadStore =
                new ErrorRecordPayloadStore(objectStore, s3StorageProperties.getBucket());
        return payloadStore.cleanupOrphans(
                tenantId,
                fileId,
                graceCutoff,
                activePipelineInstanceIds,
                () -> new HashSet<>(fileErrorRecordMapper.selectExternalPayloadObjectKeys(tenantId, fileId)));
    }
}
