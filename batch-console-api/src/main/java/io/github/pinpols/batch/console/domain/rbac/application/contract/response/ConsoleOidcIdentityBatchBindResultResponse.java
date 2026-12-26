package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

import java.util.List;

/** 批量绑定 OIDC 外部身份的汇总与逐条结果。 */
public record ConsoleOidcIdentityBatchBindResultResponse(
        int total, int succeeded, int skipped, int failed, List<ConsoleOidcIdentityBatchBindItemResult> results) {}
