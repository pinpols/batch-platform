package io.github.pinpols.batch.worker.exports.infrastructure;

import java.util.List;

import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import io.github.pinpols.batch.worker.core.support.AbstractStepBeanRegistrar;
import io.github.pinpols.batch.worker.core.support.StepRegistryPublisher;
import io.github.pinpols.batch.worker.exports.config.ExportWorkerConfiguration;
import io.github.pinpols.batch.worker.exports.stage.ExportStageStep;

/**
 * Export worker 启动后把所有 {@link ExportStageStep} bean 同步到 {@code batch.step_registry}，
 * module=EXPORT，供 console-api 上传 Excel 时校验 pipeline impl_code 白名单。
 *
 * <p>Phase 2.1 试点默认通过 {@code CONTROL_PLANE} 发布器经 Orchestrator 同步并回收 {@code export} 角色对
 * {@code batch.step_registry} 的直写权限；若需切回 {@code JDBC} 回退路径，须先在目标库恢复 {@code export} 角色对
 * {@code batch.step_registry} 的读写权限再切换 {@code batch.worker.step-registry.publisher=JDBC}。
 */
@Component
public class ExportStepBeanRegistrar extends AbstractStepBeanRegistrar<ExportStageStep> {

    public ExportStepBeanRegistrar(
            ApplicationContext applicationContext,
            List<StepRegistryPublisher> publishers,
            ExportWorkerConfiguration exportWorkerConfiguration) {
        super(
                applicationContext,
                publishers,
                ExportStageStep.class,
                "EXPORT",
                exportWorkerConfiguration == null ? null : exportWorkerConfiguration.workerCode(),
                ExportStageStep::implCode);
    }
}
