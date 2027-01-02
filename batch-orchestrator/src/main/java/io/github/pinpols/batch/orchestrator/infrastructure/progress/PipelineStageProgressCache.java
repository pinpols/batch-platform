package io.github.pinpols.batch.orchestrator.infrastructure.progress;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto;
import io.github.pinpols.batch.common.dto.WorkerPipelineProgressDto.Milestone;
import io.github.pinpols.batch.common.redis.BatchRedisKeys;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressClaimView;
import io.github.pinpols.batch.orchestrator.domain.view.PipelineProgressStageView;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorRedisSupport;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorRedisSupport.MonotonicHashEntry;

/**
 * Pipeline stage 行级进度的共享缓存（Redis 优先，本地内存兜底）。
 *
 * <p>使用 task/pipeline/stage 精确键隔离并发任务；多副本下心跳通过 Lua 原子单调比较写入共享 Redis Hash，
 * 任意副本均可读到实时样本且单机恢复/多实例并发均不回退；Redis 不可用或单机测试未配置时自动回退进程内缓存。
 * Redis 网络 I/O 全部在本地索引锁外执行，避免跨租户阻塞。缓存仅用于实时展示，持久化续跑仍由
 * {@code pipeline_progress} 表承担。
 */
@Component
public class PipelineStageProgressCache {

    private static final Duration TTL = Duration.ofMinutes(5);

    private final Clock clock;
    private final OrchestratorRedisSupport redis;
    private final Object localIndexLock = new Object();
    private Instant nextSweep = Instant.MIN;
    private final Map<TaskKey, Snapshot> taskStore = new ConcurrentHashMap<>();
    private final Map<TaskKey, WorkerKey> taskOwners = new ConcurrentHashMap<>();
    private final Map<WorkerKey, Set<TaskKey>> workerTasks = new ConcurrentHashMap<>();

    @Autowired
    public PipelineStageProgressCache(ObjectProvider<OrchestratorRedisSupport> redisProvider) {
        this(Clock.systemUTC(), redisProvider.getIfAvailable());
    }

    public PipelineStageProgressCache() {
        this(Clock.systemUTC(), null);
    }

    PipelineStageProgressCache(Clock clock) {
        this(clock, null);
    }

