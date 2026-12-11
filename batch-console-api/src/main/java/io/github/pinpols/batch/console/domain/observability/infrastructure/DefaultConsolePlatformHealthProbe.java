package io.github.pinpols.batch.console.domain.observability.infrastructure;

import static io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService.STATUS_DEGRADED;
import static io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService.STATUS_OPERATIONAL;
import static io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService.STATUS_OUTAGE;
import static io.github.pinpols.batch.console.application.observability.ConsoleSystemStatusService.STATUS_UNKNOWN;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.Node;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.CompositeHealthContributor;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthContributor;
import org.springframework.boot.health.contributor.HealthContributors;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.ReactiveHealthContributor;
import org.springframework.boot.health.contributor.Status;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.contract.response.ConsoleSystemStatusResponse.ComponentStatusItem;
import io.github.pinpols.batch.console.application.observability.ConsolePlatformHealthProbe;
import io.github.pinpols.batch.console.shared.client.OrchestratorInternalRestClient;
import io.github.pinpols.batch.console.shared.client.TriggerInternalRestClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import jakarta.annotation.PreDestroy;

/** 在适配器内探测基础设施，只向状态聚合服务返回脱敏结果。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultConsolePlatformHealthProbe implements ConsolePlatformHealthProbe {

    private static final int KAFKA_PROBE_TIMEOUT_MS = 2500;
    private static final String GROUP_CONTROL_PLANE = "CONTROL_PLANE";
    private static final String GROUP_INFRASTRUCTURE = "INFRASTRUCTURE";

    private static final String DATABASE_COMPONENT = "database";
    private static final String REDIS_COMPONENT = "redis";
    private static final String KAFKA_COMPONENT = "kafka";
    private static final String OBJECT_STORE_COMPONENT = "object-store";
    private static final String HALF_OPEN_STATE = CircuitBreaker.State.HALF_OPEN.name();

    private final ObjectProvider<CircuitBreakerRegistry> circuitBreakerRegistryProvider;
    private final ObjectProvider<OrchestratorInternalRestClient> orchestratorClientProvider;
    private final ObjectProvider<TriggerInternalRestClient> triggerClientProvider;
    private final Map<String, HealthContributor> healthContributors;
    private final Map<String, ReactiveHealthContributor> reactiveHealthContributors;
    private final ObjectProvider<KafkaAdmin> kafkaAdminProvider;

    private final Object kafkaAdminMonitor = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private AdminClient kafkaAdminClient;

    @PreDestroy
    void closeKafkaAdminClient() {
        stopping.set(true);
        synchronized (kafkaAdminMonitor) {
            if (kafkaAdminClient != null) {
                try {
                    kafkaAdminClient.close(Duration.ofSeconds(2));
                } catch (KafkaException ex) {
                    log.debug(
                            "closing system-status kafka admin client failed: {}",
                            SwallowedExceptionLogger.summary(ex));
                }
                kafkaAdminClient = null;
            }
        }
    }

    @Override
    public List<ComponentStatusItem> probe(String checkedAt) {
        List<ComponentStatusItem> items = new ArrayList<>(6);
        items.add(probeDownstreamControlPlane("orchestrator", orchestratorClientProvider.getIfAvailable(), checkedAt));
        items.add(probeDownstreamControlPlane("trigger", triggerClientProvider.getIfAvailable(), checkedAt));
        items.add(probeDatabase(checkedAt));
        items.add(probeRedis(checkedAt));
        items.add(probeKafka(checkedAt));
        items.add(probeObjectStore(checkedAt));
        return List.copyOf(items);
    }

    private ComponentStatusItem probeDownstreamControlPlane(String code, Object clientHolder, String checkedAt) {
        String cbState = readCircuitBreakerState(code);
        if ("OPEN".equals(cbState) || "FORCED_OPEN".equals(cbState)) {
            return new ComponentStatusItem(code, GROUP_CONTROL_PLANE, STATUS_OUTAGE, cbState, null, null, checkedAt);
        }
        RestClient client = resolveRestClient(clientHolder);
        if (client == null) {
            return new ComponentStatusItem(code, GROUP_CONTROL_PLANE, STATUS_UNKNOWN, cbState, null, null, checkedAt);
        }
        try {
            Map<?, ?> body = client.get().uri("/actuator/health").retrieve().body(Map.class);
            Object statusValue = body == null ? null : body.get("status");
            String healthStatus = statusValue == null ? "" : statusValue.toString();
            if ("UP".equalsIgnoreCase(healthStatus)) {
                String status = HALF_OPEN_STATE.equals(cbState) ? STATUS_DEGRADED : STATUS_OPERATIONAL;
                return new ComponentStatusItem(code, GROUP_CONTROL_PLANE, status, cbState, null, null, checkedAt);
            }
            if ("OUT_OF_SERVICE".equalsIgnoreCase(healthStatus) || "DOWN".equalsIgnoreCase(healthStatus)) {
                return new ComponentStatusItem(
                        code, GROUP_CONTROL_PLANE, STATUS_OUTAGE, cbState, null, null, checkedAt);
            }
            return new ComponentStatusItem(code, GROUP_CONTROL_PLANE, STATUS_DEGRADED, cbState, null, null, checkedAt);
        } catch (RestClientException ex) {
            log.debug("system status probe failed for {}: {}", code, SwallowedExceptionLogger.summary(ex));
            return new ComponentStatusItem(code, GROUP_CONTROL_PLANE, STATUS_OUTAGE, cbState, null, null, checkedAt);
        }
    }

    private static RestClient resolveRestClient(Object clientHolder) {
        if (clientHolder instanceof OrchestratorInternalRestClient orchestratorClient) {
            return orchestratorClient.client();
        }
        if (clientHolder instanceof TriggerInternalRestClient triggerClient) {
            return triggerClient.client();
        }
        return null;
    }

    private ComponentStatusItem probeDatabase(String checkedAt) {
        Health dbHealth = runFirstMatchingIndicator("db", "dataSource");
        Health hikariHealth = runFirstMatchingIndicator("hikariSaturation");
        if (dbHealth == null && hikariHealth == null) {
            return new ComponentStatusItem(
                    DATABASE_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_UNKNOWN, null, null, null, checkedAt);
        }
        if (isDown(dbHealth)) {
            return new ComponentStatusItem(
                    DATABASE_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OUTAGE, null, null, null, checkedAt);
        }
        if (isDown(hikariHealth) || isDegraded(dbHealth) || isDegraded(hikariHealth)) {
            return new ComponentStatusItem(
                    DATABASE_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_DEGRADED, null, null, null, checkedAt);
        }
        return new ComponentStatusItem(
                DATABASE_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, null, null, null, checkedAt);
    }

    private ComponentStatusItem probeRedis(String checkedAt) {
        String cbState = readCircuitBreakerState("console-redis-rate-limit");
        if ("OPEN".equals(cbState) || "FORCED_OPEN".equals(cbState)) {
            return new ComponentStatusItem(
                    REDIS_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OUTAGE, cbState, null, null, checkedAt);
        }
        Health redisHealth = runFirstMatchingIndicator(REDIS_COMPONENT);
        if (redisHealth == null) {
            String status = HALF_OPEN_STATE.equals(cbState) ? STATUS_DEGRADED : STATUS_UNKNOWN;
            return new ComponentStatusItem(
                    REDIS_COMPONENT, GROUP_INFRASTRUCTURE, status, cbState, null, null, checkedAt);
        }
        if (isDown(redisHealth)) {
            return new ComponentStatusItem(
                    REDIS_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OUTAGE, cbState, null, null, checkedAt);
        }
        if (isDegraded(redisHealth) || HALF_OPEN_STATE.equals(cbState)) {
            return new ComponentStatusItem(
                    REDIS_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_DEGRADED, cbState, null, null, checkedAt);
        }
        return new ComponentStatusItem(
                REDIS_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, cbState, null, null, checkedAt);
    }

    private ComponentStatusItem probeKafka(String checkedAt) {
        KafkaAdmin adminConfig = kafkaAdminProvider == null ? null : kafkaAdminProvider.getIfAvailable();
        if (adminConfig == null) {
            return new ComponentStatusItem(
                    KAFKA_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_UNKNOWN, null, null, null, checkedAt);
        }
        try {
            AdminClient client = getOrCreateKafkaAdminClient(adminConfig);
            if (client == null) {
                return new ComponentStatusItem(
                        KAFKA_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_UNKNOWN, null, null, null, checkedAt);
            }
            Collection<Node> nodes = client.describeCluster(
                            new DescribeClusterOptions().timeoutMs(KAFKA_PROBE_TIMEOUT_MS))
                    .nodes()
                    .get(KAFKA_PROBE_TIMEOUT_MS + 500L, TimeUnit.MILLISECONDS);
            if (EmptyValues.isEmpty(nodes)) {
                return new ComponentStatusItem(
                        KAFKA_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OUTAGE, null, null, null, checkedAt);
            }
            return new ComponentStatusItem(
                    KAFKA_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, null, null, null, checkedAt);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new ComponentStatusItem(
                    KAFKA_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_UNKNOWN, null, null, null, checkedAt);
        } catch (ExecutionException | TimeoutException | KafkaException ex) {
            log.debug("system status kafka probe failed: {}", SwallowedExceptionLogger.summary(ex));
            return new ComponentStatusItem(
                    KAFKA_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OUTAGE, null, null, null, checkedAt);
        }
    }

    private AdminClient getOrCreateKafkaAdminClient(KafkaAdmin adminConfig) {
        if (stopping.get()) {
            return null;
        }
        synchronized (kafkaAdminMonitor) {
            if (stopping.get()) {
                return null;
            }
            if (kafkaAdminClient == null) {
                Map<String, Object> props = adminConfig.getConfigurationProperties();
                if (EmptyValues.isEmpty(props)) {
                    return null;
                }
                kafkaAdminClient = AdminClient.create(props);
            }
            return kafkaAdminClient;
        }
    }

    private ComponentStatusItem probeObjectStore(String checkedAt) {
        Health s3Health = runFirstMatchingIndicator("s3");
        if (s3Health == null) {
            return new ComponentStatusItem(
                    OBJECT_STORE_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, null, null, null, checkedAt);
        }
        if (isDown(s3Health)) {
            return new ComponentStatusItem(
                    OBJECT_STORE_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OUTAGE, null, null, null, checkedAt);
        }
        if (isDegraded(s3Health)) {
            return new ComponentStatusItem(
                    OBJECT_STORE_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_DEGRADED, null, null, null, checkedAt);
        }
        return new ComponentStatusItem(
                OBJECT_STORE_COMPONENT, GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, null, null, null, checkedAt);
    }

    private Health runFirstMatchingIndicator(String... keywords) {
        for (Map.Entry<String, HealthContributor> entry : healthContributors.entrySet()) {
            if (matchesIndicatorName(entry.getKey(), keywords)) {
                Health health = evaluateContributor(entry.getKey(), entry.getValue());
                if (health != null) {
                    return health;
                }
            }
        }
        for (Map.Entry<String, ReactiveHealthContributor> entry : reactiveHealthContributors.entrySet()) {
            if (matchesIndicatorName(entry.getKey(), keywords)) {
                Health health = evaluateReactiveContributor(entry.getKey(), entry.getValue());
                if (health != null) {
                    return health;
                }
            }
        }
        return null;
    }

    private static boolean matchesIndicatorName(String name, String[] keywords) {
        String beanName = name.toLowerCase(Locale.ROOT);
        for (String keyword : keywords) {
            if (beanName.contains(keyword.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private Health evaluateReactiveContributor(String name, ReactiveHealthContributor contributor) {
        try {
            HealthContributor adapted = contributor.asHealthContributor();
            return evaluateContributor(name, adapted);
        } catch (RuntimeException ex) {
            log.debug("reactive health contributor {} threw exception: {}", name, SwallowedExceptionLogger.summary(ex));
            return Health.down().build();
        }
    }

    private Health evaluateContributor(String name, HealthContributor contributor) {
        if (contributor instanceof HealthIndicator indicator) {
            try {
                return indicator.health();
            } catch (RuntimeException ex) {
                log.debug("health indicator {} threw exception: {}", name, SwallowedExceptionLogger.summary(ex));
                return Health.down().build();
            }
        }
        if (contributor instanceof CompositeHealthContributor composite) {
            Health firstNonUp = null;
            Health firstUp = null;
            for (HealthContributors.Entry child : composite) {
                Health childHealth = evaluateContributor(name + "." + child.name(), child.contributor());
                if (childHealth == null) {
                    continue;
                }
                if (isDown(childHealth)) {
                    return childHealth;
                }
                if (isDegraded(childHealth) && firstNonUp == null) {
                    firstNonUp = childHealth;
                } else if (firstUp == null) {
                    firstUp = childHealth;
                }
            }
            return firstNonUp != null ? firstNonUp : firstUp;
        }
        return null;
    }

    private String readCircuitBreakerState(String name) {
        CircuitBreakerRegistry registry = circuitBreakerRegistryProvider.getIfAvailable();
        if (registry == null) {
            return null;
        }
        return registry.find(name).map(CircuitBreaker::getState).map(Enum::name).orElse(null);
    }

    private static boolean isDown(Health health) {
        if (health == null) {
            return false;
        }
        Status status = health.getStatus();
        return Status.DOWN.equals(status) || Status.OUT_OF_SERVICE.equals(status);
    }

    private static boolean isDegraded(Health health) {
        if (health == null) {
            return false;
        }
        Status status = health.getStatus();
        return !Status.UP.equals(status) && !Status.DOWN.equals(status) && !Status.OUT_OF_SERVICE.equals(status);
    }
}
