package io.github.pinpols.batch.common.enums;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

@RequiredArgsConstructor
@Accessors(fluent = true)
@Getter
public enum WorkerRegistryStatus implements DictEnum {
    ONLINE("ONLINE", "在线"),
    OFFLINE("OFFLINE", "离线"),
    DRAINING("DRAINING", "排空中"),
    DECOMMISSIONED("DECOMMISSIONED", "已下线");

    private static final Set<String> CODES =
            Arrays.stream(values()).map(WorkerRegistryStatus::code).collect(Collectors.toUnmodifiableSet());

    private final String code;
    private final String label;

    public static boolean isValidCode(String code) {
        return code != null && CODES.contains(code);
    }
}
