package io.github.pinpols.batch.console.domain.rbac.application.contract.response;

/** 单条 OIDC 批量绑定结果明细。 */
public record ConsoleOidcIdentityBatchBindItemResult(String username, String subject, String status, String reason) {}
