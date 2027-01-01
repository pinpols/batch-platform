package io.github.pinpols.batch.worker.core.mapper;

import org.apache.ibatis.annotations.Param;

/**
 * {@code batch.step_registry} 的最小 CRUD：仅支持"加模块锁 + 清空本 module + 逐条 INSERT"的快照刷新语义，
 * 无查询接口（查询方在 console-api 侧，用自己的只读 mapper）。
 */
public interface StepRegistryMapper {

    /** 与控制面 {@code OrchestratorStepRegistryMapper#acquireModuleLock} 共用同一事务级 advisory lock，防混跑并发撞唯一键。 */
    Integer acquireModuleLock(@Param("module") String module);

    int deleteByModule(@Param("module") String module);

    int insertEntry(
            @Param("module") String module, @Param("implCode") String implCode, @Param("implClass") String implClass);
}
