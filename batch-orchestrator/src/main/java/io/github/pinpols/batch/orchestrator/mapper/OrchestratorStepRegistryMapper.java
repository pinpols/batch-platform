package io.github.pinpols.batch.orchestrator.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.common.dto.StepRegistryEntryDto;

/** Orchestrator 控制面维护 {@code batch.step_registry} 快照的 Mapper。 */
public interface OrchestratorStepRegistryMapper {

    Integer acquireModuleLock(@Param("module") String module);

    int deleteByModule(@Param("module") String module);

    int insertEntry(
            @Param("module") String module, @Param("implCode") String implCode, @Param("implClass") String implClass);

    List<StepRegistryEntryDto> selectByModule(@Param("module") String module);
}
