package io.github.pinpols.batch.orchestrator.infrastructure.file;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.dto.LaunchRequest;
import io.github.pinpols.batch.common.dto.LaunchResponse;
import io.github.pinpols.batch.common.enums.TriggerRequestStatus;
import io.github.pinpols.batch.common.enums.TriggerType;
import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.persistence.entity.TriggerRequestEntity;
import io.github.pinpols.batch.common.persistence.entity.WorkflowRunEntity;
import io.github.pinpols.batch.common.rls.RlsTenantContextHolder;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.common.utils.IdGenerator;
import io.github.pinpols.batch.orchestrator.application.service.workflow.WorkflowRunLaunchService;
import io.github.pinpols.batch.orchestrator.domain.entity.BatchDayInstanceEntity;
import io.github.pinpols.batch.orchestrator.domain.param.ExpectedWorkOccurrenceInsertIfAbsentParam;
import io.github.pinpols.batch.orchestrator.domain.param.ExpectedWorkOccurrenceTransitionStatusByGenerationParam;
import io.github.pinpols.batch.orchestrator.domain.view.WorkflowDefinitionView;
import io.github.pinpols.batch.orchestrator.infrastructure.file.BundleArrivalIdentityPolicy.BundleLaunchCandidate;
import io.github.pinpols.batch.orchestrator.mapper.BatchDayInstanceMapper;
import io.github.pinpols.batch.orchestrator.mapper.ExpectedWorkOccurrenceMapper;
import io.github.pinpols.batch.orchestrator.mapper.TriggerRequestMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowDefinitionMapper;
import io.github.pinpols.batch.orchestrator.mapper.WorkflowRunMapper;

/**
 * ADR-046:到达组满足条件(TRIGGERED)→ 若该组是文件束(成员 file_record 的 metadata 带 {@code bundleWorkflowCode})→ 据 {@code
 * bundleWorkflowCode} 解析已启用 Workflow 并按其日历发起根运行。
 *
 * <p>束 launch 把组内 N 个文件作为 {@code params.bundleFiles=[{sourceFileId, templateCode?, targetRef?}]} 传给
 * orchestrator,由 {@code DefaultSchedulePlanBuilder} 展成 N 个异构 partition;必填绑定字段按束类型(绑定 profile)校验:导入须
 * sourceFileId+templateCode(目标表从模板推),分发须 sourceFileId+targetRef(下游渠道 channel_code)。本类按 file_record
 * metadata 里出现的键 emit 一个超集(templateCode 取 {@code bundleTemplateCode}、targetRef 取 {@code
 * bundleTargetRef}),具体保留/丢弃交 orchestrator 的 类型化 extract,故本类对绑定 profile 不感知。
 *
 * <p>导出束(manifest-only):导出无输入数据文件,由 scanner 把导出清单本身登记为一条自完整 trigger 记录,其 {@code
 * metadata.bundleExportTemplates} 携带导出模板列表;本类据此一个声明展成 N 项 {@code {templateCode}} (无 sourceFileId)。
 *
 * <p><b>边界与安全</b>:仅对带 {@code bundleWorkflowCode} 的组发(普通到达组 per-file 默认不变);launch 失败向上抛,由到达组调度保持
 * retryable,避免先标记 TRIGGERED 后丢触发;幂等靠确定性 {@code requestId}(同组同 bizDate → 同 requestId → {@code
 * trigger_request} UNIQUE 兜重复发射)。
 *
 * <p>抽成独立 {@link Component} 而非内联进 {@code FileGovernanceScheduler}:通过 {@link ObjectProvider} 懒取
 * Workflow 根运行入口，避免依赖环。
 */
@Slf4j
@Component
public class BundleArrivalLauncher {

