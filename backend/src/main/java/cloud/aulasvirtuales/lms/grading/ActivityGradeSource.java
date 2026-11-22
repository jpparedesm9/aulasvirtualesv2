package cloud.aulasvirtuales.lms.grading;

import cloud.aulasvirtuales.lms.material.ItemKind;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: ActivityGradeSource
 *
 * Puerto que implementa cada actividad calificable de un tipo de ítem: sus columnas y las celdas de cada persona, en lote y sin
 * copiarlas, y sus cierres para el barrido de certificados.
 *
 * No exige usuario autenticado (lo llama otro módulo o un job) pero sí el {@code TenantContext}; quien llama decide a quién puede
 * mostrar. Nadie lo usa directamente: se lee por {@link ActivityGrades}.
 */
public interface ActivityGradeSource {

    /**
     * Enum: State
     *
     * Estado de la celda de una persona en una actividad.
     */
    enum State { PENDING, SUBMITTED, GRADED, MISSED }

    /**
     * Class: ActivityColumn
     *
     * Una actividad del curso.
     *
     * Parameters:
     *
     *    live            - El ítem y su sección son visibles para los estudiantes ahora (publicados, o programados con {@code publish_at} ya
     *                      llegado).
     *    marksVisible    - Los estudiantes ya pueden ver las notas (siempre {@code true} en tareas).
     *    openUntil       - No nulo solo si la actividad sigue abierta para alguien después de {@code now} (siempre {@code null} en tareas).
     *    sectionPosition - Orden de la sección del ítem en el curso; con {@code position} (orden del ítem en la sección) ordena las columnas.
     */
    record ActivityColumn(UUID itemId, ItemKind kind, String title, BigDecimal maxPoints, Instant dueAt, Instant cutoffAt, boolean live,
                          boolean marksVisible, Instant openUntil, int sectionPosition, int position) { }

    /**
     * Class: ActivityCell
     *
     * Celda de una persona en una actividad. {@code points}, {@code feedback} y {@code gradedAt} solo existen en {@link State#GRADED}.
     */
    record ActivityCell(State state, BigDecimal points, String feedback, Instant gradedAt) { }

    /**
     * Class: Closed
     *
     * Un cierre para el barrido de certificados.
     *
     * Parameters:
     *
     *    userId   - No nulo: cierre por excepción de esa persona.
     *    everyone - Revisar a todas las personas matriculadas, y no solo a las que quedaron en {@code PENDING}/{@code MISSED}.
     */
    record Closed(UUID courseId, UUID itemId, UUID userId, boolean everyone, Instant at) { }

    /**
     * Function: kind
     *
     * El tipo de ítem cuyas actividades da esta fuente.
     */
    ItemKind kind();

    /**
     * Function: columns
     *
     * Las actividades del curso (vivas o no) en su orden, con {@code live} decidido a la hora {@code now}.
     */
    List<ActivityColumn> columns(UUID courseId, Instant now);

    /**
     * Function: columns
     *
     * Las actividades de varios cursos a la hora {@code now}, en una consulta.
     *
     * Returns:
     *
     *    {@code courseId -> columnas}; solo los cursos con alguna.
     */
    Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now);

    /**
     * Function: cells
     *
     * Celda de cada persona en cada actividad del curso, en una sola consulta.
     *
     * Returns:
     *
     *    {@code userId -> itemId -> celda}. Todo usuario pedido aparece en el mapa.
     */
    Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now);

    /**
     * Function: cellsOf
     *
     * Celdas de UNA persona en las actividades de varios cursos, en una consulta.
     *
     * Returns:
     *
     *    {@code courseId -> itemId -> celda}.
     */
    Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now);

    /**
     * Function: closedBetween
     *
     * Cierres de la institución del contexto que caen en {@code (after, upTo]}, de actividades vivas o no: quien llama filtra.
     */
    List<Closed> closedBetween(Instant after, Instant upTo);
}
