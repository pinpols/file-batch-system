package io.github.pinpols.batch.console.application.ops;

/** Orchestrator 内部重新发布数量响应。 */
public record OutboxRepublishProxyResponse(int requested, int reset, int dryRun) {}
