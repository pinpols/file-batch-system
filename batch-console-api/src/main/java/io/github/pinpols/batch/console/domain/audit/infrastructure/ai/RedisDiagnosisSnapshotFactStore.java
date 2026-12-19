package io.github.pinpols.batch.console.domain.audit.infrastructure.ai;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;

import lombok.extern.slf4j.Slf4j;

import io.github.pinpols.batch.common.logging.LogSanitizer;
import io.github.pinpols.batch.common.logging.SwallowedExceptionLogger;
import io.github.pinpols.batch.common.redis.BatchRedisKeys;
import io.github.pinpols.batch.common.utils.EmptyValues;
import io.github.pinpols.batch.console.application.audit.diagnosis.ConsoleAiDiagnosisSnapshotRegistry;

/**
 * 基于 Redis 的诊断快照执行事实共享存储（R5 多节点共享）。
 *
 * <p>使任意 Console 副本提交反馈时都能读取产出诊断快照节点记录的权威 {@code modelInvoked}/{@code degraded} 事实；
 * Redis 异常时降级为空并返回本地缓存，不阻断只读诊断链路。
 */
@Slf4j
public final class RedisDiagnosisSnapshotFactStore implements ConsoleAiDiagnosisSnapshotRegistry.SharedStore {

    private static final String DELIMITER = ",";

    private final StringRedisTemplate redisTemplate;

    public RedisDiagnosisSnapshotFactStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
    }

    @Override
    public void save(String key, ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact fact, Duration ttl) {
        if (EmptyValues.isBlank(key) || fact == null || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return;
        }
        String redisKey = BatchRedisKeys.CONSOLE_AI_DIAGNOSIS_SNAPSHOT_PREFIX + key;
        String payload = encode(fact);
        try {
            redisTemplate.opsForValue().set(redisKey, payload, ttl);
        } catch (RuntimeException ex) {
            log.warn(
                    "Failed to persist diagnosis snapshot execution fact to Redis: key={}, cause={}",
                    LogSanitizer.value(redisKey),
                    SwallowedExceptionLogger.summary(ex));
        }
    }

    @Override
    public Optional<ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact> find(String key) {
        if (EmptyValues.isBlank(key)) {
            return Optional.empty();
        }
        String redisKey = BatchRedisKeys.CONSOLE_AI_DIAGNOSIS_SNAPSHOT_PREFIX + key;
        try {
            String payload = redisTemplate.opsForValue().get(redisKey);
            return decode(payload);
        } catch (RuntimeException ex) {
            log.warn(
                    "Failed to read diagnosis snapshot execution fact from Redis: key={}, cause={}",
                    LogSanitizer.value(redisKey),
                    SwallowedExceptionLogger.summary(ex));
            return Optional.empty();
        }
    }

    private static String encode(ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact fact) {
        return (fact.modelInvoked() ? "1" : "0")
                + DELIMITER
                + (fact.degraded() ? "1" : "0")
                + DELIMITER
                + fact.expiresAt().toEpochMilli();
    }

    private static Optional<ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact> decode(String payload) {
        if (EmptyValues.isBlank(payload)) {
            return Optional.empty();
        }
        String[] parts = payload.split(DELIMITER, -1);
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            boolean modelInvoked = "1".equals(parts[0]);
            boolean degraded = "1".equals(parts[1]);
            Instant expiresAt = Instant.ofEpochMilli(Long.parseLong(parts[2]));
            return Optional.of(new ConsoleAiDiagnosisSnapshotRegistry.ExecutionFact(modelInvoked, degraded, expiresAt));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }
}
