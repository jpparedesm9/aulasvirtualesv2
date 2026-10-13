package cloud.aulasvirtuales.lms.assignment.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;

/**
 * Reglas puras de la tarea: ventana de entrega, tardanza, orden de fechas y conteo de palabras. Una fecha nula significa «sin
 * límite».
 */
final class AssignmentRules {

    /** Estado de la ventana de entrega en un instante. {@code LATE} y {@code OPEN} aceptan entregas; {@code CLOSED} no. */
    enum Window { NOT_OPEN, OPEN, LATE, CLOSED }

    private AssignmentRules() { }

    static Window window(Instant now, Instant openAt, Instant dueAt, Instant cutoffAt) {
        if (openAt != null && now.isBefore(openAt)) return Window.NOT_OPEN;
        if (cutoffAt != null && now.isAfter(cutoffAt)) return Window.CLOSED;
        if (dueAt != null && now.isAfter(dueAt)) return Window.LATE;
        return Window.OPEN;
    }

    /** ¿Una entrega hecha en {@code submittedAt} es tardía? Solo si es estrictamente posterior a {@code dueAt}. */
    static boolean isLate(Instant submittedAt, Instant dueAt) {
        return dueAt != null && submittedAt != null && submittedAt.isAfter(dueAt);
    }

    /** apertura ≤ entrega ≤ límite, con las fechas ausentes sin restricción; si no, 422. */
    static void requireDates(Instant openAt, Instant dueAt, Instant cutoffAt) {
        if (after(openAt, dueAt) || after(dueAt, cutoffAt) || after(openAt, cutoffAt)) throw new DomainException(ErrorCode.VALIDATION);
    }

    private static boolean after(Instant first, Instant second) {
        return first != null && second != null && first.isAfter(second);
    }

    /** Palabras separadas por espacios en blanco; nulo o en blanco ⇒ 0. */
    static int wordCount(String text) {
        if (text == null) return 0;
        String stripped = text.strip();
        return stripped.isEmpty() ? 0 : stripped.split("\\s+").length;
    }
}
