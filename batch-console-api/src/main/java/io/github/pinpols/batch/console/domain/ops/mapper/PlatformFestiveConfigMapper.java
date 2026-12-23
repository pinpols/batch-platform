package io.github.pinpols.batch.console.domain.ops.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.ops.entity.PlatformFestiveConfigEntity;

/** 平台全站节日氛围总开关的 MyBatis 映射。 */
@Mapper
public interface PlatformFestiveConfigMapper {

    PlatformFestiveConfigEntity selectSingleton();

    int upsertSingleton(@Param("enabled") boolean enabled, @Param("updatedBy") String updatedBy);
}
