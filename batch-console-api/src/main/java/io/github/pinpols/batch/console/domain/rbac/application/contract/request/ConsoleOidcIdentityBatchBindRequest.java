package io.github.pinpols.batch.console.domain.rbac.application.contract.request;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/** 批量绑定本地账号与 OIDC subject 请求，单次最多 200 条。 */
public record ConsoleOidcIdentityBatchBindRequest(
        @NotEmpty @Size(max = 200) List<@Valid ConsoleOidcIdentityRequest> items) {}
