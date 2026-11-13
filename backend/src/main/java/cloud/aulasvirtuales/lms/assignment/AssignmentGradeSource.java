package cloud.aulasvirtuales.lms.assignment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Notas de las tareas de un curso, en lote y sin copiarlas, para el calificador. No exige usuario autenticado (la llama otro
 * módulo) pero sí el {@code TenantContext}; quien llama decide a quién puede mostrar.
 */
public interface AssignmentGradeSource {

    /** Estado de la celda de una persona en una tarea. */
    enum State { PENDING, SUBMITTED, GRADED, MISSED }

    /**
     * Una tarea del curso. {@code live}: el ítem y su sección son visibles para los estudiantes ahora (publicados, o programados
     * con {@code publish_at} ya llegado).
     */
    record ActivityColumn(UUID itemId, String title, BigDecimal maxPoints, Instant dueAt, Instant cutoffAt, boolean live) { }

    /** {@code points}, {@code feedback} y {@code gradedAt} solo existen en {@link State#GRADED}. */
    record ActivityCell(State state, BigDecimal points, String feedback, Instant gradedAt) { }

    /** Todas las tareas del curso (vivas o no) en su orden: posición de la sección y luego del ítem. */
    List<ActivityColumn> columns(UUID courseId);

    /**
     * Celda de cada persona en cada tarea del curso, en una sola consulta: {@code userId → itemId → celda}. Todo usuario pedido
     * aparece en el mapa. Cierre = {@code cutoff_at} y, si falta, {@code due_at}; sin ninguno de los dos nunca es {@code MISSED}.
     */
    Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now);
}
