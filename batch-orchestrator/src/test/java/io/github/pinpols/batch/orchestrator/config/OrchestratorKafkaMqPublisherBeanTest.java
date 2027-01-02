package io.github.pinpols.batch.orchestrator.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaTemplate;

import io.github.pinpols.batch.common.config.KafkaConnectionProperties;
import io.github.pinpols.batch.common.kafka.SpringKafkaMqMessagePublisher;
import io.github.pinpols.batch.common.mq.MqMessagePublisher;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;

@DisplayName("Orchestrator Kafka 配置:按原 Bean 名装配 SpringKafkaMqMessagePublisher")
class OrchestratorKafkaMqPublisherBeanTest {

    @Test
    @DisplayName("上下文按原 Bean 名 orchestratorMqMessagePublisher 直接暴露 SpringKafkaMqMessagePublisher")
    void shouldRegisterOrchestratorMqMessagePublisherBeanWithOriginalName() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafkaTemplate = mock(KafkaTemplate.class);
        KafkaConnectionProperties connectionProperties = new KafkaConnectionProperties();
        connectionProperties.setBootstrapServers("localhost:9092");
        new ApplicationContextRunner()
                .withUserConfiguration(OrchestratorKafkaConsumerConfiguration.class)
                .withBean(TriggerConsumerProperties.class, TriggerConsumerProperties::new)
                .withBean(KafkaConnectionProperties.class, () -> connectionProperties)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(ObservationRegistry.class, () -> ObservationRegistry.NOOP)
                .withBean("kafkaTemplate", KafkaTemplate.class, () -> kafkaTemplate)
                .run(context -> {
                    assertThat(context).hasBean("orchestratorMqMessagePublisher");
                    assertThat(context.getBean("orchestratorMqMessagePublisher", MqMessagePublisher.class))
                            .isInstanceOf(SpringKafkaMqMessagePublisher.class);
                });
    }
}
