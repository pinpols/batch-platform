package io.github.pinpols.batch.common.config;

import java.time.Instant;

import io.github.pinpols.batch.common.utils.EmptyValues;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdScalarDeserializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * Spring Boot 4.2（Jackson 3）使用的宽松 {@link Instant} 反序列化模块，与 Jackson 2 的
 * {@link FlexibleInstantDeserializer} 共享完全一致的解析顺序。
 */
final class FlexibleInstantJackson3Module extends SimpleModule {

    private static final long serialVersionUID = 1L;

    FlexibleInstantJackson3Module(BatchTimezoneProvider timezoneProvider) {
        super("FlexibleInstantJackson3Module");
        addDeserializer(Instant.class, new FlexibleInstantJackson3Deserializer(timezoneProvider));
    }

    private static final class FlexibleInstantJackson3Deserializer extends StdScalarDeserializer<Instant> {

        private final transient BatchTimezoneProvider timezoneProvider;

        private FlexibleInstantJackson3Deserializer(BatchTimezoneProvider timezoneProvider) {
            super(Instant.class);
            this.timezoneProvider = timezoneProvider;
        }

        @Override
        public Instant deserialize(JsonParser p, DeserializationContext ctxt) {
            if (p.currentToken().isNumeric()) {
                return Instant.ofEpochMilli(p.getLongValue());
            }
            String raw = p.getValueAsString();
            if (EmptyValues.isBlank(raw)) {
                return null;
            }
            Instant parsed = FlexibleInstantDeserializer.parseFlexibleInstant(raw, timezoneProvider.defaultZone());
            if (parsed != null) {
                return parsed;
            }
            return (Instant)
                    ctxt.handleWeirdStringValue(Instant.class, raw.trim(), "Value cannot be parsed as an Instant");
        }
    }
}
