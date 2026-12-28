package io.github.pinpols.batch.console.domain.job.mapper;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.job.view.CompensationCommandStatusView;

/** 控制台补偿/重跑命令状态只读 Mapper。 */
public interface CompensationCommandReadMapper {

    CompensationCommandStatusView selectByTenantAndCommandNo(
            @Param("tenantId") String tenantId, @Param("commandNo") String commandNo);
}
