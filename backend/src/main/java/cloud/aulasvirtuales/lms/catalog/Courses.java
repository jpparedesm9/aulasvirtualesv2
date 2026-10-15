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
    List<CourseView> findAll(Collection<UUID> courseIds);
    /** Cursos que ve un visitante: visibles y sin categoría ancestro oculta, por nombre. No comprueba permisos (institución del contexto). */
    List<CourseView> visibleCourses();
}
