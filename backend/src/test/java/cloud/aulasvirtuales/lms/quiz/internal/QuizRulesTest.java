package cloud.aulasvirtuales.lms.quiz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Settings;
import cloud.aulasvirtuales.lms.quiz.internal.QuizRules.Window;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Reglas puras del cuestionario: ventana, cierre, intentos y hora límite efectivos con y sin excepción. */
class QuizRulesTest {

    private static final Instant T0 = Instant.parse("2026-11-20T10:00:00Z");

    private static Instant at(int minutes) { return T0.plus(Duration.ofMinutes(minutes)); }

    private static Settings settings(Instant open, Instant close, Integer limit, Integer attempts) {
        return new Settings(open, close, limit, attempts);
    }

    private static QuizRules.Override override(Instant open, Instant close, Integer limit, Integer attempts) {
        return new QuizRules.Override(open, close, limit, attempts);
    }

    @Test
    void windowWithoutDatesIsAlwaysOpen() {
        Settings s = settings(null, null, null, 1);
        assertThat(QuizRules.window(s, null, at(-100_000))).isEqualTo(Window.OPEN);
        assertThat(QuizRules.window(s, null, at(100_000))).isEqualTo(Window.OPEN);
    }

    @Test
    void windowWithDates() {
        Settings s = settings(at(0), at(60), null, 1);
        assertThat(QuizRules.window(s, null, at(-1))).isEqualTo(Window.NOT_OPEN);
        assertThat(QuizRules.window(s, null, at(0))).isEqualTo(Window.OPEN);
        assertThat(QuizRules.window(s, null, at(59))).isEqualTo(Window.OPEN);
        assertThat(QuizRules.window(s, null, at(60))).isEqualTo(Window.CLOSED);    // el cierre es duro
        assertThat(QuizRules.window(settings(at(0), null, null, 1), null, at(10_000))).isEqualTo(Window.OPEN);
        assertThat(QuizRules.window(settings(null, at(60), null, 1), null, at(-10_000))).isEqualTo(Window.OPEN);
    }

    @Test
    void anOverrideInheritsItsEmptyFields() {
        Settings s = settings(at(0), at(60), 30, 1);
        QuizRules.Override onlyClose = override(null, at(120), null, null);
        assertThat(QuizRules.effectiveClose(s, onlyClose)).isEqualTo(at(120));
        assertThat(QuizRules.effectiveOpen(s, onlyClose)).isEqualTo(at(0));
        assertThat(QuizRules.effectiveTimeLimit(s, onlyClose)).isEqualTo(30);
        assertThat(QuizRules.effectiveAttempts(s, onlyClose)).isEqualTo(1);
        assertThat(QuizRules.window(s, onlyClose, at(90))).isEqualTo(Window.OPEN);
        assertThat(QuizRules.window(s, null, at(90))).isEqualTo(Window.CLOSED);

        QuizRules.Override more = override(at(-60), null, 45, 3);
        assertThat(QuizRules.effectiveClose(s, more)).isEqualTo(at(60));
        assertThat(QuizRules.effectiveTimeLimit(s, more)).isEqualTo(45);
        assertThat(QuizRules.effectiveAttempts(s, more)).isEqualTo(3);
        assertThat(QuizRules.window(s, more, at(-30))).isEqualTo(Window.OPEN);
    }

    @Test
    void unlimitedAttemptsAreNull() {
        assertThat(QuizRules.effectiveAttempts(settings(null, null, null, null), null)).isNull();
        assertThat(QuizRules.effectiveAttempts(settings(null, null, null, null), override(null, null, null, 2))).isEqualTo(2);
    }

    @Test
    void deadlineIsTheEarlierOfStartPlusLimitAndClose() {
        Settings s = settings(null, at(60), 30, 1);
        assertThat(QuizRules.deadline(at(0), s, null)).isEqualTo(at(30));
        assertThat(QuizRules.deadline(at(45), s, null)).isEqualTo(at(60));       // el cierre corta el tiempo
        assertThat(QuizRules.deadline(at(45), s, override(null, at(200), null, null))).isEqualTo(at(75));
        assertThat(QuizRules.deadline(at(45), s, override(null, null, 5, null))).isEqualTo(at(50));
    }

    @Test
    void deadlineWithOnlyOneOfThem() {
        assertThat(QuizRules.deadline(at(0), settings(null, null, 20, 1), null)).isEqualTo(at(20));
        assertThat(QuizRules.deadline(at(0), settings(null, at(60), null, 1), null)).isEqualTo(at(60));
    }

    @Test
    void noLimitAndNoCloseMeansNoDeadline() {
        assertThat(QuizRules.deadline(at(0), settings(at(-5), null, null, 1), null)).isNull();
        assertThat(QuizRules.deadline(at(0), settings(null, null, null, null), override(at(-5), null, null, 3))).isNull();
    }

    @Test
    void accessPasswordComparesTheStrippedTextExactly() {
        assertThat(QuizRules.passwordMatches(null, null)).isTrue();                // sin contraseña
        assertThat(QuizRules.passwordMatches(null, "x")).isTrue();
        assertThat(QuizRules.passwordMatches("clave", "clave")).isTrue();
        assertThat(QuizRules.passwordMatches("clave", "  clave\t")).isTrue();       // los extremos no cuentan
        assertThat(QuizRules.passwordMatches("clave", null)).isFalse();
        assertThat(QuizRules.passwordMatches("clave", "Clave")).isFalse();
        assertThat(QuizRules.passwordMatches("clave", "clav")).isFalse();
        assertThat(QuizRules.passwordMatches("clave", "clavee")).isFalse();
        assertThat(QuizRules.passwordMatches("contraseña", "contraseña")).isTrue();
    }
}
