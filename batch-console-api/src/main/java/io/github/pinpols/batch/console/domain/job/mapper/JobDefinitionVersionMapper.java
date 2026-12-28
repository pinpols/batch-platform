package io.github.pinpols.batch.console.domain.job.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.job.entity.JobDefinitionVersionEntity;

/** 作业定义不可变版本快照 Mapper。 */
@Mapper
public interface JobDefinitionVersionMapper {

    int insertVersionSnapshot(JobDefinitionVersionEntity entity);

    List<JobDefinitionVersionEntity> listByJobDefinitionId(
            @Param("tenantId") String tenantId, @Param("jobDefinitionId") Long jobDefinitionId);

    JobDefinitionVersionEntity findByJobDefinitionIdAndVersion(
            @Param("tenantId") String tenantId,
            @Param("jobDefinitionId") Long jobDefinitionId,
            @Param("version") Integer version);
}
