package io.github.pinpols.batch.console.domain.ops.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.pinpols.batch.console.domain.ops.application.IntakeDigestEstimator.DigestAssessment;
import io.github.pinpols.batch.console.domain.ops.application.IntakeDigestEstimator.DigestRiskLevel;

@DisplayName("入口受理与消化能力联动估算器")
class IntakeDigestEstimatorTest {

    @Test
    @DisplayName("预计消化耗时超过业务截止时间时触发 CRITICAL 并建议评估反压")
    void shouldReturnCriticalWhenDrainExceedsCutoff() {
        DigestAssessment assessment = IntakeDigestEstimator.assess(120, 4, 2, 45);
        assertThat(assessment.estimatedDrainMinutes()).isEqualTo(60);
        assertThat(assessment.level()).isEqualTo(DigestRiskLevel.CRITICAL);
        assertThat(assessment.suggestBackpressureReview()).isTrue();
    }

    @Test
    @DisplayName("消化压力达到 70% 及以上时触发 WARNING")
    void shouldReturnWarningWhenPressureReachesThreshold() {
        DigestAssessment assessment = IntakeDigestEstimator.assess(40, 2, 2, 50);
        assertThat(assessment.estimatedDrainMinutes()).isEqualTo(40);
        assertThat(assessment.pressurePct()).isEqualTo(80);
        assertThat(assessment.level()).isEqualTo(DigestRiskLevel.WARNING);
        assertThat(assessment.suggestBackpressureReview()).isFalse();
    }

    @Test
    @DisplayName("无积压时返回 IDLE，在线槽位归零且有积压时返回 CRITICAL")
    void shouldHandleIdleAndZeroSlots() {
        assertThat(IntakeDigestEstimator.assess(0, 8, 2, 60).level()).isEqualTo(DigestRiskLevel.IDLE);
        assertThat(IntakeDigestEstimator.assess(3, 0, 2, 180).level()).isEqualTo(DigestRiskLevel.CRITICAL);
    }
}
