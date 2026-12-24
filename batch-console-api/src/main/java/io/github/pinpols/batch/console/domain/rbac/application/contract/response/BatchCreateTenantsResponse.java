package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import java.util.List;

import javax.annotation.Nullable;

import io.github.pinpols.batch.console.application.contract.response.config.TenantConfigBatchInitResponse;

public record BatchCreateTenantsResponse(
        List<ConsoleTenantResponse> tenants, @Nullable TenantConfigBatchInitResponse configInit) {}
