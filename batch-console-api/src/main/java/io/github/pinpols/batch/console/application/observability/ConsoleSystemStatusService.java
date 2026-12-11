package io.github.pinpols.batch.console.application.observability;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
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

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.contract.response.ConsoleSystemStatusResponse;
import io.github.pinpols.batch.console.application.contract.response.ConsoleSystemStatusResponse.ComponentStatusItem;
import io.github.pinpols.batch.console.application.contract.response.ConsoleSystemStatusResponse.StatusEventItem;
import io.github.pinpols.batch.console.application.contract.response.MaintenanceStatusResponse;
import io.github.pinpols.batch.console.config.ConsoleResourceSchedulerProperties;
import io.github.pinpols.batch.console.domain.ops.mapper.ConsoleClusterDiagnosticMapper;
import io.github.pinpols.batch.console.domain.ops.view.cluster.WorkerGroupCapacityView;
import io.github.pinpols.batch.console.domain.rbac.mapper.TenantMapper;
import io.github.pinpols.batch.console.domain.rbac.view.TenantRow;
import io.github.pinpols.batch.console.shared.client.OrchestratorInternalRestClient;
import io.github.pinpols.batch.console.shared.client.TriggerInternalRestClient;
import io.github.pinpols.batch.console.shared.query.TenantIdResolver;
import io.github.pinpols.batch.console.support.maintenance.MaintenanceStateHolder;
import io.github.pinpols.batch.console.support.persistence.TenantDatabaseContext;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import jakarta.annotation.PreDestroy;

/**
 * 平台服务状态聚合服务：统一汇总控制面（Console / Orchestrator / Trigger）、执行器集群与基础设施（DB / Redis / 对象存储）的实时状态。
 *
 * <p>设计要点：
 *
 * <ul>
 *   <li>平台级组件探测结果在内存缓存 {@value #CACHE_TTL_SECONDS} 秒，防止多浏览器页签轮询放大探测流量；手动刷新受 2 秒最小间隔保护。
 *   <li>租户级 Worker 在线数按 {@link TenantIdResolver} 严格隔离并独立短缓存，不跨租户泄露容量信息。
 *   <li>所有下游探活与 HealthIndicator 调用均吞掉内部异常并折算为脱敏状态，绝不向普通用户泄露主机名或堆栈。
 * </ul>
 */
@Slf4j
@Service
public class ConsoleSystemStatusService {

    public static final int CACHE_TTL_SECONDS = 10;
    private static final Duration CACHE_TTL = Duration.ofSeconds(CACHE_TTL_SECONDS);
    private static final Duration MIN_FORCE_REFRESH_INTERVAL = Duration.ofSeconds(2);
    private static final int MAX_RECENT_EVENTS = 20;
    private static final int MAX_TENANT_WORKER_CACHE = 64;
    private static final int KAFKA_PROBE_TIMEOUT_MS = 2500;

    private static final String GROUP_CONTROL_PLANE = "CONTROL_PLANE";
    private static final String GROUP_WORKERS = "WORKERS";
    private static final String GROUP_INFRASTRUCTURE = "INFRASTRUCTURE";

    public static final String STATUS_OPERATIONAL = "OPERATIONAL";
    public static final String STATUS_DEGRADED = "DEGRADED";
    public static final String STATUS_OUTAGE = "OUTAGE";
    public static final String STATUS_MAINTENANCE = "MAINTENANCE";
    public static final String STATUS_UNKNOWN = "UNKNOWN";

    public static final String OVERALL_OPERATIONAL = "OPERATIONAL";
    public static final String OVERALL_DEGRADED = "DEGRADED";
    public static final String OVERALL_PARTIAL_OUTAGE = "PARTIAL_OUTAGE";
    public static final String OVERALL_MAJOR_OUTAGE = "MAJOR_OUTAGE";
    public static final String OVERALL_MAINTENANCE = "MAINTENANCE";

    private static final Set<String> CORE_COMPONENTS = Set.of("console-api", "database");