    private final ObjectProvider<WorkflowRunLaunchService> workflowRunLaunchServiceProvider;
    private final TriggerRequestMapper triggerRequestMapper;
    private final ExpectedWorkOccurrenceMapper expectedWorkOccurrenceMapper;
    private final BatchDayInstanceMapper batchDayInstanceMapper;
    private final WorkflowDefinitionMapper workflowDefinitionMapper;
    private final WorkflowRunMapper workflowRunMapper;
    private final PlatformTransactionManager transactionManager;

    public BundleArrivalLauncher(
            ObjectProvider<WorkflowRunLaunchService> workflowRunLaunchServiceProvider,
            TriggerRequestMapper triggerRequestMapper,
            ExpectedWorkOccurrenceMapper expectedWorkOccurrenceMapper,
            BatchDayInstanceMapper batchDayInstanceMapper,
            WorkflowDefinitionMapper workflowDefinitionMapper,
            WorkflowRunMapper workflowRunMapper,
            PlatformTransactionManager transactionManager) {
        this.workflowRunLaunchServiceProvider = workflowRunLaunchServiceProvider;
        this.triggerRequestMapper = triggerRequestMapper;
        this.expectedWorkOccurrenceMapper = expectedWorkOccurrenceMapper;
        this.batchDayInstanceMapper = batchDayInstanceMapper;
        this.workflowDefinitionMapper = workflowDefinitionMapper;
        this.workflowRunMapper = workflowRunMapper;
        this.transactionManager = transactionManager;
    }

    public enum LaunchOutcome {
        NOT_BUNDLE,
        LAUNCHED,
        WAITING,
        REJECTED
    }

    /** 到达组文件束启动回执：记录状态、确定性 triggerRequestId、已落库 workflowRunId 与等待/拒绝原因。 */
    public record LaunchReceipt(LaunchOutcome outcome, String triggerRequestId, Long workflowRunId, String reason) {

        public static LaunchReceipt notBundle() {
            return new LaunchReceipt(LaunchOutcome.NOT_BUNDLE, null, null, null);
        }
    }

    /** 到达组满足条件时调用;非束组(无 bundleWorkflowCode)直接返回,不发 launch。 */
    public LaunchOutcome launchIfBundle(
            String tenantId, String fileGroupCode, List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles) {
        return launchIfBundleWithReceipt(tenantId, fileGroupCode, groupFiles).outcome();
    }

    /** 到达组满足条件或人工立即触发时调用，返回包含请求与运行回执的幂等结果。 */
    public LaunchReceipt launchIfBundleWithReceipt(
            String tenantId, String fileGroupCode, List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles) {
        if (EmptyValues.isEmpty(groupFiles) || !EmptyValues.hasText(tenantId)) {
            return LaunchReceipt.notBundle();
        }
        return RlsTenantContextHolder.runWithTenant(
                tenantId, () -> launchIfBundleForTenant(tenantId, fileGroupCode, groupFiles));
    }

    /** 只读查询已持久化的文件束启动回执（不插入 trigger_request、不发起新运行），用于终态幂等查询。 */
    public LaunchReceipt findPersistedReceipt(
            String tenantId, String fileGroupCode, List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles) {
        if (EmptyValues.isEmpty(groupFiles) || !EmptyValues.hasText(tenantId)) {
            return LaunchReceipt.notBundle();
        }
        return RlsTenantContextHolder.runWithTenant(
                tenantId, () -> findPersistedReceiptForTenant(tenantId, fileGroupCode, groupFiles));
    }

    private LaunchReceipt findPersistedReceiptForTenant(
            String tenantId, String fileGroupCode, List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles) {
        BundleLaunchCandidate candidate =
                BundleArrivalIdentityPolicy.collectCandidate(tenantId, fileGroupCode, groupFiles);
        if (candidate.bundleWorkflowCode() == null || candidate.bizDate() == null) {
            return LaunchReceipt.notBundle();
        }
        WorkflowDefinitionView workflow = workflowDefinitionMapper.selectFirstByTenantAndCodeAndEnabled(
                tenantId, candidate.bundleWorkflowCode(), true);
        if (workflow == null || workflow.id() == null) {
            return null;
        }
        String requestId = BundleArrivalIdentityPolicy.deliveryRequestId(
                tenantId, workflow.id(), fileGroupCode, candidate.bizDate());
        return persistedReceipt(tenantId, requestId);
    }

