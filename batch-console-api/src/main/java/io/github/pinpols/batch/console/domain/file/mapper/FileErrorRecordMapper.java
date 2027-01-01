package io.github.pinpols.batch.console.domain.file.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Param;

import io.github.pinpols.batch.console.domain.file.entity.FileErrorRecordEntity;
import io.github.pinpols.batch.console.domain.file.query.FileErrorRecordQuery;

public interface FileErrorRecordMapper {

    List<FileErrorRecordEntity> selectByQuery(FileErrorRecordQuery query);

    long countByQuery(FileErrorRecordQuery query);

    /** 查询指定租户与文件在数据库中已提交的外移坏行对象键集合（用于孤儿清理二次复核）。 */
    List<String> selectExternalPayloadObjectKeys(@Param("tenantId") String tenantId, @Param("fileId") Long fileId);
}
