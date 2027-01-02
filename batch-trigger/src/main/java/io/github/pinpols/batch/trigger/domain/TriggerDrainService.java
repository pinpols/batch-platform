package io.github.pinpols.batch.trigger.domain;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.trigger.infrastructure.TriggerGracefulShutdown;
import io.github.pinpols.batch.trigger.infrastructure.TriggerGracefulShutdown.TriggerDrainStatus;

/** Trigger 排水用例入口，向 HTTP 控制器暴露排水状态切换与启动拦截。 */
@Service
@RequiredArgsConstructor
public class TriggerDrainService {

    private final TriggerGracefulShutdown gracefulShutdown;

    public boolean isDraining() {
        return gracefulShutdown.isDraining();
    }

    public void ensureAcceptingLaunches() {
        if (isDraining()) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.trigger.draining");
        }
    }

    public TriggerDrainStatus status() {
        return gracefulShutdown.manualStatus();
    }

    public TriggerDrainStatus enable() {
        gracefulShutdown.enableManualDrain();
        return status();
    }

    public TriggerDrainStatus disable() {
        gracefulShutdown.disableManualDrain();
        return status();
    }
}
