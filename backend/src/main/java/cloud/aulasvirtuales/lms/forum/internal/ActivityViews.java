package cloud.aulasvirtuales.lms.forum.internal;

import cloud.aulasvirtuales.lms.material.ActivityItemView;
import cloud.aulasvirtuales.lms.material.PublicationStatus;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Vista de salida de una actividad del foro y su estado según el reloj del foro ({@link ForumClock}). */
@Component
public class ActivityViews {

    /**
     * {@code UPCOMING}: el ítem aún no es visible para los estudiantes (solo llega a editores: a los demás la actividad les da 404);
     * {@code OPEN}: visible y dentro de plazo; {@code OVERDUE}: pasó {@code dueAt} y aún no {@code closeAt}; {@code CLOSED}: pasó
     * {@code closeAt}, o el espacio es de solo lectura por otra causa (el curso terminó y no se reabrió): el estado coincide
     * siempre con {@code space.writable}.
     */
    public enum State { UPCOMING, OPEN, OVERDUE, CLOSED }

    /**
     * La actividad tal como la ve quien pregunta. {@code myTopics}/{@code myReplies}: sus temas (no semilla) y respuestas vivos
     * en el espacio; {@code space}: estado del espacio y sus permisos.
     */
    public record ActivityView(UUID spaceId, UUID itemId, UUID courseId, String title, String prompt, String policy,
                               boolean acceptAnswers, Instant dueAt, Instant closeAt, State state, int myTopics, int myReplies,
                               SpaceInfo space) { }

    private final ForumClock clock;

    ActivityViews(ForumClock clock) { this.clock = clock; }

    ActivityView of(ForumAccess.Ctx ctx, ActivityStore.Row row, ActivityItemView item, ActivityStore.Participation mine) {
        return new ActivityView(row.spaceId(), row.itemId(), row.courseId(), item.title(), row.prompt(), row.policy().name(),
                row.acceptAnswers(), row.dueAt(), row.closeAt(), state(item, row, ctx.space().writable(), clock.now()), mine.topics(),
                mine.replies(), SpaceInfo.of(ctx));
    }

    /**
     * Estado al instante {@code now}; {@code writable} es el del espacio ({@link SpaceView#writable}, evaluado al mismo instante):
     * sin escritura es {@code CLOSED}. «Visible para los estudiantes» se evalúa con la publicación del ítem (publicado, o
     * programado con {@code publishAt} ya alcanzado); la sección no se considera aquí (para un estudiante la regla completa ya la
     * aplicó {@link ForumAccess}: si no la cumple, no llega a esta vista).
     */
    static State state(ActivityItemView item, ActivityStore.Row row, boolean writable, Instant now) {
        if (!liveForStudents(item, now)) return State.UPCOMING;
        if (!writable || (row.closeAt() != null && !now.isBefore(row.closeAt()))) return State.CLOSED;
        if (row.dueAt() != null && now.isAfter(row.dueAt())) return State.OVERDUE;
        return State.OPEN;
    }

    private static boolean liveForStudents(ActivityItemView item, Instant now) {
        return item.status() == PublicationStatus.PUBLISHED
                || (item.status() == PublicationStatus.SCHEDULED && item.publishAt() != null && !now.isBefore(item.publishAt()));
    }
}
