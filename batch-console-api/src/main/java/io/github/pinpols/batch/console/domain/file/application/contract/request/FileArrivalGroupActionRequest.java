package io.github.pinpols.batch.console.domain.file.application.contract.request;

import java.time.LocalDate;

import lombok.Data;

import io.github.pinpols.batch.common.enums.ArrivalGroupAction;
import io.github.pinpols.batch.common.validation.ValidTenantId;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@Data
public class FileArrivalGroupActionRequest {

    @ValidTenantId
    private String tenantId;

    @NotBlank
    @Size(max = 128, message = "fileGroupCode too long (max 128)")
    private String fileGroupCode;

    private LocalDate bizDate;

    @NotBlank
    @Size(max = 32, message = "action too long (max 32)")
    @Pattern(
            regexp = ArrivalGroupAction.REGEX,
            message = "action must be one of CONTINUE_WAITING, SKIP_BATCH, EMPTY_RUN, TRIGGER_NOW")
    private String action;

    @Size(max = 512, message = "reason too long (max 512)")
    private String reason;

    private Long extendWaitSeconds;
}
