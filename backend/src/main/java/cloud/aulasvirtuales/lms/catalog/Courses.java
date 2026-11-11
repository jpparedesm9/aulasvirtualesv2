package cloud.aulasvirtuales.lms.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface Courses {
    Optional<CourseView> find(UUID courseId);
    /** 404 si no existe en la institución actual. */
    CourseView require(UUID courseId);
    /** ¿Está el curso oculto para el usuario (curso o categoría ocultos y sin {@code course:viewhidden})? */
    boolean isHiddenFor(UUID courseId, UUID userId);
    /** ¿Está el curso oculto estructuralmente (no visible o bajo una categoría oculta)? No mira permisos; {@code false} si no existe. */
    boolean isHidden(UUID courseId);
    List<CourseView> findAll(Collection<UUID> courseIds);
    /** Cursos que ve un visitante: visibles y sin categoría ancestro oculta, por nombre. No comprueba permisos (institución del contexto). */
    List<CourseView> visibleCourses();
    /** Cambia cómo trata el curso a sus paralelos (NONE, VISIBLE o SEPARATE); otro valor es VALIDATION. No comprueba permisos: quien llama lo hace. */
    void setGroupMode(UUID courseId, String groupMode);
}