    private LaunchReceipt launchIfBundleForTenant(
            String tenantId, String fileGroupCode, List<FileGovernanceArrivalViews.ArrivalCandidateView> groupFiles) {
        BundleLaunchCandidate candidate =
                BundleArrivalIdentityPolicy.collectCandidate(tenantId, fileGroupCode, groupFiles);
        if (candidate.bundleWorkflowCode() == null) {
            return LaunchReceipt.notBundle(); // 普通到达组,不是文件束
        }
        BundleArrivalIdentityPolicy.validateCandidate(tenantId, fileGroupCode, candidate);
        return launchCandidate(tenantId, fileGroupCode, candidate);
    }

    private LaunchReceipt launchCandidate(String tenantId, String fileGroupCode, BundleLaunchCandidate candidate) {
        WorkflowDefinitionView workflow = workflowDefinitionMapper.selectFirstByTenantAndCodeAndEnabled(
                tenantId, candidate.bundleWorkflowCode(), true);
        if (workflow == null || workflow.id() == null) {
            throw new IllegalStateException("bundle target has no enabled managed Workflow: tenantId="
                    + tenantId
                    + ", workflowCode="
                    + candidate.bundleWorkflowCode());
        }
        String calendarCode = workflow.calendarCode();
        if (!EmptyValues.hasText(calendarCode)) {
            throw new IllegalStateException("bundle target Workflow has no business calendar: tenantId="
                    + tenantId
                    + ", workflowCode="
                    + candidate.bundleWorkflowCode());
        }
        if (!registerArrivalOccurrence(tenantId, calendarCode, workflow.id(), fileGroupCode, candidate.bizDate())) {
            log.warn(
                    "reject late bundle arrival for terminal batch day: tenantId={}, calendarCode={},"
                            + " bizDate={}, fileGroupCode={}",
                    LogSanitizer.value(tenantId),
                    LogSanitizer.value(calendarCode),
                    candidate.bizDate(),
                    LogSanitizer.value(fileGroupCode));
            return new LaunchReceipt(LaunchOutcome.REJECTED, null, null, "TERMINAL_BATCH_DAY");
        }
        // 确定性 requestId:同组同 bizDate 只 launch 一次(trigger_request UNIQUE 回退)
        String requestId = BundleArrivalIdentityPolicy.deliveryRequestId(
                tenantId, workflow.id(), fileGroupCode, candidate.bizDate());
        LaunchReceipt existingReceipt = persistedReceipt(tenantId, requestId);
        if (existingReceipt != null) {
            markExpectedWorkSatisfied(
                    tenantId, workflow, fileGroupCode, candidate, requestId, existingReceipt.outcome());
            return existingReceipt;
        }
        String traceId = IdGenerator.newTraceId();
        // 与同仓库其它内部 launcher(ChildJobLaunchSupport / DefaultCompensationService /
        // BatchDaySettleScheduler)保持一致:先把 trigger_request 落成 ACCEPTED,DefaultLaunchService 才能接受
        // 这个 requestId —— 否则 load() 按 requestId 查不到行直接抛 error.trigger.request_not_found,到达组每轮
        // sweep 重试、束永不 launch。insertIfAbsent 的 (tenant_id, request_id) 冲突忽略即幂等回退。
        TriggerRequestEntity triggerRequest = new TriggerRequestEntity();
        triggerRequest.setTenantId(tenantId);
        triggerRequest.setRequestId(requestId);
        triggerRequest.setTriggerType(TriggerType.EVENT.code());
        triggerRequest.setWorkflowDefinitionId(workflow.id());
        triggerRequest.setBizDate(candidate.bizDate());
        triggerRequest.setDedupKey(tenantId + ":" + requestId);
        triggerRequest.setRequestStatus(TriggerRequestStatus.ACCEPTED.code());
        triggerRequest.setTraceId(traceId);
        triggerRequestMapper.insertIfAbsent(triggerRequest);

        // 并发扫描可能已推进同一请求;等待载荷由批次日恢复流程负责,不能再次登记。
        existingReceipt = persistedReceipt(tenantId, requestId);
        if (existingReceipt != null) {
            return existingReceipt;
        }

        LaunchRequest request = LaunchRequest.builder()
                .tenantId(tenantId)
                .workflowDefinitionId(workflow.id())
                .bizDate(candidate.bizDate())
                .triggerType(TriggerType.EVENT)
                .requestId(requestId)
                .traceId(traceId)
                .params(Map.of("bundleFiles", candidate.bundleFiles()))
                .build();
        LaunchResponse response = workflowRunLaunchServiceProvider.getObject().launch(request);
        LaunchReceipt receipt = persistedReceipt(tenantId, requestId);
        if (receipt == null && response != null && EmptyValues.hasText(response.instanceNo())) {
            receipt = new LaunchReceipt(
                    LaunchOutcome.LAUNCHED, requestId, tryParseWorkflowRunId(response.instanceNo()), null);
        }
        if (receipt == null) {
            throw new IllegalStateException("bundle launch returned no instance or durable outcome");
        }
        markExpectedWorkSatisfied(tenantId, workflow, fileGroupCode, candidate, requestId, receipt.outcome());
        log.info(
                "bundle arrival outcome={}: tenantId={}, fileGroupCode={}, workflowCode={}, fileCount={},"
                        + " bizDate={}, requestId={}, workflowRunId={}",
                receipt.outcome(),
                LogSanitizer.value(tenantId),
                LogSanitizer.value(fileGroupCode),
                LogSanitizer.value(candidate.bundleWorkflowCode()),
                candidate.bundleFiles().size(),
                candidate.bizDate(),
                LogSanitizer.value(requestId),
                receipt.workflowRunId());
        return receipt;
    }

