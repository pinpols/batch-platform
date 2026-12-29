package io.github.pinpols.batch.orchestrator.infrastructure.scheduler;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.enums.JobInstanceStatus;
import io.github.pinpols.batch.common.enums.PartitionStatus;
import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.enums.TaskStatus;
import io.github.pinpols.batch.common.enums.WorkflowRunStatus;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.orchestrator.application.engine.OutboxEventKeyGenerator;
import io.github.pinpols.batch.orchestrator.application.engine.TaskDispatchOutboxService;
import io.github.pinpols.batch.orchestrator.application.ratelimit.RateLimitAction;
import io.github.pinpols.batch.orchestrator.application.ratelimit.TenantActionRateLimiter;
import io.github.pinpols.batch.orchestrator.application.scheduler.ResourceScheduler;
import io.github.pinpols.batch.orchestrator.application.service.task.OrchestratorJobMappers;
import io.github.pinpols.batch.orchestrator.application.service.task.PartitionLifecycleService;
import io.github.pinpols.batch.orchestrator.application.service.workflow.JobExecutionSnapshotSupport;
import io.github.pinpols.batch.orchestrator.application.service.workflow.OrchestratorWorkflowMappers;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunExecutionSnapshot;
import io.github.pinpols.batch.orchestrator.domain.entity.JobInstanceEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobPartitionEntity;
import io.github.pinpols.batch.orchestrator.domain.entity.JobTaskEntity;
import io.github.pinpols.batch.orchestrator.domain.param.MarkInstanceRunningParam;
import io.github.pinpols.batch.orchestrator.domain.param.WorkflowRunMarkRunningParam;
import io.github.pinpols.batch.orchestrator.domain.scheduling.ResourceSchedulingDecision;
import io.github.pinpols.batch.orchestrator.domain.scheduling.ResourceSchedulingRequest;
import io.github.pinpols.batch.orchestrator.domain.view.JobDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorConfigCacheService;

