package io.github.pinpols.batch.console.domain.observability.view.dashboard;

/** 单个 Worker 节点的实时负载与槽位并发上限视图。 */
public record WorkerCapacityView(
        String workerCode, String workerGroup, String status, Integer currentLoad, Integer maxConcurrent) {}
