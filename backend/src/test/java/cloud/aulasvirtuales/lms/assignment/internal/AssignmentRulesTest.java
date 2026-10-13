package cloud.aulasvirtuales.lms.assignment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.assignment.internal.AssignmentRules.Window;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Reglas puras de la tarea: ventana de entrega, tardanza, orden de fechas y conteo de palabras. */
class AssignmentRulesTest {

    @Test
    void windowBoundaries() {
        Instant open = Instant.parse("2026-10-01T00:00:00Z"), due = Instant.parse("2026-10-10T00:00:00Z"), cut = Instant.parse("2026-10-12T00:00:00Z");
        assertThat(AssignmentRules.window(open.minusMillis(1), open, due, cut)).isEqualTo(Window.NOT_OPEN);
        assertThat(AssignmentRules.window(open, open, due, cut)).isEqualTo(Window.OPEN);
        assertThat(AssignmentRules.window(due, open, due, cut)).isEqualTo(Window.OPEN);          // el instante exacto no es tardío
        assertThat(AssignmentRules.window(due.plusMillis(1), open, due, cut)).isEqualTo(Window.LATE);
        assertThat(AssignmentRules.window(cut, open, due, cut)).isEqualTo(Window.LATE);          // el límite exacto aún se acepta
        assertThat(AssignmentRules.window(cut.plusMillis(1), open, due, cut)).isEqualTo(Window.CLOSED);
    }

    @Test
    void nullDatesMeanNoBound() {
        Instant now = Instant.now();
        assertThat(AssignmentRules.window(now, null, null, null)).isEqualTo(Window.OPEN);
        assertThat(AssignmentRules.window(now, null, now.minusSeconds(5), null)).isEqualTo(Window.LATE); // sin límite: se acepta siempre
    }

    @Test
    void lateIsStrictlyAfterDue() {
        Instant due = Instant.parse("2026-10-10T00:00:00Z");
        assertThat(AssignmentRules.isLate(due, due)).isFalse();
        assertThat(AssignmentRules.isLate(due.plusMillis(1), due)).isTrue();
        assertThat(AssignmentRules.isLate(due, null)).isFalse();
    }

    @Test
    void wordCount() {
        assertThat(AssignmentRules.wordCount(null)).isZero();
        assertThat(AssignmentRules.wordCount("   ")).isZero();
        assertThat(AssignmentRules.wordCount("  hola   mundo\nuno\t")).isEqualTo(3);
    }

    @Test
    void datesMustBeOrdered() {
        Instant a = Instant.parse("2026-10-01T00:00:00Z"), b = a.plusSeconds(60);
        assertThatCode(() -> AssignmentRules.requireDates(a, b, b)).doesNotThrowAnyException();
        assertThatThrownBy(() -> AssignmentRules.requireDates(b, a, null)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> AssignmentRules.requireDates(null, b, a)).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> AssignmentRules.requireDates(b, null, a)).isInstanceOf(DomainException.class);
    }
}
