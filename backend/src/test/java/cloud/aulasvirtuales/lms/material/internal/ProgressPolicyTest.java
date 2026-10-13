package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ProgressPolicyTest {

    private static final Instant NOW = Instant.parse("2026-10-13T10:00:00Z");

    @Test
    void firstBeatIsCappedAtThirtySeconds() {
        assertThat(ProgressPolicy.effectiveDelta(120, null, NOW)).isEqualTo(30);
        assertThat(ProgressPolicy.effectiveDelta(15, null, NOW)).isEqualTo(15);
    }

    @Test
    void deltaCannotExceedRealElapsedTimePlusSlack() {
        assertThat(ProgressPolicy.effectiveDelta(30, NOW.minusSeconds(1), NOW)).isEqualTo(3);
        assertThat(ProgressPolicy.effectiveDelta(30, NOW.minusSeconds(20), NOW)).isEqualTo(22);
        assertThat(ProgressPolicy.effectiveDelta(30, NOW.minusSeconds(3600), NOW)).isEqualTo(30);
    }

    @Test
    void negativeOrFutureValuesNeverSubtract() {
        assertThat(ProgressPolicy.effectiveDelta(-5, null, NOW)).isZero();
        assertThat(ProgressPolicy.effectiveDelta(10, NOW.plusSeconds(60), NOW)).isEqualTo(2);
    }

    @Test
    void thresholdIsNinetyPercentRoundedUp() {
        assertThat(ProgressPolicy.reachesThreshold(89, 100)).isFalse();
        assertThat(ProgressPolicy.reachesThreshold(90, 100)).isTrue();
        assertThat(ProgressPolicy.reachesThreshold(9, 10)).isTrue();
        assertThat(ProgressPolicy.reachesThreshold(8, 10)).isFalse();
        assertThat(ProgressPolicy.reachesThreshold(5, 0)).isFalse();
    }

    @Test
    void positionIsClampedToDuration() {
        assertThat(ProgressPolicy.clampPosition(500, 100)).isEqualTo(100);
        assertThat(ProgressPolicy.clampPosition(-3, 100)).isZero();
        assertThat(ProgressPolicy.clampPosition(500, null)).isEqualTo(500);
    }

    @Test
    void percentHandlesEmptyCourses() {
        assertThat(ProgressPolicy.percent(0, 0)).isZero();
        assertThat(ProgressPolicy.percent(1, 3)).isEqualTo(33);
        assertThat(ProgressPolicy.percent(3, 3)).isEqualTo(100);
    }
}
