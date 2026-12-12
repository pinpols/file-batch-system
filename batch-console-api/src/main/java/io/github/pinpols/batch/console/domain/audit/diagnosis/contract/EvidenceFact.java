package io.github.pinpols.batch.console.domain.audit.diagnosis.contract;

import java.time.Instant;
import java.util.Objects;

/**
 * 不可变诊断事实项。
 *
 * <p>每项事实可追溯至来源、观察时间、采集时间与有效期；仅承载受控字典码与标量值，不承载自由文本日志或业务行。
 */
public record EvidenceFact(
        String id,
        String code,
        FactAvailability availability,
        String value,
        String source,
        Instant observedAt,
        Instant collectedAt,
        Instant validUntil) {

    public EvidenceFact {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(code, "code must not be null");
        Objects.requireNonNull(availability, "availability must not be null");
    }

    public boolean isKnown() {
        return availability == FactAvailability.KNOWN;
    }

    public boolean isExpiredAt(Instant now) {
        return validUntil != null && now != null && now.isAfter(validUntil);
    }
}
