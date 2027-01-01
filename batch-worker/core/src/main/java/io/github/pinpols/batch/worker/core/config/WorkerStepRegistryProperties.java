package io.github.pinpols.batch.worker.core.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import lombok.Data;

/**
 * Worker 启动期 Step 目录快照发布方式配置。
 *
 * <p>通过互斥模式 {@code JDBC} / {@code CONTROL_PLANE} 确保同一运行实例绝不出现双提交者并行生效，并保留 {@code JDBC} 作为显式回退路径。
 */
@Data
@ConfigurationProperties(prefix = "batch.worker.step-registry")
public class WorkerStepRegistryProperties {

    public enum PublisherMode {
        JDBC,
        CONTROL_PLANE
    }

    /** 提交模式：默认 JDBC；Export 试点默认覆写为 CONTROL_PLANE。 */
    private PublisherMode publisher = PublisherMode.JDBC;

    /** 控制面同步在未确认结果经对账确认未落库后的最大重试次数（含首次提交）。 */
    private int maxAttempts = 3;

    /** 控制面同步对账后重试退避（毫秒）。 */
    private long retryBackoffMillis = 200L;
}
