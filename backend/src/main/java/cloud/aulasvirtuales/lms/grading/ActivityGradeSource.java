package cloud.aulasvirtuales.lms.grading;

import cloud.aulasvirtuales.lms.material.ItemKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Puerto que implementa cada actividad calificable de un tipo de ítem: sus columnas y las celdas de cada persona, en lote y sin
 * copiarlas, y sus cierres para el barrido de certificados. No exige usuario autenticado (lo llama otro módulo o un job) pero sí el
 * {@code TenantContext}; quien llama decide a quién puede mostrar. Nadie lo usa directamente: se lee por {@link ActivityGrades}.
 */
public interface ActivityGradeSource {

    /** Estado de la celda de una persona en una actividad. */
    enum State { PENDING, SUBMITTED, GRADED, MISSED }

    /**
     * Una actividad del curso. {@code live}: el ítem y su sección son visibles para los estudiantes ahora (publicados, o programados con
     * {@code publish_at} ya llegado). {@code marksVisible}: los estudiantes ya pueden ver las notas (siempre {@code true} en tareas).
     * {@code openUntil}: no nulo solo si la actividad sigue abierta para alguien después de {@code now} (siempre {@code null} en tareas).
     * {@code sectionPosition} y {@code position}: el orden del ítem en el curso.
     */
    record ActivityColumn(UUID itemId, ItemKind kind, String title, BigDecimal maxPoints, Instant dueAt, Instant cutoffAt, boolean live,
                          boolean marksVisible, Instant openUntil, int sectionPosition, int position) { }

    /** {@code points}, {@code feedback} y {@code gradedAt} solo existen en {@link State#GRADED}. */
    record ActivityCell(State state, BigDecimal points, String feedback, Instant gradedAt) { }

    /**
     * Un cierre para el barrido de certificados. {@code userId} no nulo: cierre por excepción de esa persona. {@code everyone}: revisar a
     * todas las personas matriculadas, y no solo a las que quedaron en {@code PENDING}/{@code MISSED}.
     */
    record Closed(UUID courseId, UUID itemId, UUID userId, boolean everyone, Instant at) { }

    /** El tipo de ítem cuyas actividades da esta fuente. */
    ItemKind kind();

    /** Las actividades del curso (vivas o no) en su orden, con {@code live} decidido a la hora {@code now}. */
    List<ActivityColumn> columns(UUID courseId, Instant now);

    /** Las actividades de varios cursos a la hora {@code now}, en una consulta: {@code courseId → columnas} (solo los cursos con alguna). */
    Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now);

    /**
     * Celda de cada persona en cada actividad del curso, en una sola consulta: {@code userId → itemId → celda}. Todo usuario pedido
     * aparece en el mapa.
     */
    Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now);

    /** Celdas de UNA persona en las actividades de varios cursos, en una consulta: {@code courseId → itemId → celda}. */
    Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now);

    /** Cierres de la institución del contexto que caen en {@code (after, upTo]}, de actividades vivas o no: quien llama filtra. */
    List<Closed> closedBetween(Instant after, Instant upTo);
}
