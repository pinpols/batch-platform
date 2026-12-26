package io.github.pinpols.batch.trigger.domain.param;

import java.time.Instant;

import lombok.Builder;

/** 原子选取并抢占一批到期 Trigger Outbox 事件的参数；成功领取的行共享 claimToken。 */
@Builder
public record TriggerOutboxEventClaimPendingBatchParam(
        Instant now,
        int limit,
        String publishingStatus,
        String pendingStatus1,
        String pendingStatus2,
        String claimToken) {}