    private final ConsoleMaintenanceApplicationService maintenanceService;
    private final MaintenanceStateHolder maintenanceStateHolder;
    private final ObjectProvider<CircuitBreakerRegistry> circuitBreakerRegistryProvider;
    private final ObjectProvider<OrchestratorInternalRestClient> orchestratorClientProvider;
    private final ObjectProvider<TriggerInternalRestClient> triggerClientProvider;
    private final Map<String, HealthContributor> healthContributors;
    private final Map<String, ReactiveHealthContributor> reactiveHealthContributors;
    private final ObjectProvider<KafkaAdmin> kafkaAdminProvider;
    private final ObjectProvider<ConsoleClusterDiagnosticMapper> diagnosticMapperProvider;
    private final ObjectProvider<TenantIdResolver> tenantIdResolverProvider;
    private final ObjectProvider<TenantMapper> tenantMapperProvider;
    private final ObjectProvider<TenantDatabaseContext> tenantDatabaseContextProvider;
    private final ObjectProvider<ConsoleResourceSchedulerProperties> resourceSchedulerPropertiesProvider;
    private final ObjectProvider<BatchDateTimeSupport> dateTimeSupportProvider;

    private final AtomicReference<CachedPlatformSnapshot> platformCache = new AtomicReference<>();
    private final ConcurrentHashMap<String, CachedWorkerSnapshot> workerCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> lastObservedStatuses = new ConcurrentHashMap<>();
    private final Deque<StatusEventItem> recentEvents = new ConcurrentLinkedDeque<>();
    private final AtomicLong eventSeq = new AtomicLong(0);
    private final Object kafkaAdminMonitor = new Object();
    private final AtomicBoolean stopping = new AtomicBoolean(false);
    private AdminClient kafkaAdminClient;

    public ConsoleSystemStatusService(
            ConsoleMaintenanceApplicationService maintenanceService,
            MaintenanceStateHolder maintenanceStateHolder,
            ObjectProvider<CircuitBreakerRegistry> circuitBreakerRegistryProvider,
            ObjectProvider<OrchestratorInternalRestClient> orchestratorClientProvider,
            ObjectProvider<TriggerInternalRestClient> triggerClientProvider,
            Map<String, HealthContributor> healthContributors,
            Map<String, ReactiveHealthContributor> reactiveHealthContributors,
            ObjectProvider<KafkaAdmin> kafkaAdminProvider,
            ObjectProvider<ConsoleClusterDiagnosticMapper> diagnosticMapperProvider,
            ObjectProvider<TenantIdResolver> tenantIdResolverProvider,
            ObjectProvider<TenantMapper> tenantMapperProvider,
            ObjectProvider<TenantDatabaseContext> tenantDatabaseContextProvider,
            ObjectProvider<ConsoleResourceSchedulerProperties> resourceSchedulerPropertiesProvider,
            ObjectProvider<BatchDateTimeSupport> dateTimeSupportProvider) {
        this.maintenanceService = maintenanceService;
        this.maintenanceStateHolder = maintenanceStateHolder;
        this.circuitBreakerRegistryProvider = circuitBreakerRegistryProvider;
        this.orchestratorClientProvider = orchestratorClientProvider;
        this.triggerClientProvider = triggerClientProvider;
        this.healthContributors = healthContributors == null ? Map.of() : Map.copyOf(healthContributors);
        this.reactiveHealthContributors =
                reactiveHealthContributors == null ? Map.of() : Map.copyOf(reactiveHealthContributors);
        this.kafkaAdminProvider = kafkaAdminProvider;
        this.diagnosticMapperProvider = diagnosticMapperProvider;
        this.tenantIdResolverProvider = tenantIdResolverProvider;
        this.tenantMapperProvider = tenantMapperProvider;
        this.tenantDatabaseContextProvider = tenantDatabaseContextProvider;
        this.resourceSchedulerPropertiesProvider = resourceSchedulerPropertiesProvider;
        this.dateTimeSupportProvider = dateTimeSupportProvider;
    }

    @PreDestroy
    void closeKafkaAdminClient() {
        stopping.set(true);
        synchronized (kafkaAdminMonitor) {
            if (kafkaAdminClient != null) {
                try {
                    kafkaAdminClient.close(Duration.ofSeconds(2));
                } catch (Exception ex) {
                    log.debug(
                            "closing system-status kafka admin client failed: {}",
                            SwallowedExceptionLogger.summary(ex));
                }
                kafkaAdminClient = null;
            }
        }
    }

