package io.github.pinpols.batch.console.shared.audit;

/**
 * 可选响应审计动作覆盖接口：当接口返回 HTTP 200 但属于未完成认证的中间态（如 {@code MFA_REQUIRED}）时，
 * 允许返回载荷覆盖默认审计动作名，避免按已签发登录成功误统计。
 */
public interface AuditActionOverridable {

    /**
     * 解析实际写入审计表的动作名；返回 {@code null} 或空白字符串时沿用 {@link AuditAction#action()}。
     */
    String resolveAuditAction(String defaultAction);

    /** 登录类匿名入口签发响应时，提供实际归属用户名，供审计记录归档到正确操作人。 */
    default String resolveAuditOperatorId() {
        return null;
    }

    /** 登录类匿名入口签发响应时，提供账号所属租户，避免被工作区请求头覆盖。 */
    default String resolveAuditTenantId() {
        return null;
    }
}
