package io.github.pinpols.batch.common.dto;

import java.time.Instant;

/** 控制面提交或对账 Step 目录快照后返回的同步回执。 */
public record StepRegistrySyncReceiptDto(
        String module, int acceptedCount, String snapshotSha256, Instant refreshedAt) {}
