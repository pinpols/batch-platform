package io.github.pinpols.batch.console.application.contract.response;

import java.time.Instant;

/** 平台全站节日氛围总开关响应。 */
public record FestiveConfigResponse(boolean enabled, String updatedBy, Instant updatedAt) {

    public static FestiveConfigResponse defaultEnabled() {
        return new FestiveConfigResponse(true, "system", null);
    }
}
