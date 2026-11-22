package cloud.aulasvirtuales.lms.grading;

import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityCell;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.ActivityColumn;
import cloud.aulasvirtuales.lms.grading.ActivityGradeSource.Closed;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: ActivityGrades
 *
 * Las notas de todas las actividades calificables, unidas: lo que leen el calificador y los certificados. Mismos contratos que
 * {@link ActivityGradeSource}; las columnas salen ordenadas por {@code (sectionPosition, position)} y {@code cells}/{@code cellsOf}
 * hacen una consulta por fuente. Implementa {@code ActivityGradesFacade}.
 */
public interface ActivityGrades {

    /**
     * Function: columns
     *
     * Columnas de todas las fuentes para el curso, en el orden del curso.
     */
    List<ActivityColumn> columns(UUID courseId, Instant now);

    /**
     * Function: columns
     *
     * Columnas de varios cursos ({@code courseId -> columnas}), cada lista en el orden del curso.
     */
    Map<UUID, List<ActivityColumn>> columns(Collection<UUID> courseIds, Instant now);

    /**
     * Function: cells
     *
     * {@code userId -> itemId -> celda}; todo usuario pedido aparece en el mapa.
     */
    Map<UUID, Map<UUID, ActivityCell>> cells(UUID courseId, Collection<UUID> userIds, Instant now);

    /**
     * Function: cellsOf
     *
     * {@code courseId -> itemId -> celda} de una persona.
     */
    Map<UUID, Map<UUID, ActivityCell>> cellsOf(UUID userId, Collection<UUID> courseIds, Instant now);

    /**
     * Function: closedBetween
     *
     * Cierres de todas las fuentes en {@code (after, upTo]}.
     */
    List<Closed> closedBetween(Instant after, Instant upTo);
}
