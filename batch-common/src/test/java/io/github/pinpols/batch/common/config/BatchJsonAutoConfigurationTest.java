package io.github.pinpols.batch.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;

import com.fasterxml.jackson.databind.ObjectMapper;

import tools.jackson.databind.json.JsonMapper;

@DisplayName("统一 JSON 自动配置: Jackson 2 与 Jackson 3 宽松 Instant 反序列化行为对齐")
class BatchJsonAutoConfigurationTest {

    private record InstantEnvelope(Instant at) {}

    @Test
    @DisplayName("Jackson 2 ObjectMapper 与 Spring Boot 4 Jackson 3 JsonMapper 对多种时间格式解析结果一致")
    void shouldDeserializeFlexibleInstantIdenticallyAcrossJackson2AndJackson3() throws Exception {
        BatchTimezoneProperties timezoneProperties = new BatchTimezoneProperties();
        timezoneProperties.setDefaultZone("Asia/Shanghai");
        BatchTimezoneProvider timezoneProvider = new BatchTimezoneProvider(timezoneProperties);
        BatchJsonAutoConfiguration config = new BatchJsonAutoConfiguration();

        ObjectMapper jackson2 = config.objectMapper(timezoneProvider);
        JsonMapperBuilderCustomizer customizer = config.flexibleInstantJsonMapperCustomizer(timezoneProvider);
        JsonMapper.Builder builder = JsonMapper.builder();
        customizer.customize(builder);
        JsonMapper jackson3 = builder.build();

        ZoneId shanghai = ZoneId.of("Asia/Shanghai");
        Instant expectedNaiveDateTime =
                LocalDateTime.of(2026, 12, 29, 8, 30, 0).atZone(shanghai).toInstant();
        Instant expectedDateOnly =
                LocalDate.of(2026, 12, 29).atStartOfDay(shanghai).toInstant();
        Instant expectedEpoch = Instant.ofEpochMilli(1798500000000L);

        assertThat(jackson2.readValue("{\"at\":\"2026-12-29T08:30:00\"}", InstantEnvelope.class)
                        .at())
                .isEqualTo(expectedNaiveDateTime);
        assertThat(jackson3.readValue("{\"at\":\"2026-12-29T08:30:00\"}", InstantEnvelope.class)
                        .at())
                .isEqualTo(expectedNaiveDateTime);

        assertThat(jackson2.readValue("{\"at\":\"2026-12-29\"}", InstantEnvelope.class)
                        .at())
                .isEqualTo(expectedDateOnly);
        assertThat(jackson3.readValue("{\"at\":\"2026-12-29\"}", InstantEnvelope.class)
                        .at())
                .isEqualTo(expectedDateOnly);

        assertThat(jackson2.readValue("{\"at\":1798500000000}", InstantEnvelope.class)
                        .at())
                .isEqualTo(expectedEpoch);
        assertThat(jackson3.readValue("{\"at\":1798500000000}", InstantEnvelope.class)
                        .at())
                .isEqualTo(expectedEpoch);
    }
}
