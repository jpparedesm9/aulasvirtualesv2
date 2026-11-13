package cloud.aulasvirtuales.lms.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface Courses {
    Optional<CourseView> find(UUID courseId);
    /** 404 si no existe en la institución actual. */
    CourseView require(UUID courseId);
    /**
     * El curso por su referencia en un archivo: {@code id_number} exacto y, si ninguno lo tiene, nombre corto sin distinguir
     * mayúsculas (único por institución). Vacío si la referencia está en blanco o no hay curso. No comprueba permisos.
     */
    Optional<CourseView> findByRef(String ref);
    /** ¿Está el curso oculto para el usuario (curso o categoría ocultos y sin {@code course:viewhidden})? */
    boolean isHiddenFor(UUID courseId, UUID userId);
    /** De estos cursos, los ocultos para el usuario (misma regla que {@link #isHiddenFor}), con un número fijo de consultas. */
    Set<UUID> hiddenForAmong(Collection<UUID> courseIds, UUID userId);
    /** ¿Está el curso oculto estructuralmente (no visible o bajo una categoría oculta)? No mira permisos; {@code false} si no existe. */
    boolean isHidden(UUID courseId);
    List<CourseView> findAll(Collection<UUID> courseIds);
    /** Ids de los cursos del periodo académico (ninguno si no existe), por nombre. No comprueba permisos. */
    List<UUID> idsOfPeriod(UUID periodId);
    /** Cursos que ve un visitante: visibles y sin categoría ancestro oculta, por nombre. No comprueba permisos (institución del contexto). */
    List<CourseView> visibleCourses();
    /** ¿Es el curso de solo lectura (su periodo está cerrado)? {@code false} si no existe o no tiene periodo. */
    boolean isReadOnly(UUID courseId);
    /** Los cursos de solo lectura entre {@code courseIds} (los que no existen no aparecen). */
    Set<UUID> readOnlyAmong(Collection<UUID> courseIds);
    /** Cambia cómo trata el curso a sus paralelos (NONE, VISIBLE o SEPARATE); otro valor es VALIDATION. No comprueba permisos: quien llama lo hace. */
    void setGroupMode(UUID courseId, String groupMode);
}
