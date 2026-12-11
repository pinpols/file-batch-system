package io.github.pinpols.batch.console.application.observability;

import java.util.List;

import io.github.pinpols.batch.console.application.contract.response.ConsoleSystemStatusResponse.ComponentStatusItem;

/** 读取平台级下游和基础设施健康状态。 */
public interface ConsolePlatformHealthProbe {

    List<ComponentStatusItem> probe(String checkedAt);
}
