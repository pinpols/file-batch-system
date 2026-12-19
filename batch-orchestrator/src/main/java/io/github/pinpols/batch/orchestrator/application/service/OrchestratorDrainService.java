package io.github.pinpols.batch.orchestrator.application.service;

import java.time.Instant;

import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;

import io.github.pinpols.batch.common.enums.ResultCode;
import io.github.pinpols.batch.common.exception.BizException;
import io.github.pinpols.batch.orchestrator.infrastructure.OrchestratorGracefulShutdown;

/** 运维 Drain 用例入口，隔离 HTTP 适配层与运行时协调器。 */
@Service
@RequiredArgsConstructor
public class OrchestratorDrainService {

    private final OrchestratorGracefulShutdown gracefulShutdown;

    public DrainStatus status() {
        return toDrainStatus(gracefulShutdown.status());
    }

    public DrainStatus enable() {
        gracefulShutdown.startDraining("manual-enable");
        return status();
    }

    public DrainStatus disable() {
        gracefulShutdown.stopDraining("manual-disable");
        return status();
    }

    public boolean isDraining() {
        return gracefulShutdown.isDraining();
    }

    public void ensureAcceptingLaunches() {
        if (isDraining()) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.orchestrator.draining");
        }
    }

    /** 原子准入：未排空时登记在途计数，已排空时直接拒绝，消除 check-then-act 竞态。 */
    public void acquireLaunchAdmission() {
        if (!gracefulShutdown.tryEnterLaunch()) {
            throw BizException.of(ResultCode.STATE_CONFLICT, "error.orchestrator.draining");
        }
    }

    public void enterLaunch() {
        gracefulShutdown.enterLaunch();
    }

    public void exitLaunch() {
        gracefulShutdown.exitLaunch();
    }

    private static DrainStatus toDrainStatus(OrchestratorGracefulShutdown.DrainStatus status) {
        return new DrainStatus(
                status.draining(),
                status.drainingSince(),
                status.reason(),
                status.inFlightLaunches(),
                status.drained());
    }

    public record DrainStatus(
            boolean draining, Instant drainingSince, String reason, int inFlightLaunches, boolean drained) {}
}