    /** 读取当前平台服务状态；tenantId 可选，传入时附加当前租户的 Worker 集群在线摘要。 */
    public ConsoleSystemStatusResponse status(String requestedTenantId, boolean forceRefresh) {
        Instant now = nowInstant();
        MaintenanceStatusResponse maintenance = maintenanceService.status();
        CachedPlatformSnapshot platform = loadPlatformSnapshot(now, maintenance, forceRefresh);

        List<ComponentStatusItem> components =
                new ArrayList<>(platform.components().size() + 1);
        for (ComponentStatusItem item : platform.components()) {
            components.add(applyMaintenanceOverlay(item, maintenance));
        }
        ComponentStatusItem workerItem = loadWorkerComponent(requestedTenantId, now, maintenance, forceRefresh);
        if (workerItem != null) {
            components.add(workerItem);
        }

        String overall = computeOverallStatus(components, maintenance);
        List<StatusEventItem> events = buildVisibleEvents(maintenance, now);
        return new ConsoleSystemStatusResponse(
                overall,
                platform.checkedAt().toString(),
                CACHE_TTL_SECONDS,
                maintenance,
                List.copyOf(components),
                events);
    }

    private CachedPlatformSnapshot loadPlatformSnapshot(
            Instant now, MaintenanceStatusResponse maintenance, boolean forceRefresh) {
        CachedPlatformSnapshot cached = platformCache.get();
        if (cached != null) {
            Duration age = Duration.between(cached.checkedAt(), now);
            boolean withinTtl = age.compareTo(CACHE_TTL) < 0;
            boolean withinForceGuard = age.compareTo(MIN_FORCE_REFRESH_INTERVAL) < 0;
            if ((!forceRefresh && withinTtl) || (forceRefresh && withinForceGuard)) {
                return cached;
            }
        }
        List<ComponentStatusItem> probed = probePlatformComponents(now, maintenance);
        CachedPlatformSnapshot refreshed = new CachedPlatformSnapshot(now, List.copyOf(probed));
        platformCache.set(refreshed);
        recordTransitions(probed, now);
        return refreshed;
    }

