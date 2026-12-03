package io.github.pinpols.batch.orchestrator.infrastructure.quota;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.config.BatchTimezoneProvider;
import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.redis.BatchRedisKeys;
import io.github.pinpols.batch.common.time.BatchDateTimeSupport;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.orchestrator.application.scheduler.QuotaRuntimeStateService;
import io.github.pinpols.batch.orchestrator.config.QuotaProperties;
import io.github.pinpols.batch.orchestrator.domain.scheduling.QuotaResetPolicy;
import io.github.pinpols.batch.orchestrator.domain.scheduling.ResourceCheck;
import io.github.pinpols.batch.orchestrator.infrastructure.redis.OrchestratorRedisSupport;

/**
 * Redis Lua 脚本实现的 quota 状态服务。{@code batch.quota.runtime-store=redis}（默认）启用。
 *
 * <p><b>关键设计</b>：
 *
 * <ul>
 *   <li>每 (tenant, scope, owner) 对应一个 Redis Hash（key 见 {@link BatchRedisKeys#quotaState(String,
 *       String, String)}），字段含 peakBorrowedCount / windowStartedAt / windowExpiresAt / lastResetAt /
 *       quotaResetPolicy。
 *   <li>{@link #evaluateAndReserve} 走单条 Lua 脚本——窗口判定、peak CAS 抬升、TTL 续命一次原子完成； 多 orchestrator
 *       实例并发也不会互相覆盖。
 *   <li>时区敏感的 calendarDay 边界由 Java 侧用 {@link BatchTimezoneProvider} 计算后透传给 Lua， 避免 Lua server
 *       时区与平台默认时区不一致。
 *   <li>窗口 TTL = 窗口剩余时长 + 60s 缓冲，过期自动回收，不需要后台 reconcile 调度器。
 *   <li>Redis 故障默认 fail-closed（返回不可用 + WARN）：协调后端不可用时不能绕过租户配额；本地联调如确有需要可显式设为 FAIL_OPEN。
 * </ul>
 *
 * <p><b>租户索引</b>：成功 reserve 后把 owner 标识 SADD 入 {@link BatchRedisKeys#quotaStateIndex(String)}， 供
 * console / snapshot 调度器按租户列出所有 owner，避免全库 SCAN。
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "batch.quota.runtime-store", havingValue = "redis", matchIfMissing = true)
public class RedisQuotaRuntimeStateService implements QuotaRuntimeStateService {

    // 索引项 ttl：14 天，足以覆盖任何业务窗口；过期由 Redis 自然清理
    private static final Duration INDEX_TTL = Duration.ofDays(14);

    // Lua 脚本：evaluateAndReserve 的原子实现
    // 返回值: [allowed(1/0), peakBorrowedCount, windowStartedAtMillis, windowExpiresAtMillis]
    private static final String EVAL_RESERVE_SCRIPT = """
      local nowMillis = tonumber(ARGV[1])
      local baseCap = tonumber(ARGV[2])
      local burst = tonumber(ARGV[3])
      local requested = tonumber(ARGV[4])
      local currentActive = tonumber(ARGV[5])
      local policy = ARGV[6]
      local calendarStart = tonumber(ARGV[7])
      local calendarEnd = tonumber(ARGV[8])
      local slidingHours = tonumber(ARGV[9])
      local key = KEYS[1]

      local fields = redis.call('HMGET', key,
        'peakBorrowedCount','windowStartedAt','windowExpiresAt','lastResetAt','quotaResetPolicy')
      local peak = tonumber(fields[1]) or 0
      local winStart = tonumber(fields[2])
      local winEnd = tonumber(fields[3])
      local lastReset = tonumber(fields[4])
      local prevPolicy = fields[5]

      local needsWrite = false
      if prevPolicy ~= policy then
        needsWrite = true
      end

      if policy == 'CALENDAR_DAY' then
        if (not winStart) or winStart ~= calendarStart or (not winEnd) or nowMillis >= winEnd then
          winStart = calendarStart
          winEnd = calendarEnd
          peak = 0
          lastReset = nowMillis
          needsWrite = true
        end
      elseif policy == 'SLIDING_WINDOW' then
        if (not winStart) or (not winEnd) or nowMillis >= winEnd then
          winStart = nowMillis
          winEnd = nowMillis + slidingHours * 3600000
          peak = 0
          lastReset = nowMillis
          needsWrite = true
        end
      end

      local borrowed = currentActive + requested - baseCap
      if borrowed < 0 then borrowed = 0 end

      local allowed = 1
      if borrowed > burst then
        allowed = 0
      elseif borrowed > peak then
        peak = borrowed
        needsWrite = true
      end

      if needsWrite then
        redis.call('HSET', key,
          'peakBorrowedCount', peak,
          'windowStartedAt', winStart or 0,
          'windowExpiresAt', winEnd or 0,
          'lastResetAt', lastReset or nowMillis,
          'quotaResetPolicy', policy,
          'updatedAt', nowMillis)
        if winEnd and winEnd > nowMillis then
          local ttl = (winEnd - nowMillis) + 60000
          redis.call('PEXPIRE', key, ttl)
        end
      end

      return { allowed, peak, winStart or 0, winEnd or 0 }
      """;

    // describe 只读不写，但仍要触发窗口过期判定（在脚本里）。简化：直接 HGETALL，过期由 evaluateAndReserve 触发
    // 同步重置；这里只做 nowMillis < windowExpiresAt 时返回真实数据，否则视为已过期返回零值。

    private final OrchestratorRedisSupport redis;
    private final BatchTimezoneProvider timezoneProvider;

    /** Redis 故障策略：FAIL_CLOSED 保证控制面不绕过租户配额；本地兼容可显式设为 FAIL_OPEN。 */
    private final String redisFailureMode;

    public RedisQuotaRuntimeStateService(OrchestratorRedisSupport redis, BatchTimezoneProvider timezoneProvider) {
        this(redis, timezoneProvider, new QuotaProperties());
    }

    @Autowired
    public RedisQuotaRuntimeStateService(
            OrchestratorRedisSupport redis, BatchTimezoneProvider timezoneProvider, QuotaProperties quotaProperties) {
        this.redis = redis;
        this.timezoneProvider = timezoneProvider;
        String configuredMode = quotaProperties.getRedis().getFailureMode();
        this.redisFailureMode = EmptyValues.hasText(configuredMode) ? configuredMode.trim() : "FAIL_CLOSED";
    }

    @Override
    public ResourceCheck evaluateAndReserve(QuotaReservationRequest request) {
        QuotaReservationSupport.Precheck precheck = QuotaReservationSupport.precheck(request);
        if (!precheck.applicable()) {
            return ResourceCheck.allow();
        }
        Optional<ResourceCheck> staticCheck = QuotaReservationSupport.resolveStaticReservation(
                request, precheck, RedisQuotaRuntimeStateService::waitForCapacity);
        if (staticCheck.isPresent()) {
            return staticCheck.get();
        }
        ReservationWindow window = reservationWindow(precheck.policy());
        int slidingHours = Math.max(1, request.policy().slidingWindowHours());
        String key = BatchRedisKeys.quotaState(
                request.owner().tenantId(),
                request.owner().quotaScope(),
                request.owner().ownerCode());
        List<Object> result;
        try {
            result = reserveRuntimeCapacity(request, precheck, window, key, slidingHours);
        } catch (DataAccessException ex) {
            return handleReservationBackendFailure(request, ex);
        }
        if (EmptyValues.isEmpty(result)) {
            return ResourceCheck.allow();
        }
        long allowed = parseLong(asString(result.get(0)));
        if (allowed != 1L) {
            return waitForCapacity(request);
        }

        indexReservedOwner(request);
        return ResourceCheck.allow();
    }

    private ReservationWindow reservationWindow(QuotaResetPolicy policy) {
        Instant now = BatchDateTimeSupport.utcNow();
        long nowMillis = now.toEpochMilli();
        long calendarStartMillis = 0L;
        long calendarEndMillis = 0L;
        if (policy == QuotaResetPolicy.CALENDAR_DAY) {
            ZonedDateTime nowZdt = now.atZone(timezoneProvider.defaultZone());
            Instant start = QuotaResetPolicy.startOfCalendarDay(nowZdt).toInstant();
            Instant end = start.plus(Duration.ofDays(1));
            calendarStartMillis = start.toEpochMilli();
            calendarEndMillis = end.toEpochMilli();
        }
        return new ReservationWindow(nowMillis, calendarStartMillis, calendarEndMillis);
    }

    private List<Object> reserveRuntimeCapacity(
            QuotaReservationRequest request,
            QuotaReservationSupport.Precheck precheck,
            ReservationWindow window,
            String key,
            int slidingHours) {
        String requestTimeMillis = Long.toString(window.nowMillis());
        int baseCap = request.policy().baseCap();
        List<Object> reservationResult = redis.evalList(
                EVAL_RESERVE_SCRIPT,
                key,
                requestTimeMillis,
                Integer.toString(baseCap),
                Integer.toString(precheck.normalizedBurst()),
                Integer.toString(precheck.normalizedRequested()),
                Long.toString(request.currentActiveCount()),
                precheck.policy().name(),
                Long.toString(window.calendarStartMillis()),
                Long.toString(window.calendarEndMillis()),
                Integer.toString(slidingHours));
        return reservationResult;
    }

    private ResourceCheck handleReservationBackendFailure(QuotaReservationRequest request, DataAccessException ex) {
        String tenantId = request.owner().tenantId();
        String quotaScope = request.owner().quotaScope();
        String ownerCode = request.owner().ownerCode();
        String causeSummary = SwallowedExceptionLogger.summary(ex);
        log.warn(
                "redis quota evaluateAndReserve failed; failureMode={}, tenant={}, scope={}, owner={}," + " cause={}",
                redisFailureMode,
                tenantId,
                quotaScope,
                ownerCode,
                causeSummary);
        if ("FAIL_OPEN".equalsIgnoreCase(redisFailureMode)) {
            return ResourceCheck.allow();
        }
        QuotaReservationRequest unavailableBackendRequest = new QuotaReservationRequest(
                request.owner(),
                request.policy(),
                request.currentActiveCount(),
                request.requestedCount(),
                new QuotaReservationReason("QUOTA_BACKEND_UNAVAILABLE", "quota coordination backend unavailable"));
        return waitForCapacity(unavailableBackendRequest);
    }

    private void indexReservedOwner(QuotaReservationRequest request) {
        // 命中即把 owner 加入租户索引，供 snapshot 调度器枚举
        try {
            String indexKey = BatchRedisKeys.quotaStateIndex(request.owner().tenantId());
            String indexEntry =
                    request.owner().quotaScope() + ":" + request.owner().ownerCode();
            StringRedisTemplate template = redis.redisTemplate();
            template.opsForSet().add(indexKey, indexEntry);
            template.expire(indexKey, INDEX_TTL);
        } catch (DataAccessException ex) {
            // 索引失败不影响主流程；snapshot 拿不到就等下次
            String causeSummary = SwallowedExceptionLogger.summary(ex);
            log.debug("redis quota index update failed: {}", causeSummary);
        }
    }

    private record ReservationWindow(long nowMillis, long calendarStartMillis, long calendarEndMillis) {}

    @Override
    public QuotaRuntimeSnapshot describe(QuotaDescribeRequest request) {
        String tenantId = request.owner().tenantId();
        String quotaScope = request.owner().quotaScope();
        String ownerCode = request.owner().ownerCode();
        int burstLimit = Math.max(0, request.burstLimit());
        QuotaResetPolicy policy = QuotaResetPolicy.from(request.quotaResetPolicy());

        if (!EmptyValues.hasText(tenantId) || !EmptyValues.hasText(quotaScope) || !EmptyValues.hasText(ownerCode)) {
            return QuotaRuntimeSnapshot.withoutWindow(policy.name(), burstLimit);
        }
        if (!policy.isRuntimeManaged() || burstLimit <= 0) {
            return QuotaRuntimeSnapshot.withoutWindow(policy.name(), burstLimit);
        }

        String key = BatchRedisKeys.quotaState(tenantId, quotaScope, ownerCode);
        Map<Object, Object> entries;
        try {
            entries = redis.entries(key);
        } catch (DataAccessException ex) {
            String safeTenantId = LogSanitizer.value(tenantId);
            String safeQuotaScope = LogSanitizer.value(quotaScope);
            String safeOwnerCode = LogSanitizer.value(ownerCode);
            String causeSummary = SwallowedExceptionLogger.summary(ex);
            log.warn(
                    "redis quota describe failed; returning empty snapshot: tenant={}, scope={}, owner={},"
                            + " cause={}",
                    safeTenantId,
                    safeQuotaScope,
                    safeOwnerCode,
                    causeSummary);
            return QuotaRuntimeSnapshot.withoutWindow(policy.name(), burstLimit);
        }
        if (EmptyValues.isEmpty(entries)) {
            return QuotaRuntimeSnapshot.withoutWindow(policy.name(), burstLimit);
        }

        return runtimeSnapshot(entries, policy, burstLimit);
    }

    private QuotaRuntimeSnapshot runtimeSnapshot(Map<Object, Object> entries, QuotaResetPolicy policy, int burstLimit) {
        long nowMillis = BatchDateTimeSupport.utcNow().toEpochMilli();
        String windowExpiresAt = asString(entries.get("windowExpiresAt"));
        long winEndMillis = parseLong(windowExpiresAt);
        String windowStartedAt = asString(entries.get("windowStartedAt"));
        long winStartMillis = parseLong(windowStartedAt);
        String lastResetAt = asString(entries.get("lastResetAt"));
        long lastResetMillis = parseLong(lastResetAt);
        String peakBorrowedCount = asString(entries.get("peakBorrowedCount"));
        int peak = (int) parseLong(peakBorrowedCount);
        if (winEndMillis > 0 && nowMillis >= winEndMillis) {
            // 窗口已过期：实际可用 burst 全量复位（Redis 端 TTL 到期会清掉，这里读路径同步语义）
            return new QuotaRuntimeSnapshot(
                    policy.name(),
                    burstLimit,
                    0,
                    burstLimit,
                    winStartMillis > 0 ? Instant.ofEpochMilli(winStartMillis) : null,
                    Instant.ofEpochMilli(winEndMillis),
                    lastResetMillis > 0 ? Instant.ofEpochMilli(lastResetMillis) : null);
        }
        int remaining = Math.max(0, burstLimit - peak);
        return new QuotaRuntimeSnapshot(
                policy.name(),
                burstLimit,
                peak,
                remaining,
                winStartMillis > 0 ? Instant.ofEpochMilli(winStartMillis) : null,
                winEndMillis > 0 ? Instant.ofEpochMilli(winEndMillis) : null,
                lastResetMillis > 0 ? Instant.ofEpochMilli(lastResetMillis) : null);
    }

    /** Redis 实现下窗口由 TTL 自动回收，无需调度器 reconcile。 */
    @Override
    public void reconcileExpiredStates(int slidingWindowHours) {
        // 无操作
    }

    private static long parseLong(String s) {
        if (EmptyValues.isBlank(s)) {
            return 0L;
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException ex) {
            SwallowedExceptionLogger.info(RedisQuotaRuntimeStateService.class, "catch:NumberFormatException", ex);

            return 0L;
        }
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private static ResourceCheck waitForCapacity(QuotaReservationRequest request) {
        QuotaReservationReason reason = request.reason();
        return ResourceCheck.waitForCapacity(
                reason == null ? null : reason.reasonCode(), reason == null ? null : reason.reasonMessage());
    }
}
