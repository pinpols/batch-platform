package io.github.pinpols.batch.worker.dispatchs.stage;

import java.util.Map;

import io.github.pinpols.batch.common.enums.FileReceiptStatus;
import io.github.pinpols.batch.worker.core.infrastructure.PipelineRuntimeKeys;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformRuntimeValues;
import io.github.pinpols.batch.worker.dispatchs.domain.DispatchJobContext;
import io.github.pinpols.batch.worker.dispatchs.domain.DispatchPayload;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.DispatchRuntimeKeys;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.FileDispatchRepository;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.channel.DispatchChannelGateway;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.channel.DispatchCommand;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.channel.DispatchManifestRef;
import io.github.pinpols.batch.worker.dispatchs.infrastructure.channel.DispatchResult;

/**
 * Dispatch 链路两条 step（{@link DeliverDispatchStep} / {@link RetryDispatchStep}）共用的"执行 dispatch →
 * 把识别码回写到 context → markSent / markFailed"骨架。
 *
 * <p>差异点（dry-run 处理、record insert vs increment、next-stage 跳转）保留在各 step 自己里，本 helper 只承担两侧严格一致的那段
 * ~60 行重复：构造 DispatchCommand → 调 gateway → context 写回 externalRequestId / receiptCode /
 * receiptStatus → 根据 success 调 markSent 或 markFailed。
 */
final class DispatchInvocationSupport {

    private DispatchInvocationSupport() {}

    /** 派发结果状态机：根据 ACK / 待回执 / 未确认推导出 receiptStatus 字符串。 */
    static String receiptStatusOf(DispatchResult dispatchResult) {
        if (dispatchResult.acknowledged()) {
            return FileReceiptStatus.SUCCESS.code();
        }
        return dispatchResult.receiptPending() ? FileReceiptStatus.PENDING.code() : FileReceiptStatus.NONE.code();
    }

    /**
     * 执行真实派发：构造 DispatchCommand 调 gateway，把 externalRequestId / receiptCode / receiptStatus 写回
     * context。dry-run 场景由调用方在任何持久化之前短路，不进入本方法。
     *
     * @return gateway 返回的派发结果
     */
    static DispatchResult invokeAndRecordIdentifiers(
            DispatchChannelGateway gateway,
            DispatchJobContext context,
            Map<String, Object> fileRecord,
            Map<String, Object> channelConfig,
            DispatchPayload dispatchPayload) {
        String tenantId = context.getTenantId();
        Object traceId = context.getAttributes().get(PipelineRuntimeKeys.TRACE_ID);
        String traceIdText = String.valueOf(traceId);
        DispatchCommand dispatchCommand =
                new DispatchCommand(tenantId, traceIdText, fileRecord, channelConfig, dispatchPayload);
        DispatchResult dispatchResult = gateway.dispatch(dispatchCommand);
        propagateIdentifiers(context, dispatchResult);
        return dispatchResult;
    }

    /** 把 DispatchResult 内的识别码与状态写到 context.attributes，供后续 step 与 receipt watcher 使用。 */
    static void propagateIdentifiers(DispatchJobContext context, DispatchResult dispatchResult) {
        Map<String, Object> attrs = context.getAttributes();
        attrs.put(DispatchRuntimeKeys.DISPATCH_RESULT, dispatchResult);
        attrs.put(DispatchRuntimeKeys.EXTERNAL_REQUEST_ID, dispatchResult.externalRequestId());
        attrs.put(DispatchRuntimeKeys.RECEIPT_CODE, dispatchResult.receiptCode());
        attrs.put(DispatchRuntimeKeys.RECEIPT_STATUS, receiptStatusOf(dispatchResult));
        DispatchManifestRef manifestRef = dispatchResult.manifestRef();
        if (manifestRef != null) {
            manifestRef.putAttributes(attrs);
        }
    }

