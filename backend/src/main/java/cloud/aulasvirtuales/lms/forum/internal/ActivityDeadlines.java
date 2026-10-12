package cloud.aulasvirtuales.lms.forum.internal;

import java.time.Instant;

/**
 * Plazos de una actividad del foro (spec §6). Funciones puras. La fecha de cierre ({@code close_at}) no vive aquí: la aplica en un
 * único sitio la regla de solo lectura de {@link SpaceStore.Row#view}; {@code due_at} nunca bloquea, solo marca «tarde».
 */
final class ActivityDeadlines {

    private ActivityDeadlines() { }

    /** ¿Un mensaje creado en {@code createdAt} es tardío? Solo si hay {@code dueAt} y es estrictamente posterior (el límite exacto no lo es). */
    static boolean isLate(Instant createdAt, Instant dueAt) {
        return dueAt != null && createdAt != null && createdAt.isAfter(dueAt);
    }
}
