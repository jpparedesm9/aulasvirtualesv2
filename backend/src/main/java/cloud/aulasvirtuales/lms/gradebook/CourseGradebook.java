package cloud.aulasvirtuales.lms.gradebook;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Nota oficial del curso para otros módulos (certificados): la que ve el estudiante en «Mis notas», calculada solo con lo publicado
 * (ítems manuales publicados y tareas visibles para los estudiantes) y con las fotos de los bloques cerrados mandando (spec frente E §5,
 * §6). No exige usuario autenticado pero sí el {@code TenantContext}; nunca escribe (sirve dentro de una transacción de solo lectura).
 */
public interface CourseGradebook {

    /**
     * @param ratio nota en 0..1 (puede pasar de 1 con puntos por encima del máximo), con toda la precisión; {@code null} = «sin nota»
     *     (nada cuenta todavía), nunca un 0
     * @param definitive no queda nada pendiente que pueda cambiarla
     * @param pending celdas pendientes que todavía pueden cambiarla
     * @param ungradedSubmissions entregas de tareas sin calificar que cuentan en la nota (fuera de bloques cerrados con foto)
     */
    record OfficialGrade(BigDecimal ratio, boolean definitive, int pending, int ungradedSubmissions) { }

    /** Nota oficial de cada persona pedida (todas aparecen en el mapa). 404 si el curso no existe en la institución actual. */
    Map<UUID, OfficialGrade> official(UUID courseId, Collection<UUID> userIds, Instant now);

    /**
     * ¿Tiene el libro del curso algún ítem que entre en la nota (una actividad calificable o un ítem manual con puntos; no los
     * cualitativos)? Publicado o no: el docente puede activar la aprobación antes de publicarlo. Sin ninguno, nadie tendría nota.
     */
    boolean hasGradedItems(UUID courseId, Instant now);

    /** Actividades calificables (ids de ítem del curso: tareas y cuestionarios) en las que la persona está exonerada en el libro. */
    Set<UUID> exemptActivityItems(UUID courseId, UUID userId);

    /**
     * {@link #exemptActivityItems(UUID, UUID)} de varias personas en una consulta: {@code userId → actividades}; quien no tiene ninguna
     * exoneración no aparece.
     */
    Map<UUID, Set<UUID>> exemptActivityItems(UUID courseId, Collection<UUID> userIds);

    /**
     * Actividades calificables (ids de ítem del curso) que el cierre del curso dejó «cerradas sin entrega» para cada persona: las celdas
     * {@code MISSED} de la foto de la raíz, solo mientras el curso (la raíz del libro) está cerrado (Ruling 43: el cierre del curso es
     * definitivo, la foto manda). La foto de un bloque sola no cuenta (Ruling 34) y con el curso reabierto el mapa está vacío. Quien no
     * tiene ninguna no aparece.
     */
    Map<UUID, Set<UUID>> missedAtCourseClose(UUID courseId, Collection<UUID> userIds);

    /**
     * Nota mínima del curso como porcentaje de su escala (la que rige: la de la institución o la del curso si la cambió), exacta:
     * {@code 7.00} sobre 10 ⇒ {@code 70}. No pasa de 100: una nota mínima propia por encima de la escala vigente no rige.
     */
    BigDecimal passingPercent(UUID courseId);
}
