package io.github.pinpols.batch.console.domain.job.application.contract.request;

import lombok.Data;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 作业定义追加式版本回滚请求（基于目标历史版本生成新版本号）。 */
@Data
public class JobDefinitionRollbackRequest {

    @NotBlank(message = "tenantId must not be blank")
    @Size(max = 64)
    private String tenantId;

    @Min(1)
    private Integer expectedVersion;

    @Size(max = 512)
    private String reason;
}
