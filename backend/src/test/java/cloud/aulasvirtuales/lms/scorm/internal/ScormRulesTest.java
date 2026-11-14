package cloud.aulasvirtuales.lms.scorm.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.scorm.internal.ScormRules.Window;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Reglas puras de la actividad: la ventana de apertura y si queda otro intento. */
class ScormRulesTest {

    private static final Instant OPEN = Instant.parse("2026-12-01T13:00:00Z");
    private static final Instant CLOSE = Instant.parse("2026-12-02T13:00:00Z");

    @Test
    void withoutDatesItIsAlwaysOpen() {
        assertThat(ScormRules.window(null, null, Instant.parse("2000-01-01T00:00:00Z"))).isEqualTo(Window.OPEN);
        assertThat(ScormRules.window(null, null, Instant.parse("2100-01-01T00:00:00Z"))).isEqualTo(Window.OPEN);
    }

    @Test
    void theWindowFollowsOpenAndClose() {
        assertThat(ScormRules.window(OPEN, CLOSE, OPEN.minusSeconds(1))).isEqualTo(Window.NOT_OPEN);
        assertThat(ScormRules.window(OPEN, CLOSE, OPEN)).isEqualTo(Window.OPEN);
        assertThat(ScormRules.window(OPEN, CLOSE, CLOSE.minusSeconds(1))).isEqualTo(Window.OPEN);
        assertThat(ScormRules.window(OPEN, CLOSE, CLOSE)).isEqualTo(Window.CLOSED);
        assertThat(ScormRules.window(OPEN, CLOSE, CLOSE.plusSeconds(1))).isEqualTo(Window.CLOSED);
    }

    @Test
    void onlyOneOfTheDates() {
        assertThat(ScormRules.window(OPEN, null, OPEN.minusSeconds(1))).isEqualTo(Window.NOT_OPEN);
        assertThat(ScormRules.window(OPEN, null, CLOSE.plusSeconds(86_400))).isEqualTo(Window.OPEN);
        assertThat(ScormRules.window(null, CLOSE, OPEN.minusSeconds(86_400))).isEqualTo(Window.OPEN);
        assertThat(ScormRules.window(null, CLOSE, CLOSE)).isEqualTo(Window.CLOSED);
    }

    @Test
    void nullMaxAttemptsIsUnlimited() {
        assertThat(ScormRules.canStartAnother(null, 0)).isTrue();
        assertThat(ScormRules.canStartAnother(null, 1_000)).isTrue();
    }

    @Test
    void oneOfOneUsedLeavesNone() {
        assertThat(ScormRules.canStartAnother(1, 0)).isTrue();
        assertThat(ScormRules.canStartAnother(1, 1)).isFalse();
        assertThat(ScormRules.canStartAnother(3, 2)).isTrue();
        assertThat(ScormRules.canStartAnother(3, 3)).isFalse();
        assertThat(ScormRules.canStartAnother(3, 4)).isFalse();
    }
}