    private static Long pipelineInstanceIdOf(DispatchJobContext context) {
        if (context == null || context.getAttributes() == null) {
            return null;
        }
        return PlatformRuntimeValues.toLong(context.getAttributes().get(PipelineRuntimeKeys.PIPELINE_INSTANCE_ID));
    }

    /** 投递成功时统一 markSent；返回受影响行数（≤0 表示无对应 dispatch 记录或已被新一轮重放接管）。 */
    static int markSent(
            FileDispatchRepository repository,
            DispatchJobContext context,
            Long fileId,
            DispatchPayload dispatchPayload,
            DispatchResult dispatchResult) {
        Long pipelineInstanceId = pipelineInstanceIdOf(context);
        if (pipelineInstanceId != null) {
            FileDispatchRepository.DispatchAttemptTarget target = new FileDispatchRepository.DispatchAttemptTarget(
                    context.getTenantId(), fileId, dispatchPayload.channelCode(), pipelineInstanceId);
            return repository.markSent(
                    target,
                    dispatchResult.externalRequestId(),
                    dispatchResult.receiptCode(),
                    receiptStatusOf(dispatchResult));
        }
        return repository.markSent(
                context.getTenantId(),
                fileId,
                dispatchPayload.channelCode(),
                dispatchResult.externalRequestId(),
                dispatchResult.receiptCode(),
                receiptStatusOf(dispatchResult));
    }

    static int beginAttempt(
            FileDispatchRepository repository, DispatchJobContext context, Long fileId, String channelCode) {
        Long pipelineInstanceId = pipelineInstanceIdOf(context);
        if (pipelineInstanceId != null) {
            FileDispatchRepository.DispatchAttemptTarget target = new FileDispatchRepository.DispatchAttemptTarget(
                    context.getTenantId(), fileId, channelCode, pipelineInstanceId);
            return repository.beginAttempt(target);
        }
        return repository.beginAttempt(context.getTenantId(), fileId, channelCode);
    }

    static int markAttemptFailed(
            FileDispatchRepository repository,
            DispatchJobContext context,
            Long fileId,
            String channelCode,
            String errorCode,
            String errorMessage) {
        Long pipelineInstanceId = pipelineInstanceIdOf(context);
        if (pipelineInstanceId != null) {
            FileDispatchRepository.DispatchAttemptTarget target = new FileDispatchRepository.DispatchAttemptTarget(
                    context.getTenantId(), fileId, channelCode, pipelineInstanceId);
            return repository.markAttemptFailed(target, errorCode, errorMessage);
        }
        return repository.markAttemptFailed(context.getTenantId(), fileId, channelCode, errorCode, errorMessage);
    }

    static int markAcked(
            FileDispatchRepository repository,
            DispatchJobContext context,
            Long fileId,
            String channelCode,
            String receiptCode) {
        Long pipelineInstanceId = pipelineInstanceIdOf(context);
        if (pipelineInstanceId != null) {
            FileDispatchRepository.DispatchAttemptTarget target = new FileDispatchRepository.DispatchAttemptTarget(
                    context.getTenantId(), fileId, channelCode, pipelineInstanceId);
            return repository.markAcked(target, receiptCode);
        }
        return repository.markAcked(context.getTenantId(), fileId, channelCode, receiptCode);
    }

    static int markFailed(
            FileDispatchRepository repository,
            DispatchJobContext context,
            Long fileId,
            String channelCode,
            String errorCode,
            String errorMessage) {
        Long pipelineInstanceId = pipelineInstanceIdOf(context);
        if (pipelineInstanceId != null) {
            FileDispatchRepository.DispatchAttemptTarget target = new FileDispatchRepository.DispatchAttemptTarget(
                    context.getTenantId(), fileId, channelCode, pipelineInstanceId);
            return repository.markFailed(target, errorCode, errorMessage);
        }
        return repository.markFailed(context.getTenantId(), fileId, channelCode, errorCode, errorMessage);
    }
}