/**
 * WAITING 分片派发的原子写入单元。
 *
 * <p>派发前的资源判断可以在调度器中批量完成；一旦决定释放，分片/任务状态、outbox 和上层运行状态必须一起提交。
 * 这个协作者将该边界显式化，避免调度器通过自身代理间接获得事务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
class WaitingPartitionDispatcher {

    private final OrchestratorJobMappers jobMappers;
    private final OrchestratorWorkflowMappers workflowMappers;
    private final TaskDispatchOutboxService taskDispatchOutboxService;
    private final PartitionLifecycleService partitionLifecycleService;
    private final TenantActionRateLimiter tenantActionRateLimiter;
    private final OrchestratorConfigCacheService configCacheService;
    private final ResourceScheduler resourceScheduler;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void executeDispatch(
            JobPartitionEntity partition,
            JobTaskEntity task,
            JobInstanceEntity jobInstance,
            ResourceSchedulingDecision decision) {
        jobMappers.jobInstanceMapper.acquireInstanceAdvisoryLock(jobInstance.getTenantId(), jobInstance.getId());
        WorkflowRunEntity lockedParentRun = lockDispatchableParentWorkflow(jobInstance);
        if (lockedParentRun == DISPATCH_BLOCKED_SENTINEL) {
            return;
        }
        JobInstanceEntity currentInstance =
                jobMappers.jobInstanceMapper.selectById(jobInstance.getTenantId(), jobInstance.getId());
        if (!isDispatchableParent(currentInstance)) {
            return;
        }
        if (!tenantActionRateLimiter.tryConsume(currentInstance.getTenantId(), RateLimitAction.DISPATCH_RELEASE)) {
            return;
        }
        JobExecutionSnapshotSupport.FrozenJobResolution resolution =
                resolveJobDefinition(currentInstance, lockedParentRun);
        if (resolution.isVersionMismatch()) {
            return;
        }
        ResourceSchedulingRequest request = WaitingPartitionDispatchScheduler.buildRequest(
                currentInstance, partition, task, resolution.jobDefinition());
        // 使用事务内的最新父状态，只为尚未活跃的 Job 占 Job 槽位；准入锁持有到本次写入提交。
        ResourceSchedulingDecision admission = resourceScheduler.schedule(request);
        if (!admission.isDispatchable()) {
            return;
        }
        if (!partitionLifecycleService.releaseForDispatch(
                partition, task, PartitionStatus.WAITING.code(), TaskStatus.CREATED.code())) {
            return;
        }
        publishDispatchAndAdvanceParents(currentInstance, task, partition);
        log.info(
                "waiting partition released: tenantId={}, partitionId={}, taskId={}, fairnessScore={},"
                        + " tenantWeight={}, queueWeight={}",
                partition.getTenantId(),
                partition.getId(),
                task.getId(),
                decision.getFairnessScore(),
                decision.getTenantWeight(),
                decision.getQueueWeight());
    }

    private void publishDispatchAndAdvanceParents(
            JobInstanceEntity currentInstance, JobTaskEntity task, JobPartitionEntity partition) {
        taskDispatchOutboxService.writeDispatchEvent(
                currentInstance,
                task,
                partition,
                currentInstance.getTraceId(),
                OutboxEventKeyGenerator.forDispatch(task.getTenantId(), task.getId()));
        advanceJobInstance(currentInstance);
        advanceWorkflowRun(currentInstance);
    }

    private static final WorkflowRunEntity DISPATCH_BLOCKED_SENTINEL = new WorkflowRunEntity();

    private WorkflowRunEntity lockDispatchableParentWorkflow(JobInstanceEntity jobInstance) {
        WorkflowRunEntity parentRun = workflowMappers.workflowRunMapper.selectByNodeJobInstanceId(
                jobInstance.getTenantId(), jobInstance.getId());
        if (parentRun != null) {
            // 与任务回报保持实例锁在前、Workflow 行锁在后的顺序，并与暂停提交串行化。
            WorkflowRunEntity lockedRun = workflowMappers.workflowRunMapper.selectByTenantAndIdForUpdate(
                    jobInstance.getTenantId(), parentRun.getId());
            if (lockedRun == null
                    || !(WorkflowRunStatus.CREATED.code().equals(lockedRun.getRunStatus())
                            || WorkflowRunStatus.RUNNING.code().equals(lockedRun.getRunStatus()))) {
                return DISPATCH_BLOCKED_SENTINEL;
            }
            return lockedRun;
        }
        return null;
    }

    /** 供等待分片预览阶段复用：显式区分无快照、命中冻结快照与版本不匹配，版本不匹配时拒绝预览与派发。 */
    JobExecutionSnapshotSupport.FrozenJobResolution resolveJobDefinitionForPreview(JobInstanceEntity instance) {
        if (instance == null) {
            return JobExecutionSnapshotSupport.FrozenJobResolution.noFrozenSnapshot();
        }
        WorkflowRunEntity parentRun =
                workflowMappers.workflowRunMapper.selectByNodeJobInstanceId(instance.getTenantId(), instance.getId());
        return resolveJobDefinition(instance, parentRun);
    }

    /**
     * 优先从父工作流启动期冻结的 execution_snapshot 中匹配当前实例对应的作业版本快照，
     * 避免等待分片重派时读到中途修改或已停用的最新定义而破坏窗口/路由冻结语义。
     * 若父工作流已存在冻结快照却未命中对应版本，严禁回退读取最新定义，并直接返回不匹配状态以拒绝派发。
     */
    private JobExecutionSnapshotSupport.FrozenJobResolution resolveJobDefinition(
            JobInstanceEntity instance, WorkflowRunEntity parentRun) {
        JobExecutionSnapshotSupport.FrozenJobResolution resolution = JobExecutionSnapshotSupport.resolveFrozenJob(
                parentRun, instance.getJobDefinitionId(), instance.getJobCode(), instance.getJobDefinitionVersion());
        if (resolution.isVersionMismatch()) {
            log.warn(
                    "frozen job definition snapshot mismatch for waiting partition; refusing dispatch and fallback:"
                            + " tenantId={}, workflowRunId={}, jobInstanceId={}, jobCode={}, jobDefinitionVersion={}",
                    instance.getTenantId(),
                    parentRun.getId(),
                    instance.getId(),
                    instance.getJobCode(),
                    instance.getJobDefinitionVersion());
            return resolution;
        }
        if (resolution.isMatched()) {
            return resolution;
        }
        JobDefinitionView fallback =
                configCacheService.findEnabledJobDefinition(instance.getTenantId(), instance.getJobCode());
        return new JobExecutionSnapshotSupport.FrozenJobResolution(
                JobExecutionSnapshotSupport.FrozenJobMatchStatus.NO_FROZEN_SNAPSHOT, fallback);
    }

    static JobDefinitionView findFrozenJobDefinition(JobInstanceEntity instance, WorkflowRunEntity parentRun) {
        if (instance == null || parentRun == null) {
            return null;
        }
        WorkflowRunExecutionSnapshot snapshot = JobExecutionSnapshotSupport.parseWorkflowRunSnapshot(parentRun);
        return JobExecutionSnapshotSupport.findFrozenJob(
                snapshot, instance.getJobDefinitionId(), instance.getJobCode(), instance.getJobDefinitionVersion());
    }

    /**
     * 调度器传入的是事务外快照；真正释放前只接受数据库当前仍处于 WAITING/RUNNING 的父实例。
     * 这样既避免同一实例第二个分片继续按旧 WAITING 快照重复占全局槽位，也不会为已经取消的实例复活任务。
     */
    private boolean isDispatchableParent(JobInstanceEntity jobInstance) {
        if (jobInstance == null) {
            return false;
        }
        return JobInstanceStatus.WAITING.code().equals(jobInstance.getInstanceStatus())
                || JobInstanceStatus.RUNNING.code().equals(jobInstance.getInstanceStatus());
    }

    private void advanceJobInstance(JobInstanceEntity jobInstance) {
        if (!JobInstanceStatus.WAITING.code().equals(jobInstance.getInstanceStatus())) {
            return;
        }
        int updated = jobMappers.jobInstanceMapper.markRunning(MarkInstanceRunningParam.builder()
                .tenantId(jobInstance.getTenantId())
                .id(jobInstance.getId())
                .bizDate(jobInstance.getBizDate())
                .instanceStatus(JobInstanceStatus.RUNNING.code())
                .expectedPartitionCount(jobInstance.getExpectedPartitionCount())
                .startedAt(BatchDateTimeSupport.utcNow())
                .expectedVersion(jobInstance.getVersion())
                .build());
        if (updated <= 0) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.job.instance_launch_conflict");
        }
        jobInstance.setVersion((jobInstance.getVersion() == null ? 0L : jobInstance.getVersion()) + 1);
    }

    private void advanceWorkflowRun(JobInstanceEntity jobInstance) {
        WorkflowRunEntity workflowRun = workflowMappers.workflowRunMapper.selectByRelatedJobInstanceId(
                jobInstance.getTenantId(), jobInstance.getId());
        if (workflowRun == null || !WorkflowRunStatus.CREATED.code().equals(workflowRun.getRunStatus())) {
            return;
        }
        WorkflowRunMarkRunningParam workflowRunMarkRunningParam = WorkflowRunMarkRunningParam.builder()
                .tenantId(workflowRun.getTenantId())
                .id(workflowRun.getId())
                .runStatus(WorkflowRunStatus.RUNNING.code())
                .currentNodeCode(workflowRun.getCurrentNodeCode())
                .startedAt(BatchDateTimeSupport.utcNow())
                .build();
        workflowMappers.workflowRunMapper.markRunning(workflowRunMarkRunningParam);
    }
}
