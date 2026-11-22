package cloud.aulasvirtuales.lms.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Interface: Courses
 *
 * API pública del catálogo sobre los cursos, para el resto de módulos. Implementa {@code CatalogService}. Todo se acota a la
 * institución del contexto y, salvo indicación contraria, no comprueba permisos: quien llama ya los validó.
 *
 * About:
 *
 *    - *Oculto estructuralmente*: el curso no es visible o está bajo una categoría oculta (o con un ancestro oculto).
 *    - *Oculto para un usuario*: lo anterior y además el usuario no tiene {@code course:viewhidden} sobre el curso.
 *    - *Solo lectura*: el curso tiene un periodo académico cerrado; ninguna escritura del curso se acepta hasta reabrirlo.
 */
public interface Courses {
    /**
     * Function: find
     *
     * El curso con ese id, o vacío si no existe en la institución actual.
     */
    Optional<CourseView> find(UUID courseId);
    /**
     * Function: require
     *
     * Como {@link #find} pero falla.
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} (404) si no existe en la institución actual.
     */
    CourseView require(UUID courseId);
    /**
     * Function: findByRef
     *
     * El curso por su referencia en un archivo: {@code id_number} exacto y, si ninguno lo tiene, nombre corto sin distinguir mayúsculas
     * (único por institución). Vacío si la referencia está en blanco o no hay curso. No comprueba permisos.
     */
    Optional<CourseView> findByRef(String ref);
    /**
     * Function: isHiddenFor
     *
     * Indica si el curso está oculto para el usuario (curso o categoría ocultos y sin {@code course:viewhidden}).
     *
     * Throws:
     *
     *    DomainException con {@code NOT_FOUND} si el curso no existe.
     */
    boolean isHiddenFor(UUID courseId, UUID userId);
    /**
     * Function: hiddenForAmong
     *
     * De estos cursos, los ocultos para el usuario (misma regla que {@link #isHiddenFor}), con un número fijo de consultas.
     */
    Set<UUID> hiddenForAmong(Collection<UUID> courseIds, UUID userId);
    /**
     * Function: isHidden
     *
     * Indica si el curso está oculto estructuralmente (no visible o bajo una categoría oculta). No mira permisos; {@code false} si no existe.
     */
    boolean isHidden(UUID courseId);
    /**
     * Function: findAll
     *
     * Los cursos con esos ids que existen en la institución actual (los demás no aparecen).
     */
    List<CourseView> findAll(Collection<UUID> courseIds);
    /**
     * Function: idsOfPeriod
     *
     * Ids de los cursos del periodo académico (ninguno si no existe), por nombre. No comprueba permisos.
     */
    List<UUID> idsOfPeriod(UUID periodId);
    /**
     * Function: visibleCourses
     *
     * Cursos que ve un visitante: visibles y sin categoría ancestro oculta, por nombre. No comprueba permisos (institución del contexto).
     */
    List<CourseView> visibleCourses();
    /**
     * Function: isReadOnly
     *
     * Indica si el curso es de solo lectura (su periodo está cerrado). {@code false} si no existe o no tiene periodo.
     */
    boolean isReadOnly(UUID courseId);
    /**
     * Function: readOnlyAmong
     *
     * Los cursos de solo lectura entre {@code courseIds} (los que no existen no aparecen). Si la institución no tiene ningún periodo
     * cerrado responde vacío tras una sola consulta, sin cargar los cursos.
     */
    Set<UUID> readOnlyAmong(Collection<UUID> courseIds);
    /**
     * Function: setGroupMode
     *
     * Cambia cómo trata el curso a sus paralelos. No comprueba permisos ni el solo-lectura: quien llama lo hace
     * ({@code CourseGroupService.setMode}).
     *
     * Parameters:
     *
     *    courseId  - Curso a cambiar.
     *    groupMode - NONE, VISIBLE o SEPARATE.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} si el valor es otro.
     */
    void setGroupMode(UUID courseId, String groupMode);
}
