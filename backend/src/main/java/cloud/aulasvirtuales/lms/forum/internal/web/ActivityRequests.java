package cloud.aulasvirtuales.lms.forum.internal.web;

import cloud.aulasvirtuales.lms.material.ItemBlock;
import java.time.Instant;
import java.util.UUID;

/** Cuerpos de las peticiones de actividades del foro. La validación (título, consigna, política, fechas) vive en el servicio: 422. */
public final class ActivityRequests {

    private ActivityRequests() { }

    /**
     * Actividad nueva en la sección {@code sectionId} del curso. {@code policy}: OPEN, SINGLE_DEBATE, ONE_PER_STUDENT o
     * RESPOND_FIRST; {@code prompt}: consigna Markdown (1..10 000); fechas opcionales con {@code closeAt >= dueAt}. {@code block}:
     * apartado de la unidad, opcional (nulo ⇒ ACTIVITIES).
     */
    public record Create(UUID sectionId, String title, String prompt, String policy, Boolean acceptAnswers, Instant dueAt,
                         Instant closeAt, ItemBlock block) { }

    /**
     * Edición: {@code title}, {@code prompt}, {@code acceptAnswers} y {@code policy} nulos no cambian; las fechas se reemplazan
     * siempre (nula = sin fecha). La política solo cambia si el espacio no tiene mensajes (409 {@code FORUM_POLICY}).
     */
    public record Update(String title, String prompt, Boolean acceptAnswers, Instant dueAt, Instant closeAt, String policy) { }
}