    private List<ComponentStatusItem> probePlatformComponents(Instant now, MaintenanceStatusResponse maintenance) {
        String checkedAt = now.toString();
        List<ComponentStatusItem> items = new ArrayList<>(6);

        // 1. 控制面：Console API / Orchestrator / Trigger
        String consoleStatus = maintenanceStateHolder.sharedStateAvailable() ? STATUS_OPERATIONAL : STATUS_DEGRADED;
        items.add(new ComponentStatusItem(
                "console-api", GROUP_CONTROL_PLANE, consoleStatus, null, null, null, checkedAt));
        items.add(probeDownstreamControlPlane("orchestrator", orchestratorClientProvider.getIfAvailable(), checkedAt));
        items.add(probeDownstreamControlPlane("trigger", triggerClientProvider.getIfAvailable(), checkedAt));

        // 2. 基础设施：数据库 / Redis / Kafka / 对象存储
        items.add(probeDatabase(checkedAt));
        items.add(probeRedis(checkedAt));
        items.add(probeKafka(checkedAt));
        items.add(probeObjectStore(checkedAt));

        return items;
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
                String status = "HALF_OPEN".equals(cbState) ? STATUS_DEGRADED : STATUS_OPERATIONAL;
                return new ComponentStatusItem(code, GROUP_CONTROL_PLANE, status, cbState, null, null, checkedAt);
            }
            if ("OUT_OF_SERVICE".equalsIgnoreCase(healthStatus) || "DOWN".equalsIgnoreCase(healthStatus)) {
                return new ComponentStatusItem(
                        code, GROUP_CONTROL_PLANE, STATUS_OUTAGE, cbState, null, null, checkedAt);
            }
            return new ComponentStatusItem(code, GROUP_CONTROL_PLANE, STATUS_DEGRADED, cbState, null, null, checkedAt);
        } catch (Exception ex) {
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
                    "database", GROUP_INFRASTRUCTURE, STATUS_UNKNOWN, null, null, null, checkedAt);
        }
        if (isDown(dbHealth)) {
            return new ComponentStatusItem(
                    "database", GROUP_INFRASTRUCTURE, STATUS_OUTAGE, null, null, null, checkedAt);
        }
        if (isDown(hikariHealth) || isDegraded(dbHealth) || isDegraded(hikariHealth)) {
            return new ComponentStatusItem(
                    "database", GROUP_INFRASTRUCTURE, STATUS_DEGRADED, null, null, null, checkedAt);
        }
        return new ComponentStatusItem(
                "database", GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, null, null, null, checkedAt);
    }

    private ComponentStatusItem probeRedis(String checkedAt) {
        String cbState = readCircuitBreakerState("console-redis-rate-limit");
        if ("OPEN".equals(cbState) || "FORCED_OPEN".equals(cbState)) {
            return new ComponentStatusItem(
                    "redis", GROUP_INFRASTRUCTURE, STATUS_OUTAGE, cbState, null, null, checkedAt);
        }
        Health redisHealth = runFirstMatchingIndicator("redis");
        if (redisHealth == null) {
            String status = "HALF_OPEN".equals(cbState) ? STATUS_DEGRADED : STATUS_UNKNOWN;
            return new ComponentStatusItem("redis", GROUP_INFRASTRUCTURE, status, cbState, null, null, checkedAt);
        }
        if (isDown(redisHealth)) {
            return new ComponentStatusItem(
                    "redis", GROUP_INFRASTRUCTURE, STATUS_OUTAGE, cbState, null, null, checkedAt);
        }
        if (isDegraded(redisHealth) || "HALF_OPEN".equals(cbState)) {
            return new ComponentStatusItem(
                    "redis", GROUP_INFRASTRUCTURE, STATUS_DEGRADED, cbState, null, null, checkedAt);
        }
        return new ComponentStatusItem(
                "redis", GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, cbState, null, null, checkedAt);
    }

    private ComponentStatusItem probeKafka(String checkedAt) {
        KafkaAdmin adminConfig = kafkaAdminProvider == null ? null : kafkaAdminProvider.getIfAvailable();
        if (adminConfig == null) {
            return new ComponentStatusItem("kafka", GROUP_INFRASTRUCTURE, STATUS_UNKNOWN, null, null, null, checkedAt);
        }
        try {
            AdminClient client = getOrCreateKafkaAdminClient(adminConfig);
            if (client == null) {
                return new ComponentStatusItem(
                        "kafka", GROUP_INFRASTRUCTURE, STATUS_UNKNOWN, null, null, null, checkedAt);
            }
            Collection<Node> nodes = client.describeCluster(
                            new DescribeClusterOptions().timeoutMs(KAFKA_PROBE_TIMEOUT_MS))
                    .nodes()
                    .get(KAFKA_PROBE_TIMEOUT_MS + 500L, TimeUnit.MILLISECONDS);
            if (nodes == null || nodes.isEmpty()) {
                return new ComponentStatusItem(
                        "kafka", GROUP_INFRASTRUCTURE, STATUS_OUTAGE, null, null, null, checkedAt);
            }
            return new ComponentStatusItem(
                    "kafka", GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, null, null, null, checkedAt);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new ComponentStatusItem("kafka", GROUP_INFRASTRUCTURE, STATUS_UNKNOWN, null, null, null, checkedAt);
        } catch (Exception ex) {
            log.debug("system status kafka probe failed: {}", SwallowedExceptionLogger.summary(ex));
            return new ComponentStatusItem("kafka", GROUP_INFRASTRUCTURE, STATUS_OUTAGE, null, null, null, checkedAt);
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
                if (props == null || props.isEmpty()) {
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
                    "object-store", GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, null, null, null, checkedAt);
        }
        if (isDown(s3Health)) {
            return new ComponentStatusItem(
                    "object-store", GROUP_INFRASTRUCTURE, STATUS_OUTAGE, null, null, null, checkedAt);
        }
        if (isDegraded(s3Health)) {
            return new ComponentStatusItem(
                    "object-store", GROUP_INFRASTRUCTURE, STATUS_DEGRADED, null, null, null, checkedAt);
        }
        return new ComponentStatusItem(
                "object-store", GROUP_INFRASTRUCTURE, STATUS_OPERATIONAL, null, null, null, checkedAt);
    }

    private ComponentStatusItem loadWorkerComponent(
            String requestedTenantId, Instant now, MaintenanceStatusResponse maintenance, boolean forceRefresh) {
        ConsoleClusterDiagnosticMapper mapper = diagnosticMapperProvider.getIfAvailable();
        if (mapper == null) {
            return null;
        }
        String resolvedTenant = resolveTenantIdSafely(requestedTenantId);
        if (EmptyValues.isBlank(resolvedTenant)) {
            return new ComponentStatusItem("workers", GROUP_WORKERS, STATUS_UNKNOWN, null, null, null, now.toString());
        }
        CachedWorkerSnapshot cached = workerCache.get(resolvedTenant);
        if (cached != null) {
            Duration age = Duration.between(cached.checkedAt(), now);
            boolean withinTtl = age.compareTo(CACHE_TTL) < 0;
            boolean withinForceGuard = age.compareTo(MIN_FORCE_REFRESH_INTERVAL) < 0;
            if ((!forceRefresh && withinTtl) || (forceRefresh && withinForceGuard)) {
                return applyMaintenanceOverlay(cached.item(), maintenance);
            }
        }
        try {
            WorkerCapacityTotals dedicated = sumWorkerCapacity(mapper.workerGroupCapacity(resolvedTenant));
            String fallbackTenant = resolveActiveSharedFallbackTenant(resolvedTenant);
            WorkerCapacityTotals shared = WorkerCapacityTotals.ZERO;
            if (EmptyValues.hasText(fallbackTenant)) {
                shared = querySharedWorkerCapacity(mapper, resolvedTenant, fallbackTenant);
            }

            // 与 ConsoleOpsQueryService / ConsoleTenantReadinessService / DefaultWorkerSelector 口径一致：
            // 当平台配置了默认共享池且当前租户允许共享回退时，共享池 ONLINE 执行器共同承担当前租户可执行容量。
            long effectiveOnline = dedicated.online() + shared.online();
            long effectiveTotal = dedicated.total() + shared.online();
            boolean anyDraining = dedicated.draining() > 0L || (dedicated.online() <= 0L && shared.draining() > 0L);

            String status;
            if (effectiveOnline > 0L) {
                status = anyDraining ? STATUS_DEGRADED : STATUS_OPERATIONAL;
            } else if (dedicated.total() > 0L || shared.total() > 0L) {
                status = STATUS_OUTAGE;
            } else {
                status = STATUS_UNKNOWN;
            }
            ComponentStatusItem item = new ComponentStatusItem(
                    "workers",
                    GROUP_WORKERS,
                    status,
                    null,
                    Math.toIntExact(Math.min(Integer.MAX_VALUE, effectiveOnline)),
                    Math.toIntExact(Math.min(Integer.MAX_VALUE, effectiveTotal)),
                    now.toString());
            if (workerCache.size() >= MAX_TENANT_WORKER_CACHE) {
                workerCache.clear();
            }
            workerCache.put(resolvedTenant, new CachedWorkerSnapshot(now, item));
            return applyMaintenanceOverlay(item, maintenance);
        } catch (Exception ex) {
            log.debug("system status worker query failed: {}", SwallowedExceptionLogger.summary(ex));
            return new ComponentStatusItem("workers", GROUP_WORKERS, STATUS_UNKNOWN, null, null, null, now.toString());
        }
    }

    private String resolveActiveSharedFallbackTenant(String tenantId) {
        ConsoleResourceSchedulerProperties props = resourceSchedulerPropertiesProvider == null
                ? null
                : resourceSchedulerPropertiesProvider.getIfAvailable();
        String configuredFallback = props == null ? "" : props.getSharedTenantFallback();
        String fallbackTenant = configuredFallback == null ? "" : configuredFallback.trim();
        if (EmptyValues.isBlank(fallbackTenant) || fallbackTenant.equals(tenantId)) {
            return null;
        }
        TenantMapper tenantMapper = tenantMapperProvider == null ? null : tenantMapperProvider.getIfAvailable();
        if (tenantMapper != null) {
            TenantRow tenant = tenantMapper.selectByTenantId(tenantId);
            if (tenant != null && Boolean.FALSE.equals(tenant.allowSharedWorkerFallback())) {
                return null;
            }
        }
        return fallbackTenant;
    }

    private WorkerCapacityTotals querySharedWorkerCapacity(
            ConsoleClusterDiagnosticMapper mapper, String originalTenantId, String fallbackTenantId) {
        TenantDatabaseContext dbContext =
                tenantDatabaseContextProvider == null ? null : tenantDatabaseContextProvider.getIfAvailable();
        if (dbContext != null) {
            dbContext.bind(fallbackTenantId);
        }
        try {
            return sumWorkerCapacity(mapper.workerGroupCapacity(fallbackTenantId));
        } finally {
            if (dbContext != null) {
                dbContext.bind(originalTenantId);
            }
        }
    }

    private static WorkerCapacityTotals sumWorkerCapacity(List<WorkerGroupCapacityView> groups) {
        long total = 0L;
        long online = 0L;
        long draining = 0L;
        long offline = 0L;
        if (groups != null) {
            for (WorkerGroupCapacityView group : groups) {
                total += group.totalWorkers();
                online += group.onlineWorkers();
                draining += group.drainingWorkers();
                offline += group.offlineWorkers();
            }
        }
        return new WorkerCapacityTotals(total, online, draining, offline);
    }

    private String resolveTenantIdSafely(String requestedTenantId) {
        TenantIdResolver resolver = tenantIdResolverProvider.getIfAvailable();
        if (resolver == null) {
            return EmptyValues.isBlank(requestedTenantId) ? null : requestedTenantId.trim();
        }
        try {
            return resolver.resolveTenant(requestedTenantId);
        } catch (Exception ex) {
            return null;
        }
    }

    private ComponentStatusItem applyMaintenanceOverlay(
            ComponentStatusItem item, MaintenanceStatusResponse maintenance) {
        if (maintenance == null || !maintenance.active()) {
            return item;
        }
        List<String> affected = maintenance.affectedServices();
        boolean wholeSiteMaintenance = affected == null || affected.isEmpty();
        boolean explicitlyAffected = !wholeSiteMaintenance
                && affected.stream().anyMatch(svc -> svc != null && svc.equalsIgnoreCase(item.code()));
        if ((wholeSiteMaintenance && "console-api".equals(item.code())) || explicitlyAffected) {
            return new ComponentStatusItem(
                    item.code(),
                    item.group(),
                    STATUS_MAINTENANCE,
                    item.circuitBreakerState(),
                    item.activeCount(),
                    item.totalCount(),
                    item.checkedAt());
        }
        return item;
    }

    private String computeOverallStatus(List<ComponentStatusItem> components, MaintenanceStatusResponse maintenance) {
        boolean activeFullFreeze = maintenance != null && maintenance.active() && !maintenance.readOnly();
        if (activeFullFreeze) {
            return OVERALL_MAINTENANCE;
        }
        int outageCount = 0;
        boolean coreOutage = false;
        boolean hasDegraded = false;
        for (ComponentStatusItem item : components) {
            if (STATUS_OUTAGE.equals(item.status())) {
                outageCount++;
                if (CORE_COMPONENTS.contains(item.code())) {
                    coreOutage = true;
                }
            } else if (STATUS_DEGRADED.equals(item.status())) {
                hasDegraded = true;
            }
        }
        if (coreOutage || outageCount >= 2) {
            return OVERALL_MAJOR_OUTAGE;
        }
        if (outageCount == 1) {
            return OVERALL_PARTIAL_OUTAGE;
        }
        if (maintenance != null && maintenance.active()) {
            return OVERALL_MAINTENANCE;
        }
        if (hasDegraded) {
            return OVERALL_DEGRADED;
        }
        return OVERALL_OPERATIONAL;
    }

    private void recordTransitions(List<ComponentStatusItem> components, Instant now) {
        for (ComponentStatusItem item : components) {
            String previous = lastObservedStatuses.put(item.code(), item.status());
            if (previous == null) {
                if (STATUS_OUTAGE.equals(item.status()) || STATUS_DEGRADED.equals(item.status())) {
                    pushEvent(item.code(), STATUS_OPERATIONAL, item.status(), now);
                }
                continue;
            }
            if (!previous.equals(item.status())) {
                pushEvent(item.code(), previous, item.status(), now);
            }
        }
    }

    private void pushEvent(String componentCode, String fromStatus, String toStatus, Instant occurredAt) {
        String severity;
        if (STATUS_OUTAGE.equals(toStatus)) {
            severity = "danger";
        } else if (STATUS_DEGRADED.equals(toStatus)) {
            severity = "warning";
        } else {
            severity = "info";
        }
        String summary = componentCode + ": " + fromStatus + " -> " + toStatus;
        StatusEventItem event = new StatusEventItem(
                "evt-" + eventSeq.incrementAndGet(),
                componentCode,
                fromStatus,
                toStatus,
                severity,
                summary,
                occurredAt.toString());
        recentEvents.addFirst(event);
        while (recentEvents.size() > MAX_RECENT_EVENTS) {
            recentEvents.pollLast();
        }
    }

    private List<StatusEventItem> buildVisibleEvents(MaintenanceStatusResponse maintenance, Instant now) {
        List<StatusEventItem> result = new ArrayList<>(recentEvents.size() + 1);
        if (maintenance != null && maintenance.enabled()) {
            String toStatus = maintenance.active() ? STATUS_MAINTENANCE : "SCHEDULED";
            String severity = maintenance.active() && !maintenance.readOnly() ? "danger" : "warning";
            String summary = EmptyValues.isNotBlank(maintenance.message())
                    ? maintenance.message()
                    : (maintenance.active() ? "MAINTENANCE_ACTIVE" : "MAINTENANCE_SCHEDULED");
            String occurredAt =
                    EmptyValues.isNotBlank(maintenance.updatedAt()) ? maintenance.updatedAt() : now.toString();
            result.add(new StatusEventItem(
                    "maintenance-" + maintenance.version(),
                    "console-api",
                    STATUS_OPERATIONAL,
                    toStatus,
                    severity,
                    summary,
                    occurredAt));
        }
        result.addAll(recentEvents);
        return List.copyOf(result);
    }

    private Health runFirstMatchingIndicator(String... keywords) {
        for (Map.Entry<String, HealthContributor> entry : healthContributors.entrySet()) {
            String beanName = entry.getKey().toLowerCase(Locale.ROOT);
            for (String kw : keywords) {
                if (beanName.contains(kw.toLowerCase(Locale.ROOT))) {
                    Health evaluated = evaluateContributor(entry.getKey(), entry.getValue());
                    if (evaluated != null) {
                        return evaluated;
                    }
                }
            }
        }
        for (Map.Entry<String, ReactiveHealthContributor> entry : reactiveHealthContributors.entrySet()) {
            String beanName = entry.getKey().toLowerCase(Locale.ROOT);
            for (String kw : keywords) {
                if (beanName.contains(kw.toLowerCase(Locale.ROOT))) {
                    try {
                        Health evaluated = evaluateContributor(
                                entry.getKey(), entry.getValue().asHealthContributor());
                        if (evaluated != null) {
                            return evaluated;
                        }
                    } catch (Exception ex) {
                        log.debug(
                                "reactive health contributor {} threw exception: {}",
                                entry.getKey(),
                                SwallowedExceptionLogger.summary(ex));
                        return Health.down().build();
                    }
                }
            }
        }
        return null;
    }

    private Health evaluateContributor(String name, HealthContributor contributor) {
        if (contributor instanceof HealthIndicator indicator) {
            try {
                return indicator.health();
            } catch (Exception ex) {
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

    private Instant nowInstant() {
        BatchDateTimeSupport support = dateTimeSupportProvider.getIfAvailable();
        return support != null ? support.nowInstant() : Instant.now();
    }

    private record CachedPlatformSnapshot(Instant checkedAt, List<ComponentStatusItem> components) {}

    private record CachedWorkerSnapshot(Instant checkedAt, ComponentStatusItem item) {}

    private record WorkerCapacityTotals(long total, long online, long draining, long offline) {
        static final WorkerCapacityTotals ZERO = new WorkerCapacityTotals(0L, 0L, 0L, 0L);
    }
}
