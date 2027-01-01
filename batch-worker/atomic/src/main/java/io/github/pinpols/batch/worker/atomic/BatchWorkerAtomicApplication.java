package io.github.pinpols.batch.worker.atomic;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.scheduling.annotation.EnableScheduling;

import io.github.pinpols.batch.common.config.BatchJsonAutoConfiguration;
import io.github.pinpols.batch.common.config.BatchObjectCryptoAutoConfiguration;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileAuditRepository;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileRecordRepository;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformFileTemplateRepository;
import io.github.pinpols.batch.worker.core.infrastructure.PlatformPipelineRunRepository;
import io.github.pinpols.batch.worker.core.infrastructure.checkpoint.DefaultProcessingPositionStore;
import io.github.pinpols.batch.worker.core.support.FrozenFileTemplateResolver;
import io.github.pinpols.batch.worker.core.support.PipelineCompensationHook;

/**
 * 专用 Task SPI Worker 启动类。
 *
 * <p>独占 shell / sql / stored-proc / http 原子任务执行器(代码已从 worker-core 迁入本模块的 spi.* 子包), 不带任何文件
 * pipeline。复用 worker-core 运行时(CLAIM / lease / report / dispatch-consumer)。
 *
 * <p>安全定位:dual-use(RCE 级)能力隔离到本最小权限进程。部署时应配独立低权限 datasource(不连业务库)、 独立 K8s serviceaccount / 网络策略。见
 * docs/architecture/adr/ADR-029-dedicated-spi-worker.md。
 *
 * <p>只 MapperScan 通用运行时 mapper(worker-core.mapper.runtime + common.mapper)，显式排除文件流水线专属 Mapper 与仓储，
 * 将 atomic_role 平台库权限收缩至最小运行集（4 张表）。
 */
@SpringBootApplication
@ComponentScan(
        basePackages = "io.github.pinpols.batch",
        excludeFilters =
                @ComponentScan.Filter(
                        type = FilterType.ASSIGNABLE_TYPE,
                        classes = {
                            PlatformFileRecordRepository.class,
                            PlatformPipelineRunRepository.class,
                            PlatformFileTemplateRepository.class,
                            PlatformFileAuditRepository.class,
                            DefaultProcessingPositionStore.class,
                            PipelineCompensationHook.class,
                            FrozenFileTemplateResolver.class
                        }))
@ImportAutoConfiguration({
    BatchJsonAutoConfiguration.class,
    BatchObjectCryptoAutoConfiguration.class,
    RestClientAutoConfiguration.class
})
@EnableKafka
@EnableScheduling
@ConfigurationPropertiesScan(basePackages = "io.github.pinpols.batch")
@MapperScan({"io.github.pinpols.batch.worker.core.mapper.runtime", "io.github.pinpols.batch.common.mapper"})
public class BatchWorkerAtomicApplication {

    public static void main(String[] args) {
        SpringApplication.run(BatchWorkerAtomicApplication.class, args);
    }
}