    PipelineStageProgressCache(Clock clock, OrchestratorRedisSupport redis) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.redis = redis;
    }

    /** 兼容旧心跳清理；带认领身份的样本由数据库有效性和 TTL 淘汰，防止旧进程空心跳删除新认领。 */
    public void publish(String tenantId, String workerCode, List<WorkerPipelineProgressDto> pipelineProgress) {
        if (!EmptyValues.hasText(tenantId) || !EmptyValues.hasText(workerCode)) {
            return;
        }
        WorkerKey workerKey = new WorkerKey(tenantId, workerCode);
        List<WorkerPipelineProgressDto> items = pipelineProgress == null ? List.of() : pipelineProgress;

        Instant heartbeatAt = clock.instant();
        Instant cutoff = heartbeatAt.minus(TTL);
        Map<Long, Map<String, MonotonicHashEntry>> redisUpdates = redis == null ? Map.of() : new LinkedHashMap<>();
        List<TaskKey> legacyDeletes = new ArrayList<>();

        synchronized (localIndexLock) {
            sweepExpiredLocked(heartbeatAt, cutoff);
            Set<TaskKey> currentKeys = new HashSet<>();
            for (WorkerPipelineProgressDto item : items) {
                if (item == null || !isValid(item)) {
                    continue;
                }
                TaskKey key = new TaskKey(
                        tenantId,
                        item.pipelineInstanceId(),
                        item.taskId(),
                        item.stageCode(),
                        workerCode,
                        item.partitionInvocationId(),
                        item.pipelineStepRunId());
                Snapshot existing = validSnapshot(taskStore.get(key), cutoff);
                boolean identified = key.stepRunId() != null;
                Snapshot updated = updateSample(existing, item, heartbeatAt, identified);
                taskStore.put(key, updated);
                taskOwners.put(key, workerKey);
                currentKeys.add(key);
                if (redis != null) {
                    String json = redis.serializeJson(
                            new StoredSample(key, updated, updated.heartbeatAt().toEpochMilli()));
                    redisUpdates
                            .computeIfAbsent(key.pipelineInstanceId(), ignored -> new LinkedHashMap<>())
                            .put(fieldKey(key), new MonotonicHashEntry(json, updated.rowsProcessed(), identified));
                }
            }
            // DS-0102-F：空心跳直接移除旧索引而不是写入空 Set，杜绝动态 Worker 实例更替导致 workerTasks 持续累积。
            Set<TaskKey> previousKeys = EmptyValues.isEmpty(currentKeys)
                    ? workerTasks.remove(workerKey)
                    : workerTasks.put(workerKey, Set.copyOf(currentKeys));
            if (previousKeys != null) {
                for (TaskKey previous : previousKeys) {
                    if (currentKeys.contains(previous)) {
                        continue;
                    }
                    if (previous.stepRunId() == null || !EmptyValues.hasText(previous.invocationId())) {
                        removeIfOwnedBy(previous, workerKey);
                        legacyDeletes.add(previous);
                    }
                }
            }
        }

        // DS-0102-E/H：Redis I/O 全部在锁外执行；写入走 Lua 原子单调比较 + PEXPIRE，零写前逐条 HGET。
        if (redis != null) {
            long cutoffEpochMillis = cutoff.toEpochMilli();
            for (Map.Entry<Long, Map<String, MonotonicHashEntry>> batch : redisUpdates.entrySet()) {
                redis.putProgressHashMonotonic(
                        BatchRedisKeys.pipelineStageProgress(tenantId, batch.getKey()),
                        batch.getValue(),
                        cutoffEpochMillis,
                        TTL);
            }
            for (TaskKey previous : legacyDeletes) {
                redis.deleteHashField(
                        BatchRedisKeys.pipelineStageProgress(tenantId, previous.pipelineInstanceId()),
                        fieldKey(previous));
            }
        }
    }

    private void sweepExpiredLocked(Instant heartbeatAt, Instant cutoff) {
        if (heartbeatAt.isBefore(nextSweep)) {
            return;
        }
        taskStore.entrySet().stream()
                .filter(entry -> entry.getValue().heartbeatAt().isBefore(cutoff))
                .toList()
                .forEach(entry -> removeExpiredTask(entry.getKey(), entry.getValue()));
        nextSweep = heartbeatAt.plus(Duration.ofMinutes(1));
    }

    private static Snapshot validSnapshot(Snapshot snapshot, Instant cutoff) {
        if (snapshot == null
                || snapshot.heartbeatAt() == null
                || snapshot.heartbeatAt().isBefore(cutoff)) {
            return null;
        }
        return snapshot;
    }

    /** 合并同尝试的本地与远端有效样本，单机 Redis 恢复后不让旧远端值覆盖更新的本地有效进度。 */
    private static Snapshot mergeMonotonic(Snapshot first, Snapshot second, Instant cutoff, boolean identified) {
        Snapshot a = validSnapshot(first, cutoff);
        Snapshot b = validSnapshot(second, cutoff);
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        if (identified) {
            Long rowsA = a.rowsProcessed();
            Long rowsB = b.rowsProcessed();
            if (rowsA != null && rowsB != null && !rowsA.equals(rowsB)) {
                return rowsA > rowsB ? a : b;
            }
            if (rowsA != null && rowsB == null) {
                return a;
            }
            if (rowsB != null && rowsA == null) {
                return b;
            }
        }
        Snapshot latest = !a.heartbeatAt().isBefore(b.heartbeatAt()) ? a : b;
        boolean sameProgressAndMilestone =
                Objects.equals(a.rowsProcessed(), b.rowsProcessed()) && a.milestone() == b.milestone();
        if (sameProgressAndMilestone) {
            // 同身份、同进度、同里程碑时保留最早的有效推进时间，确保写节点与只读节点停滞时长一致。
            Instant earliestAdvanceAt = earliestInstant(a.lastAdvanceAt(), b.lastAdvanceAt());
            if (!Objects.equals(latest.lastAdvanceAt(), earliestAdvanceAt)) {
                return new Snapshot(
                        latest.rowsProcessed(),
                        latest.totalRowsHint(),
                        latest.heartbeatAt(),
                        earliestAdvanceAt,
                        latest.milestone());
            }
        }
        return latest;
    }

    private static Instant earliestInstant(Instant first, Instant second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return first.isBefore(second) ? first : second;
    }

    /** 同一步骤尝试内行数单调不退；已上报行数的阶段不应在同一尝试内回退为纯里程碑空行数样本。 */
    private static Snapshot updateSample(
            Snapshot old, WorkerPipelineProgressDto item, Instant receivedAt, boolean identified) {
        Long rows = item.rowsProcessed();
        if (identified && old != null && old.rowsProcessed() != null && (rows == null || old.rowsProcessed() > rows)) {
            return old;
        }
        boolean advanced =
                old == null || !Objects.equals(rows, old.rowsProcessed()) || item.milestone() != old.milestone();
        return new Snapshot(
                rows, item.totalRowsHint(), receivedAt, advanced ? receivedAt : old.lastAdvanceAt(), item.milestone());
    }

    /** 旧协议缓存行为的包内测试入口；生产查询必须传入数据库有效认领和阶段。 */
    List<PipelineSnapshot> snapshotByPipeline(String tenantId, Long pipelineInstanceId) {
        if (!EmptyValues.hasText(tenantId) || pipelineInstanceId == null) {
            return List.of();
        }
        Instant cutoff = clock.instant().minus(TTL);
        Map<String, List<Snapshot>> grouped;
        synchronized (localIndexLock) {
            grouped = taskStore.entrySet().stream()
                    .filter(entry -> tenantId.equals(entry.getKey().tenantId()))
                    .filter(entry -> pipelineInstanceId.equals(entry.getKey().pipelineInstanceId()))
                    .filter(entry -> {
                        if (entry.getValue().heartbeatAt().isBefore(cutoff)) {
                            removeExpiredTask(entry.getKey(), entry.getValue());
                            return false;
                        }
                        return true;
                    })
                    .collect(Collectors.groupingBy(
                            entry -> entry.getKey().stageCode(),
                            Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        }
        return grouped.entrySet().stream()
                .map(entry -> aggregate(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(PipelineSnapshot::stageCode))
                .toList();
    }

    /** 只汇总当前有效认领和仍在执行的阶段尝试；重试旧心跳不能覆盖新认领。 */
    public List<PipelineSnapshot> snapshotByPipeline(
            String tenantId,
            Long pipelineInstanceId,
            List<PipelineProgressClaimView> claims,
            List<PipelineProgressStageView> stages) {
        if (!EmptyValues.hasText(tenantId)
                || pipelineInstanceId == null
                || EmptyValues.isEmpty(claims)
                || EmptyValues.isEmpty(stages)) {
            return List.of();
        }
        Instant cutoff = clock.instant().minus(TTL);
        Map<TaskKey, Snapshot> source = loadEntriesForPipeline(tenantId, pipelineInstanceId, cutoff);
        return buildPipelineSnapshots(tenantId, pipelineInstanceId, claims, stages, source, cutoff);
    }

    /** 批量读取多个 Pipeline 的实时阶段进度（单次 Redis pipeline，锁外 I/O，本地样本单次分组与 O(N) 索引匹配）。 */
    public Map<Long, List<PipelineSnapshot>> snapshotByPipelines(
            String tenantId,
            List<Long> pipelineInstanceIds,
            Map<Long, List<PipelineProgressClaimView>> claimsByPipeline,
            Map<Long, List<PipelineProgressStageView>> stagesByPipeline) {
        if (!EmptyValues.hasText(tenantId) || EmptyValues.isEmpty(pipelineInstanceIds)) {
            return Map.of();
        }
        Instant cutoff = clock.instant().minus(TTL);
        List<Map<Object, Object>> redisBatch = null;
        if (redis != null) {
            List<String> keys = pipelineInstanceIds.stream()
                    .map(id -> BatchRedisKeys.pipelineStageProgress(tenantId, id))
                    .toList();
            redisBatch = redis.entriesBatchOrNull(keys);
        }
        Set<Long> targetIds = new HashSet<>(pipelineInstanceIds);
        Map<Long, Map<TaskKey, Snapshot>> localByPipeline = snapshotLocalByPipelines(tenantId, targetIds, cutoff);

        Map<Long, List<PipelineSnapshot>> result = new LinkedHashMap<>();
        for (int i = 0; i < pipelineInstanceIds.size(); i++) {
            Long pipelineId = pipelineInstanceIds.get(i);
            List<PipelineProgressClaimView> claims = claimsByPipeline.getOrDefault(pipelineId, List.of());
            List<PipelineProgressStageView> stages = stagesByPipeline.getOrDefault(pipelineId, List.of());
            if (EmptyValues.isEmpty(claims) || EmptyValues.isEmpty(stages)) {
                result.put(pipelineId, List.of());
                continue;
            }
            Map<TaskKey, Snapshot> local = localByPipeline.getOrDefault(pipelineId, Map.of());
            Map<TaskKey, Snapshot> source = redisBatch != null && i < redisBatch.size()
                    ? mergeSources(local, decodeRedisHash(redisBatch.get(i)), cutoff)
                    : local;
            result.put(pipelineId, buildPipelineSnapshots(tenantId, pipelineId, claims, stages, source, cutoff));
        }
        return result;
    }

    private Map<TaskKey, Snapshot> loadEntriesForPipeline(String tenantId, Long pipelineInstanceId, Instant cutoff) {
        Map<TaskKey, Snapshot> local = snapshotLocalByPipelines(tenantId, Set.of(pipelineInstanceId), cutoff)
                .getOrDefault(pipelineInstanceId, Map.of());
        if (redis == null) {
            return local;
        }
        Map<Object, Object> raw =
                redis.entriesOrNull(BatchRedisKeys.pipelineStageProgress(tenantId, pipelineInstanceId));
        if (raw == null) {
            return local;
        }
        return mergeSources(local, decodeRedisHash(raw), cutoff);
    }

    private Map<Long, Map<TaskKey, Snapshot>> snapshotLocalByPipelines(
            String tenantId, Set<Long> targetPipelineIds, Instant cutoff) {
        Map<Long, Map<TaskKey, Snapshot>> grouped = new HashMap<>();
        for (Map.Entry<TaskKey, Snapshot> entry : taskStore.entrySet()) {
            TaskKey key = entry.getKey();
            if (!Objects.equals(tenantId, key.tenantId()) || !targetPipelineIds.contains(key.pipelineInstanceId())) {
                continue;
            }
            Snapshot valid = validSnapshot(entry.getValue(), cutoff);
            if (valid == null) {
                continue;
            }
            grouped.computeIfAbsent(key.pipelineInstanceId(), ignored -> new HashMap<>())
                    .put(key, valid);
        }
        return grouped;
    }

    private static Map<TaskKey, Snapshot> mergeSources(
            Map<TaskKey, Snapshot> local, Map<TaskKey, Snapshot> remote, Instant cutoff) {
        if (EmptyValues.isEmpty(local)) {
            return remote;
        }
        if (EmptyValues.isEmpty(remote)) {
            return local;
        }
        Map<TaskKey, Snapshot> merged = new HashMap<>(local.size() + remote.size());
        merged.putAll(remote);
        for (Map.Entry<TaskKey, Snapshot> entry : local.entrySet()) {
            TaskKey key = entry.getKey();
            boolean identified = key.stepRunId() != null;
            merged.merge(key, entry.getValue(), (r, l) -> mergeMonotonic(l, r, cutoff, identified));
        }
        return merged;
    }

    private Map<TaskKey, Snapshot> decodeRedisHash(Map<Object, Object> raw) {
        if (EmptyValues.isEmpty(raw)) {
            return Map.of();
        }
        Map<TaskKey, Snapshot> decoded = new HashMap<>(raw.size());
        for (Object value : raw.values()) {
            if (value == null) {
                continue;
            }
            StoredSample sample = redis.deserializeJson(value.toString(), StoredSample.class);
            if (sample != null && sample.key() != null && sample.snapshot() != null) {
                decoded.put(sample.key(), sample.snapshot());
            }
        }
        return decoded;
    }

    private List<PipelineSnapshot> buildPipelineSnapshots(
            String tenantId,
            Long pipelineInstanceId,
            List<PipelineProgressClaimView> claims,
            List<PipelineProgressStageView> stages,
            Map<TaskKey, Snapshot> source,
            Instant cutoff) {
        if (EmptyValues.isEmpty(source)) {
            return List.of();
        }
        // DS-0102-H：一次预建认领集合与阶段索引，将聚合匹配从 O(N*(C+S)) 降至 O(N+C+S)。
        Set<ClaimKey> activeClaims = new HashSet<>(claims.size() * 2);
        for (PipelineProgressClaimView claim : claims) {
            if (claim != null) {
                activeClaims.add(new ClaimKey(claim.taskId(), claim.workerCode(), claim.partitionInvocationId()));
            }
        }
        Map<StageKey, Integer> runningStages = new HashMap<>(stages.size() * 2);
        for (PipelineProgressStageView stage : stages) {
            if (stage != null) {
                StageKey stageKey = new StageKey(stage.stepRunId(), stage.stageCode());
                int seq = stage.runSeq() == null ? 0 : stage.runSeq();
                runningStages.putIfAbsent(stageKey, seq);
            }
        }
        Comparator<TaskKey> attemptOrder = Comparator.comparingInt(
                        (TaskKey key) -> runningStages.getOrDefault(new StageKey(key.stepRunId(), key.stageCode()), 0))
                .thenComparing(TaskKey::stepRunId);
        Map<String, TaskKey> latest = new HashMap<>();
        for (Map.Entry<TaskKey, Snapshot> entry : source.entrySet()) {
            TaskKey key = entry.getKey();
            if (!Objects.equals(tenantId, key.tenantId())
                    || !Objects.equals(pipelineInstanceId, key.pipelineInstanceId())
                    || validSnapshot(entry.getValue(), cutoff) == null
                    || !EmptyValues.hasText(key.invocationId())
                    || key.stepRunId() == null) {
                continue;
            }
            boolean claimed = activeClaims.contains(new ClaimKey(key.taskId(), key.workerCode(), key.invocationId()));
            boolean running = runningStages.containsKey(new StageKey(key.stepRunId(), key.stageCode()));
            if (claimed && running) {
                String taskStage = key.taskId() + ":" + key.stageCode();
                latest.merge(taskStage, key, (left, right) -> attemptOrder.compare(left, right) >= 0 ? left : right);
            }
        }
        return latest.values().stream().collect(Collectors.groupingBy(TaskKey::stageCode)).entrySet().stream()
                .map(entry -> {
                    List<Snapshot> samples =
                            entry.getValue().stream().map(source::get).toList();
                    Snapshot aggregate = aggregateSnapshots(samples);
                    List<Long> ids = entry.getValue().stream()
                            .map(TaskKey::stepRunId)
                            .distinct()
                            .sorted()
                            .toList();
                    return new PipelineSnapshot(
                            entry.getKey(),
                            aggregate.rowsProcessed(),
                            aggregate.totalRowsHint(),
                            aggregate.heartbeatAt(),
                            ids,
                            aggregate.lastAdvanceAt(),
                            aggregate.milestone());
                })
                .sorted(Comparator.comparing(PipelineSnapshot::stageCode))
                .toList();
    }

    int workerIndexSizeForTesting() {
        return workerTasks.size();
    }

    int taskStoreSizeForTesting() {
        return taskStore.size();
    }

    public void clearAllForTesting() {
        synchronized (localIndexLock) {
            taskStore.clear();
            taskOwners.clear();
            workerTasks.clear();
        }
    }

    private static String fieldKey(TaskKey key) {
        String invocation = key.invocationId() == null ? "" : key.invocationId();
        String stepRun = key.stepRunId() == null ? "" : String.valueOf(key.stepRunId());
        return key.taskId() + "|" + key.stageCode() + "|" + key.workerCode() + "|" + invocation + "|" + stepRun;
    }

    private void removeIfOwnedBy(TaskKey taskKey, WorkerKey workerKey) {
        if (taskOwners.remove(taskKey, workerKey)) {
            taskStore.remove(taskKey);
        }
    }

    private void removeExpiredTask(TaskKey taskKey, Snapshot snapshot) {
        if (!taskStore.remove(taskKey, snapshot)) {
            return;
        }
        WorkerKey owner = taskOwners.remove(taskKey);
        if (owner == null) {
            return;
        }
        Set<TaskKey> indexedTasks = workerTasks.get(owner);
        if (indexedTasks != null && indexedTasks.stream().noneMatch(taskStore::containsKey)) {
            workerTasks.remove(owner, indexedTasks);
        }
    }

    private static boolean isValid(WorkerPipelineProgressDto item) {
        return item.taskId() != null
                && item.pipelineInstanceId() != null
                && EmptyValues.hasText(item.stageCode())
                && (item.rowsProcessed() != null && item.rowsProcessed() >= 0
                        || item.rowsProcessed() == null && item.milestone() != null);
    }

    private static PipelineSnapshot aggregate(String stageCode, List<Snapshot> snapshots) {
        Snapshot aggregate = aggregateSnapshots(snapshots);
        return new PipelineSnapshot(
                stageCode,
                aggregate.rowsProcessed(),
                aggregate.totalRowsHint(),
                aggregate.heartbeatAt(),
                List.of(),
                aggregate.lastAdvanceAt(),
                aggregate.milestone());
    }

    private static Snapshot aggregateSnapshots(List<Snapshot> snapshots) {
        if (snapshots.size() == 1) {
            return snapshots.getFirst();
        }
        Long rowsProcessed = snapshots.stream().allMatch(item -> item.rowsProcessed() != null)
                ? snapshots.stream().mapToLong(Snapshot::rowsProcessed).sum()
                : null;
        boolean allTotalsKnown = snapshots.stream().allMatch(item -> item.totalRowsHint() != null);
        Long totalRowsHint = allTotalsKnown
                ? snapshots.stream().mapToLong(Snapshot::totalRowsHint).sum()
                : null;
        Instant heartbeatAt = snapshots.stream()
                .map(Snapshot::heartbeatAt)
                .max(Instant::compareTo)
                .orElse(null);
        Instant lastAdvanceAt = snapshots.stream()
                .map(Snapshot::lastAdvanceAt)
                .max(Instant::compareTo)
                .orElse(null);
        Milestone firstMilestone = snapshots.getFirst().milestone();
        Milestone milestone =
                snapshots.stream().allMatch(item -> firstMilestone == item.milestone()) ? firstMilestone : null;
        return new Snapshot(rowsProcessed, totalRowsHint, heartbeatAt, lastAdvanceAt, milestone);
    }

    private record WorkerKey(String tenantId, String workerCode) {}

    private record ClaimKey(Long taskId, String workerCode, String invocationId) {}

    private record StageKey(Long stepRunId, String stageCode) {}

    private record StoredSample(TaskKey key, Snapshot snapshot, long heartbeatEpochMillis) {}

    private record TaskKey(
            String tenantId,
            Long pipelineInstanceId,
            Long taskId,
            String stageCode,
            String workerCode,
            String invocationId,
            Long stepRunId) {}

    public record Snapshot(
            Long rowsProcessed, Long totalRowsHint, Instant heartbeatAt, Instant lastAdvanceAt, Milestone milestone) {}

    public record PipelineSnapshot(
            String stageCode,
            Long rowsProcessed,
            Long totalRowsHint,
            Instant heartbeatAt,
            List<Long> stepRunIds,
            Instant lastAdvanceAt,
            Milestone milestone) {}
}
