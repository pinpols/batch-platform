package io.github.pinpols.batch.common.config;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** 只有白名单 profile 且显式开启 {@code batch.admin.test-data-cleanup.enabled=true} 时才装配测试数据清理 Bean。 */
public class AdminTestDataCleanupCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return AdminTestDataCleanupPolicy.isAllowed(context.getEnvironment());
    }
}
