package io.github.pinpols.batch.worker.core.support;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/** 四类文件流水线共用的阶段指标，标签仅使用有限类别。 */
public final class PipelineStageMetrics {

    private static final String DURATION = "batch.worker.pipeline.stage.duration";
    private static final String FAILURES = "batch.worker.pipeline.stage.failures";
    private static final Duration[] LATENCY_BUCKETS = {
        Duration.ofMillis(100),
        Duration.ofSeconds(1),
        Duration.ofSeconds(5),
        Duration.ofSeconds(15),
        Duration.ofSeconds(30),
        Duration.ofSeconds(60),
        Duration.ofMinutes(2),
        Duration.ofMinutes(5),
        Duration.ofMinutes(10)
    };

    private PipelineStageMetrics() {}

    public static void record(
            MeterRegistry registry,
            String workerType,
            String stage,
            boolean success,
            String failureCode,
            long durationNanos) {
        if (registry == null) {
            return;
        }
        String outcome = success ? "success" : "failure";
        Timer.builder(DURATION)
                .description("Worker pipeline stage execution duration")
                .tags("workerType", workerType, "stage", stage, "outcome", outcome)
                .serviceLevelObjectives(LATENCY_BUCKETS)
                .register(registry)
                .record(durationNanos, TimeUnit.NANOSECONDS);
        if (!success) {
            Counter.builder(FAILURES)
                    .description("Worker pipeline stage failures by bounded failure category")
                    .tags("workerType", workerType, "stage", stage, "failureCategory", failureCategory(failureCode))
                    .register(registry)
                    .increment();
        }
    }

    private static String failureCategory(String failureCode) {
        if (failureCode == null) {
            return "DOMAIN";
        }
        try {
            return StageFailureCode.valueOf(failureCode).name();
        } catch (IllegalArgumentException ignored) {
            return "DOMAIN";
        }
    }
}
