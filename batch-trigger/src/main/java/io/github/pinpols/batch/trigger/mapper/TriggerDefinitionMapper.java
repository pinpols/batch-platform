package io.github.pinpols.batch.trigger.mapper;

import java.util.List;

import io.github.pinpols.batch.trigger.support.TriggerDescriptor;

public interface TriggerDefinitionMapper {

    List<TriggerDescriptor> selectAllScheduledDefinitions();

    List<TriggerDescriptor> selectDefinitionsWithPendingMisfires();

    /** 指定租户下已配置周期调度但调度开关关闭（未注册、注销或暂停）的最新版本 Workflow。 */
    List<TriggerDescriptor> selectUnscheduledDefinitionsByTenant(String tenantId);

    /** 全部租户下已配置周期调度但调度开关关闭的最新版本 Workflow（平台管理员全局列表）。 */
    List<TriggerDescriptor> selectAllUnscheduledDefinitions();

    TriggerDescriptor selectByWorkflowCode(String tenantId, String workflowCode);

    TriggerDescriptor selectByWorkflowDefinitionId(String tenantId, Long workflowDefinitionId);

    int updateWorkflowScheduleEnabled(String tenantId, String workflowCode, boolean enabled);

    default List<TriggerDescriptor> loadAll() {
        return selectAllScheduledDefinitions();
    }

    default List<TriggerDescriptor> loadPendingMisfireDefinitions() {
        return selectDefinitionsWithPendingMisfires();
    }

    /** tenantId 为空时与 Quartz 全局列表一致，返回全部租户。 */
    default List<TriggerDescriptor> loadUnscheduledDefinitions(String tenantId) {
        return tenantId == null ? selectAllUnscheduledDefinitions() : selectUnscheduledDefinitionsByTenant(tenantId);
    }

    default TriggerDescriptor loadByWorkflowCode(String tenantId, String workflowCode) {
        return selectByWorkflowCode(tenantId, workflowCode);
    }

    default TriggerDescriptor loadByWorkflowDefinitionId(String tenantId, Long workflowDefinitionId) {
        return selectByWorkflowDefinitionId(tenantId, workflowDefinitionId);
    }

    default int setWorkflowScheduleEnabled(String tenantId, String workflowCode, boolean enabled) {
        return updateWorkflowScheduleEnabled(tenantId, workflowCode, enabled);
    }
}
