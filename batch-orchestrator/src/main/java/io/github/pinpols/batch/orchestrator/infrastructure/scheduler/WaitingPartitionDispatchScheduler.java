package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.constants.WorkerCapabilities;
import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.PartitionStatus;
import io.github.pinpols.batch.common.enums.TaskStatus;
import io.github.pinpols.batch.common.logging.BatchMdc;
import io.github.pinpols.batch.common.logging.StructuredLogField;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.JsonUtils;
import io.github.pinpols.batch.orchestrator.application.scheduler.ResourceScheduler;
import io.github.pinpols.batch.orchestrator.application.service.task.OrchestratorJobMappers;
import io.github.pinpols.batch.orchestrator.application.service.workflow.JobExecutionSnapshotSupport;
import io.github.pinpols.batch.orchestrator.config.governance.BatchOrchestratorGovernanceProperties;
import io.github.pinpols.batch.orchestrator.domain.entity.JobInstanceEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobPartitionEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobTaskEntity;
import io.github.pinpols.batch.orchestrator.domain.query.WaitingPartitionScanCursor;
import io.github.pinpols.batch.orchestrator.domain.query.WaitingPartitionScanQuery;
import io.github.pinpols.batch.orchestrator.domain.scheduling.ResourceSchedulingDecision;
import io.github.pinpols.batch.orchestrator.domain.scheduling.ResourceSchedulingRequest;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorConfigCacheService;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/**
 * WAITING 分片重派定时器：每 {@code waiting-dispatch-interval-millis}（默认 10s）扫一批 WAITING 状态分片，
 * 满足资源/窗口/worker 条件的升级为 READY 并写 outbox 派发事件。
 *
 * <p>关键机制：
 *
 * <ul>
 *   <li><b>ShedLock</b> {@code waiting_partition_dispatch}：保证多实例部署下同一时刻只有一台执行， 避免重复消费 WAITING 分片。
 *   <li><b>公平排序</b>：每个扫描轮次先处理正式分片，再处理 dry-run；批内按公平分、优先级和分片号排序。
 *   <li><b>租户限流</b>：每次 release 走 {@code DISPATCH_RELEASE} 令牌桶，超额直接跳过（下轮再试）。
 *   <li><b>优雅下线</b>：{@code gracefulShutdown.isDraining()} 为 true 时整批跳过，不新派任何分片， 让现有任务收尾后进程退出。
 *   <li><b>连锁状态推进</b>：release 成功后把 job_instance（WAITING→RUNNING）与 workflow_run（CREATED→RUNNING）
 *       同步推进，避免"分片已跑但实例仍在 WAITING"的 UI 口径不一致。
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WaitingPartitionDispatchScheduler {

    private final ResourceScheduler resourceScheduler;
    private final BatchOrchestratorGovernanceProperties governance;
    private final OrchestratorJobMappers jobMappers;
    private final OrchestratorConfigCacheService configCacheService;
    private final OrchestratorGracefulShutdown gracefulShutdown;
    private final WaitingPartitionDispatcher dispatcher;

    /** WAITING partition 会在这里重新进入资源判断，只有满足窗口/并发/worker 条件才会真正出队。 */
    @Scheduled(fixedDelayString = "${batch.resource-scheduler.waiting-dispatch-interval-millis:10000}")
    @SchedulerLock(name = "waiting_partition_dispatch", lockAtMostFor = "PT1M", lockAtLeastFor = "PT5S")
    public void dispatchWaitingPartitions() {
        if (gracefulShutdown.isDraining()) {
            return;
        }
        int batchSize = governance.resourceScheduler().getWaitingDispatchBatchSize();
        List<JobPartitionEntity> waitingPartitions = selectWaitingCandidates(batchSize);
        if (waitingPartitions.isEmpty()) {
            log.debug("no WAITING partitions this tick");
            return;
        }
        // 每 10 秒一次 tick，evaluate 数本身没业务进展信息（仍 WAITING 表明一直被限流挡）；
        // 改 DEBUG 防 3 小时积 1000+ 噪音。真有 partition 被释放时由 line 269 的"released" 日志体现。
        log.debug("waiting dispatch tick: {} WAITING partitions to evaluate", waitingPartitions.size());
        List<WaitingDispatchCandidate> candidates = collectWaitingCandidates(waitingPartitions);
        Comparator<WaitingDispatchCandidate> comparator = Comparator.comparing(WaitingDispatchCandidate::dryRun)
                .thenComparing(Comparator.comparingLong(WaitingDispatchCandidate::fairnessScore)
                        .reversed())
                // 优先级 [1, 9] 数值越小越高，平分时按升序让 P1 优先于 P9。
                .thenComparingInt(WaitingDispatchCandidate::priority)
                .thenComparingLong(WaitingDispatchCandidate::partitionId);
        // 逐个 partition 走独立 REQUIRES_NEW 事务：release + outbox + instance/workflow 状态推进作为原子单元。
        // 一个 partition 出错（例如乐观锁冲突）只回滚它自己，其他候选继续；事务协作者开新事务。
        List<WaitingDispatchCandidate> sorted =
                candidates.stream().sorted(comparator).toList();
        for (WaitingDispatchCandidate candidate : sorted) {
            String tenantId =
                    candidate.partition() == null ? null : candidate.partition().getTenantId();
            if (EmptyValues.isBlank(tenantId)) {
                continue;
            }
            try {
                // RLS Phase B：dispatchWaitingPartition → dispatcher (REQUIRES_NEW) → 多张 batch 表写入，
                // 必须在事务协作者调用前绑好 holder，事务起点才能读到 app.tenant_id。
                // try/catch 包在 runWithTenant 外保留"单 partition 失败不影响其余"语义。
                RlsTenantContextHolder.runWithTenant(
                        tenantId,
                        () -> dispatchWaitingPartition(
                                candidate.partition(),
                                candidate.task(),
                                candidate.jobInstance(),
                                candidate.decision()));
            } catch (RuntimeException exception) {
                log.warn(
                        "dispatch waiting partition failed, will retry next tick: tenantId={},"
                                + " partitionId={}, error={}",
                        candidate.partition().getTenantId(),
                        candidate.partition().getId(),
                        SwallowedExceptionLogger.summary(exception));
            }
        }
    }

    private List<WaitingDispatchCandidate> collectWaitingCandidates(List<JobPartitionEntity> waitingPartitions) {
        Map<String, List<JobPartitionEntity>> partitionsByTenant = groupPartitionsByTenant(waitingPartitions);
        if (EmptyValues.isEmpty(partitionsByTenant)) {
            return List.of();
        }
        List<WaitingDispatchCandidate> candidates = new ArrayList<>();
        // 开启 DefaultResourceScheduler 的 tick 级活跃计数缓存:同租户/队列的 4 路 COUNT 在本批
        // 内只查 DB 一次,消除 N x 4 重复 round-trip。
        DefaultResourceScheduler.openTickCache();
        try {
            for (Map.Entry<String, List<JobPartitionEntity>> entry : partitionsByTenant.entrySet()) {
                String tenantId = entry.getKey();
                List<JobPartitionEntity> tenantPartitions = entry.getValue();
                // R3-P2-3：@Scheduled 后台线程默认 MDC 空，多 tenant 循环里的 log 行不带 tenantId/traceId
                // 字段，无法按 tenant 过滤。每个 per-tenant 迭代用 BatchMdc 套一层并在 finally 清理。
                BatchMdc.put(StructuredLogField.TENANT_ID, tenantId);
                try {
                    // RLS Phase B：batch load + buildCandidate 内部走 jobTask / jobInstance / jobDefinition /
                    // resourceScheduler 一连串 mapper 查询，全部需要 app.tenant_id 在 ThreadLocal 上。
                    RlsTenantContextHolder.runWithTenant(
                            tenantId, () -> collectTenantWaitingCandidates(tenantId, tenantPartitions, candidates));
                } catch (RuntimeException exception) {
                    log.warn(
                            "batch candidate preparation failed, skipping tenant this tick: tenantId={}, count={},"
                                    + " error={}",
                            tenantId,
                            tenantPartitions.size(),
                            SwallowedExceptionLogger.summary(exception));
                } finally {
                    BatchMdc.remove(StructuredLogField.TENANT_ID);
                }
            }
        } finally {
            DefaultResourceScheduler.closeTickCache();
        }
        return candidates;
    }

    private Map<String, List<JobPartitionEntity>> groupPartitionsByTenant(List<JobPartitionEntity> waitingPartitions) {
        Map<String, List<JobPartitionEntity>> grouped = new LinkedHashMap<>();
        for (JobPartitionEntity partition : waitingPartitions) {
            if (partition == null || EmptyValues.isBlank(partition.getTenantId())) {
                continue;
            }
            grouped.computeIfAbsent(partition.getTenantId(), ignored -> new ArrayList<>())
                    .add(partition);
        }
        return grouped;
    }

    private void collectTenantWaitingCandidates(
            String tenantId, List<JobPartitionEntity> tenantPartitions, List<WaitingDispatchCandidate> candidates) {
        Map<Long, JobTaskEntity> tasksByPartitionId = loadTasksByPartitionId(tenantId, tenantPartitions);
        Map<Long, JobInstanceEntity> instancesById = loadInstancesById(tenantId, tenantPartitions, tasksByPartitionId);
        for (JobPartitionEntity partition : tenantPartitions) {
            try {
                JobTaskEntity task = partition.getId() == null ? null : tasksByPartitionId.get(partition.getId());
                JobInstanceEntity jobInstance =
                        partition.getJobInstanceId() == null ? null : instancesById.get(partition.getJobInstanceId());
                WaitingDispatchCandidate candidate = buildCandidate(partition, task, jobInstance);
                if (candidate != null) {
                    candidates.add(candidate);
                }
            } catch (RuntimeException exception) {
                // 单个候选的资源评估失败（常见于 quota_runtime_state 的 @Version CAS 冲突）不应中断整批 tick，
                // 否则会出现"第一条 partition 撞 OLFE → 整轮 scheduled 任务被 ErrorHandler 捕获并抑制 → 后面几千条
                // WAITING 永远轮不到"的级联阻塞。跳过本条，下 tick 重新评估。
                log.warn(
                        "buildCandidate failed, skipping this tick's partition: tenantId={}, partitionId={}, error={}",
                        partition.getTenantId(),
                        partition.getId(),
                        SwallowedExceptionLogger.summary(exception));
            }
        }
    }

    private Map<Long, JobTaskEntity> loadTasksByPartitionId(
            String tenantId, List<JobPartitionEntity> tenantPartitions) {
        List<Long> partitionIds = tenantPartitions.stream()
                .map(JobPartitionEntity::getId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (EmptyValues.isEmpty(partitionIds)) {
            return Map.of();
        }
        List<JobTaskEntity> tasks = jobMappers.jobTaskMapper.selectByPartitionsAndSeq(tenantId, partitionIds, 1);
        if (EmptyValues.isEmpty(tasks)) {
            return Map.of();
        }
        Map<Long, JobTaskEntity> tasksByPartitionId = new HashMap<>(tasks.size());
        for (JobTaskEntity task : tasks) {
            if (task != null && task.getJobPartitionId() != null) {
                tasksByPartitionId.putIfAbsent(task.getJobPartitionId(), task);
            }
        }
        return tasksByPartitionId;
    }

    private Map<Long, JobInstanceEntity> loadInstancesById(
            String tenantId, List<JobPartitionEntity> tenantPartitions, Map<Long, JobTaskEntity> tasksByPartitionId) {
        List<Long> instanceIds = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (JobPartitionEntity partition : tenantPartitions) {
            JobTaskEntity task = partition.getId() == null ? null : tasksByPartitionId.get(partition.getId());
            if (task == null || !TaskStatus.CREATED.code().equals(task.getTaskStatus())) {
                continue;
            }
            Long instanceId = partition.getJobInstanceId();
            if (instanceId != null && seen.add(instanceId)) {
                instanceIds.add(instanceId);
            }
        }
        if (EmptyValues.isEmpty(instanceIds)) {
            return Map.of();
        }
        List<JobInstanceEntity> instances = jobMappers.jobInstanceMapper.selectByIds(tenantId, instanceIds);
        if (EmptyValues.isEmpty(instances)) {
            return Map.of();
        }
        Map<Long, JobInstanceEntity> instancesById = new HashMap<>(instances.size());
        for (JobInstanceEntity instance : instances) {
            if (instance != null && instance.getId() != null) {
                instancesById.putIfAbsent(instance.getId(), instance);
            }
        }
        return instancesById;
    }

    private List<JobPartitionEntity> selectWaitingCandidates(int batchSize) {
        WaitingPartitionScanCursor scanCursor = jobMappers.jobPartitionMapper.selectWaitingPartitionScanCursor();
        if (scanCursor == null) {
            throw new IllegalStateException("Waiting partition scan cursor is missing");
        }
        long cursor = scanCursor.lastPartitionId();
        long upperId = scanCursor.cycleUpperId();
        boolean dryRunPhase = scanCursor.dryRunPhase();
        if (upperId == 0) {
            upperId = jobMappers.jobPartitionMapper.selectLatestPartitionId();
            dryRunPhase = false;
            if (upperId == 0 && scanCursor.lastPartitionId() == 0 && scanCursor.cycleUpperId() == 0) {
                return List.of();
            }
        }
        List<JobPartitionEntity> waitingPartitions =
                upperId == 0 ? List.of() : selectWaitingPage(batchSize, cursor, upperId, dryRunPhase);
        if (EmptyValues.isEmpty(waitingPartitions) && !dryRunPhase && upperId > 0) {
            dryRunPhase = true;
            cursor = 0;
            waitingPartitions = selectWaitingPage(batchSize, cursor, upperId, true);
        }
        if (EmptyValues.isEmpty(waitingPartitions) && scanCursor.dryRunPhase()) {
            // 旧轮次已结束；同一 tick 开始下一轮，避免空跑延迟恢复。
            upperId = jobMappers.jobPartitionMapper.selectLatestPartitionId();
            cursor = 0;
            dryRunPhase = false;
            if (upperId > 0) {
                waitingPartitions = selectWaitingPage(batchSize, cursor, upperId, false);
                if (EmptyValues.isEmpty(waitingPartitions)) {
                    dryRunPhase = true;
                    waitingPartitions = selectWaitingPage(batchSize, cursor, upperId, true);
                }
            }
        }
        long lastId = EmptyValues.isEmpty(waitingPartitions)
                ? 0
                : waitingPartitions.getLast().getId();
        boolean phaseComplete = EmptyValues.isEmpty(waitingPartitions) || lastId >= upperId;
        boolean nextDryRunPhase = phaseComplete ? !dryRunPhase : dryRunPhase;
        long nextCursor = phaseComplete ? 0 : lastId;
        long nextUpperId = phaseComplete && dryRunPhase ? 0 : upperId;
        boolean cursorNeedsAdvance = scanCursor.lastPartitionId() != 0
                || scanCursor.cycleUpperId() != 0
                || EmptyValues.isNotEmpty(waitingPartitions);
        if (cursorNeedsAdvance
                && jobMappers.jobPartitionMapper.advanceWaitingPartitionScanCursor(
                                nextCursor, nextUpperId, nextDryRunPhase, scanCursor.version())
                        != 1) {
            log.debug("waiting partition scan cursor changed by another scheduler");
            return List.of();
        }
        return waitingPartitions;
    }

    private List<JobPartitionEntity> selectWaitingPage(int batchSize, long afterId, long upperId, boolean dryRun) {
        WaitingPartitionScanQuery query =
                new WaitingPartitionScanQuery(batchSize, PartitionStatus.WAITING.code(), afterId, upperId, dryRun);
        return jobMappers.jobPartitionMapper.selectWaitingPartitionsGlobalInCycle(query);
    }

    private WaitingDispatchCandidate buildCandidate(
            JobPartitionEntity partition, JobTaskEntity task, JobInstanceEntity jobInstance) {
        if (partition == null) {
            return null;
        }
        if (task == null || !TaskStatus.CREATED.code().equals(task.getTaskStatus())) {
            log.debug(
                    "skip partitionId={}: task missing or not CREATED (status={})",
                    partition.getId(),
                    task == null ? "null" : task.getTaskStatus());
            return null;
        }
        if (jobInstance == null) {
            log.debug("skip partitionId={}: job_instance missing", partition.getId());
            return null;
        }
        JobExecutionSnapshotSupport.FrozenJobResolution resolution =
                dispatcher.resolveJobDefinitionForPreview(jobInstance);
        if (resolution != null && resolution.isVersionMismatch()) {
            log.warn(
                    "skip partitionId={}: frozen parent workflow job snapshot version mismatch, refusing preview",
                    partition.getId());
            return null;
        }
        JobDefinitionView jobDefinition = resolution == null ? null : resolution.jobDefinition();
        ResourceSchedulingRequest schedulingRequest = buildRequest(jobInstance, partition, task, jobDefinition);
        ResourceSchedulingDecision decision = resourceScheduler.preview(schedulingRequest);
        if (!decision.isDispatchable()) {
            log.debug(
                    "skip partitionId={}: not dispatchable, reason={}, route={}",
                    partition.getId(),
                    decision.getReasonCode(),
                    decision.getRoute() == null ? "null" : decision.getRoute().getAvailable());
            return null;
        }
        return new WaitingDispatchCandidate(partition, task, jobInstance, decision);
    }

    /**
     * MDC 包装层：给 {@link #executeDispatch} 套上 tenantId / traceId / jobInstanceId 上下文， 事务边界由
     * executeDispatch 自己管。纯粹是 ThreadLocal MDC 操作，不做 DB 调用，因此本方法 <b>不挂
     * {@code @Transactional}</b>，避免在一个只做 MDC + 代理委派的方法上空开事务。
     */
    public void dispatchWaitingPartition(
            JobPartitionEntity partition,
            JobTaskEntity task,
            JobInstanceEntity jobInstance,
            ResourceSchedulingDecision decision) {
        boolean waitingDispatchContextIncomplete = partition == null
                || task == null
                || jobInstance == null
                || decision == null
                || !decision.isDispatchable();
        if (waitingDispatchContextIncomplete) {
            return;
        }
        BatchMdc.withTenantAndTrace(jobInstance.getTenantId(), jobInstance.getTraceId(), () -> {
            BatchMdc.put(
                    StructuredLogField.JOB_INSTANCE_ID,
                    jobInstance.getId() == null ? null : String.valueOf(jobInstance.getId()));
            try {
                dispatcher.executeDispatch(partition, task, jobInstance, decision);
            } finally {
                BatchMdc.remove(StructuredLogField.JOB_INSTANCE_ID);
            }
        });
    }

    static ResourceSchedulingRequest buildRequest(
            JobInstanceEntity jobInstance,
            JobPartitionEntity partition,
            JobTaskEntity task,
            JobDefinitionView jobDefinition) {
        ResourceSchedulingRequest request = new ResourceSchedulingRequest();
        request.setTenantId(jobInstance.getTenantId());
        request.setJobCode(jobInstance.getJobCode());
        Map<?, ?> inputSnapshot = parseInputSnapshot(partition);
        // workflow TASK 节点的 partition 由 SchedulePlanBuilder 按 sub-job 的 job_definition 填
        // input_snapshot.queueCode（如 DISPATCH 节点 → dispatch_queue），与 jobInstance.queue_code
        // （workflow 自己的 workflow_queue）不一致。优先用 partition input_snapshot 里写的 queueCode，
        // 否则 selector 按 workflow_queue 的 resource_tag=workflow 去找 DISPATCH worker，永远不会匹配到
        // capability_tags=[delivery] 的分发 worker → NO_AVAILABLE_WORKER 无限循环。
        String partitionQueueCode = inputField(inputSnapshot, "queueCode");
        request.setQueueCode(
                EmptyValues.isNotBlank(partitionQueueCode) ? partitionQueueCode : jobInstance.getQueueCode());
        request.setWorkerGroup(
                partition.getWorkerGroup() == null ? jobInstance.getWorkerGroup() : partition.getWorkerGroup());
        request.setWorkerType(task.getTaskType());
        request.setResourceProfile(inputField(inputSnapshot, "resourceProfile"));
        request.setDownstreamChannelCode(firstInputField(
                inputSnapshot, "downstreamChannelCode", "channelCode", "dispatchChannelCode", "targetChannelCode"));
        request.setRequiredCapability(
                Boolean.TRUE.equals(partition.getDryRun()) ? WorkerCapabilities.DRY_RUN_SAFE : null);
        request.setPriority(jobInstance.getPriority());
        request.setRequestedPartitionCount(1);
        request.setNewJobAdmission(JobInstanceStatus.WAITING.code().equals(jobInstance.getInstanceStatus()));
        request.setWaitingSince(partition.getUpdatedAt() == null ? partition.getCreatedAt() : partition.getUpdatedAt());
        // windowCode 同理：优先读 partition（sub-job 的 window），否则回退到 workflow 的 job_definition
        String partitionWindowCode = inputField(inputSnapshot, "windowCode");
        request.setWindowCode(
                EmptyValues.isNotBlank(partitionWindowCode)
                        ? partitionWindowCode
                        : (jobDefinition == null ? null : jobDefinition.windowCode()));
        return request;
    }

    private static String firstInputField(Map<?, ?> inputSnapshot, String... fields) {
        for (String field : fields) {
            String value = inputField(inputSnapshot, field);
            if (EmptyValues.isNotBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private static String inputField(Map<?, ?> inputSnapshot, String field) {
        Object value = inputSnapshot.get(field);
        return value == null ? null : String.valueOf(value);
    }

    /** 单次解析 partition.input_snapshot；空值或畸形 JSON 返回空 Map，不阻断调度。 */
    private static Map<?, ?> parseInputSnapshot(JobPartitionEntity partition) {
        if (partition == null || EmptyValues.isBlank(partition.getInputSnapshot())) {
            return Map.of();
        }
        try {
            Object parsed = JsonUtils.fromJson(partition.getInputSnapshot(), Object.class);
            if (parsed instanceof Map<?, ?> map) {
                return map;
            }
        } catch (IllegalArgumentException ignored) {
            SwallowedExceptionLogger.info(
                    WaitingPartitionDispatchScheduler.class, "catch:IllegalArgumentException", ignored);
        }
        return Map.of();
    }

    private record WaitingDispatchCandidate(
            JobPartitionEntity partition,
            JobTaskEntity task,
            JobInstanceEntity jobInstance,
            ResourceSchedulingDecision decision) {

        private long fairnessScore() {
            return decision == null || decision.getFairnessScore() == null ? 0L : decision.getFairnessScore();
        }

        private int priority() {
            return jobInstance == null || jobInstance.getPriority() == null ? 5 : jobInstance.getPriority();
        }

        private boolean dryRun() {
            return jobInstance != null && Boolean.TRUE.equals(jobInstance.getDryRun());
        }

        private long partitionId() {
            return partition == null || partition.getId() == null ? Long.MAX_VALUE : partition.getId();
        }
    }
}
