package io.github.pinpols.batch.worker.imports.jdbc;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.github.pinpols.batch.common.exception.WorkerConfigException;

/** jdbc_mapped_import 的写入数据库策略。默认保持原 batch INSERT/UPSERT 行为。 */
public enum ImportLoadStrategy {
    BATCH_UPSERT,
    PARTITION_REPLACE_COPY,
    PARTITION_STAGE_SWAP_COPY;

    private static final Map<String, ImportLoadStrategy> BY_NAME =
            Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(Enum::name, Function.identity()));

    public static ImportLoadStrategy parse(Object raw) {
        if (raw == null) {
            return BATCH_UPSERT;
        }
        String rawText = String.valueOf(raw);
        String text = rawText.trim();
        if (text.isEmpty()) {
            return BATCH_UPSERT;
        }
        String underscoreNormalized = text.replace('-', '_');
        String normalized = underscoreNormalized.toUpperCase();
        ImportLoadStrategy strategy = BY_NAME.get(normalized);
        if (strategy == null) {
            throw new WorkerConfigException("unsupported jdbc_mapped_import.loadStrategy: " + text);
        }
        return strategy;
    }
}
