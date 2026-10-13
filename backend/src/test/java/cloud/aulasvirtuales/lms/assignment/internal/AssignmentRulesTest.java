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
        assertThat(AssignmentRules.wordCount("hola\u00A0mundo\u2003uno")).isEqualTo(3);        // NBSP y EM SPACE separan
        assertThat(AssignmentRules.wordCount("\u00A0\u2003 \u2028\u3000")).isZero();          // solo separadores Unicode
        assertThat(AssignmentRules.wordCount("\u00A0hola\u00A0")).isEqualTo(1);
    }

    @Test
    void linkMustBeHttpsWithoutCredentials() {
        assertThat(AssignmentRules.requireLink("  https://example.com/a?b=1 ")).isEqualTo("https://example.com/a?b=1");
        for (String bad : new String[] {"http://example.com", "javascript:alert(1)", "https://user:pw@example.com", "https:///x", "ftp://x.com", "not a url", "",
                "https://example.com/" + "a".repeat(2050)}) {
            assertThatThrownBy(() -> AssignmentRules.requireLink(bad)).as(bad).isInstanceOf(DomainException.class)
                    .extracting(e -> ((DomainException) e).code()).isEqualTo(cloud.aulasvirtuales.lms.shared.error.ErrorCode.LINK_INVALID);
        }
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
