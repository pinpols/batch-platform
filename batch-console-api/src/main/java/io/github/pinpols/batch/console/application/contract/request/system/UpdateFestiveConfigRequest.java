package io.github.pinpols.batch.console.application.contract.request.system;

import jakarta.validation.constraints.NotNull;

/** 更新平台全站节日氛围总开关的请求体。 */
public record UpdateFestiveConfigRequest(@NotNull Boolean enabled) {}
