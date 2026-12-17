package io.github.pinpols.batch.console.application.ops;

/** Orchestrator 内部清理数量响应。 */
public record OutboxCleanupProxyResponse(int published, int giveUp) {}