    private boolean registerArrivalOccurrence(
            String tenantId, String calendarCode, Long workflowDefinitionId, String fileGroupCode, LocalDate bizDate) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        Boolean registered = transaction.execute(status -> {
            expectedWorkOccurrenceMapper.setTenantContext(tenantId);
            batchDayInstanceMapper.acquireSettlementFenceShared(tenantId, calendarCode, bizDate);
            BatchDayInstanceEntity batchDay =
                    batchDayInstanceMapper.selectByTenantCalendarBizDate(tenantId, calendarCode, bizDate);
            if (isTerminal(batchDay)) {
                return false;
            }
            ExpectedWorkOccurrenceInsertIfAbsentParam expectedWorkOccurrenceInsertIfAbsentParam =
                    ExpectedWorkOccurrenceInsertIfAbsentParam.builder()
                            .tenantId(tenantId)
                            .calendarCode(calendarCode)
                            .bizDate(bizDate)
                            .workflowDefinitionId(workflowDefinitionId)
                            .sourceType("FILE_GROUP")
                            .sourceKey(fileGroupCode)
                            .expectedAt(BatchDateTimeSupport.utcNow())
                            .dueAt(null)
                            .build();
            expectedWorkOccurrenceMapper.insertIfAbsent(expectedWorkOccurrenceInsertIfAbsentParam);
            ExpectedWorkOccurrenceTransitionStatusByGenerationParam
                    expectedWorkOccurrenceTransitionStatusByGenerationParam =
                            ExpectedWorkOccurrenceTransitionStatusByGenerationParam.builder()
                                    .tenantId(tenantId)
                                    .calendarCode(calendarCode)
                                    .workflowDefinitionId(workflowDefinitionId)
                                    .sourceType("FILE_GROUP")
                                    .sourceKey(fileGroupCode)
                                    .bizDate(bizDate)
                                    .generation(null)
                                    .expectedStatus("EXPECTED")
                                    .newStatus("ARRIVED")
                                    .triggerRequestId(null)
                                    .build();
            expectedWorkOccurrenceMapper.transitionStatus(expectedWorkOccurrenceTransitionStatusByGenerationParam);
            return true;
        });
        return Boolean.TRUE.equals(registered);
    }

    private static boolean isTerminal(BatchDayInstanceEntity batchDay) {
        return batchDay != null && BundleArrivalIdentityPolicy.isTerminalBatchDayStatus(batchDay.dayStatus());
    }

    private void markExpectedWorkSatisfied(
            String tenantId,
            WorkflowDefinitionView workflow,
            String fileGroupCode,
            BundleLaunchCandidate candidate,
            String requestId,
            LaunchOutcome outcome) {
        String calendarCode = workflow.calendarCode();
        Long workflowDefinitionId = workflow.id();
        boolean bundleLaunchNeedsNoCalendarRegistration = !EmptyValues.hasText(calendarCode)
                || (outcome != LaunchOutcome.LAUNCHED && outcome != LaunchOutcome.WAITING);
        if (bundleLaunchNeedsNoCalendarRegistration) {
            return;
        }
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            expectedWorkOccurrenceMapper.setTenantContext(tenantId);
            ExpectedWorkOccurrenceTransitionStatusByGenerationParam
                    expectedWorkOccurrenceTransitionStatusByGenerationParam2 =
                            ExpectedWorkOccurrenceTransitionStatusByGenerationParam.builder()
                                    .tenantId(tenantId)
                                    .calendarCode(calendarCode)
                                    .workflowDefinitionId(workflowDefinitionId)
                                    .sourceType("FILE_GROUP")
                                    .sourceKey(fileGroupCode)
                                    .bizDate(candidate.bizDate())
                                    .generation(null)
                                    .expectedStatus("ARRIVED")
                                    .newStatus("SATISFIED")
                                    .triggerRequestId(requestId)
                                    .build();
            expectedWorkOccurrenceMapper.transitionStatus(expectedWorkOccurrenceTransitionStatusByGenerationParam2);
        });
    }

    private LaunchReceipt persistedReceipt(String tenantId, String requestId) {
        TriggerRequestEntity existing = triggerRequestMapper.selectByTenantAndRequestId(tenantId, requestId);
        if (existing == null) {
            return null;
        }
        LaunchOutcome outcome = BundleArrivalIdentityPolicy.mapPersistedTriggerStatus(existing.getRequestStatus());
        if (outcome == null) {
            return null;
        }
        return switch (outcome) {
            case WAITING -> new LaunchReceipt(LaunchOutcome.WAITING, requestId, null, "BUNDLE_LAUNCH_WAITING");
            case LAUNCHED -> {
                Long workflowRunId = resolveWorkflowRunId(tenantId, existing.getId());
                yield new LaunchReceipt(LaunchOutcome.LAUNCHED, requestId, workflowRunId, null);
            }
            case REJECTED ->
                new LaunchReceipt(
                        LaunchOutcome.REJECTED, requestId, null, "TRIGGER_REQUEST_" + existing.getRequestStatus());
            case NOT_BUNDLE -> LaunchReceipt.notBundle();
        };
    }

    private Long resolveWorkflowRunId(String tenantId, Long triggerRequestDbId) {
        if (workflowRunMapper == null || triggerRequestDbId == null) {
            return null;
        }
        WorkflowRunEntity run = workflowRunMapper.selectByTenantAndTriggerRequestId(tenantId, triggerRequestDbId);
        return run == null ? null : run.getId();
    }

    private static Long tryParseWorkflowRunId(String instanceNo) {
        if (!EmptyValues.hasText(instanceNo)) {
            return null;
        }
        try {
            return Long.parseLong(instanceNo.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
