package io.github.pinpols.batch.trigger.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.withSettings;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import io.github.pinpols.batch.trigger.support.TriggerDescriptor;

@DisplayName("触发器定义加载：调度关闭的周期 Workflow 按租户范围查询")
class TriggerDefinitionMapperUnscheduledTest {

    @Test
    @DisplayName("指定租户时只查该租户")
    void tenant_scope_uses_tenant_query() {
        TriggerDefinitionMapper mapper =
                mock(TriggerDefinitionMapper.class, withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        TriggerDescriptor descriptor = new TriggerDescriptor();
        doReturn(List.of(descriptor)).when(mapper).selectUnscheduledDefinitionsByTenant("tenant-a");

        assertThat(mapper.loadUnscheduledDefinitions("tenant-a")).containsExactly(descriptor);
        verify(mapper, never()).selectAllUnscheduledDefinitions();
    }

    @Test
    @DisplayName("未指定租户时与 Quartz 全局列表一致，查询全部租户")
    void missing_tenant_scope_uses_global_query() {
        TriggerDefinitionMapper mapper =
                mock(TriggerDefinitionMapper.class, withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        doReturn(List.of()).when(mapper).selectAllUnscheduledDefinitions();

        assertThat(mapper.loadUnscheduledDefinitions(null)).isEmpty();
        verify(mapper, never()).selectUnscheduledDefinitionsByTenant(null);
    }
}
