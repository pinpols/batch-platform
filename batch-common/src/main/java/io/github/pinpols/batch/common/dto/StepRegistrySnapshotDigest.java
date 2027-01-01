package io.github.pinpols.batch.common.dto;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import io.github.pinpols.batch.common.security.CryptoAlgorithms;

/**
 * 为 {@code batch.step_registry} 快照计算确定性 SHA-256 摘要，用于 Worker 与控制面之间的幂等提交与未确认结果对账。
 */
public final class StepRegistrySnapshotDigest {

    private StepRegistrySnapshotDigest() {}

    public static String compute(String module, List<StepRegistryEntryDto> entries) {
        String normalizedModule = module == null ? "" : module.trim();
        Comparator<String> nullableStringOrder = Comparator.nullsFirst(Comparator.naturalOrder());
        Comparator<StepRegistryEntryDto> entryOrder = Comparator.comparing(
                        StepRegistryEntryDto::implCode, nullableStringOrder)
                .thenComparing(StepRegistryEntryDto::implClass, nullableStringOrder);
        List<StepRegistryEntryDto> sorted = entries == null
                ? List.of()
                : entries.stream().filter(Objects::nonNull).sorted(entryOrder).toList();
        try {
            MessageDigest digest = MessageDigest.getInstance(CryptoAlgorithms.SHA_256);
            digest.update(normalizedModule.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) '\n');
            for (StepRegistryEntryDto entry : sorted) {
                String code = entry.implCode() == null ? "" : entry.implCode();
                String implClass = entry.implClass() == null ? "" : entry.implClass();
                digest.update(code.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '=');
                digest.update(implClass.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }
}
