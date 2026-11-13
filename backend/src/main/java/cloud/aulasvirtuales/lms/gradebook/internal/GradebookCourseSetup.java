package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.catalog.CourseCreated;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Un curso nuevo nace con la plantilla de estructura de la institución, si hay una (spec frente E §7; Ruling 8 revisado). El catálogo
 * publica {@link CourseCreated} dentro de la transacción que crea el curso y esto corre en ella, como los demás oyentes del módulo
 * ({@link GradebookActivityCleanup}) y el de matrículas: si falla, el curso no se crea a medias. Los cursos que ya existían no se tocan.
 */
@Component
class GradebookCourseSetup {
    private final StructureService structure;

    GradebookCourseSetup(StructureService structure) { this.structure = structure; }

    @EventListener
    void onCourseCreated(CourseCreated event) {
        structure.seedNewCourse(event.courseId());
    }
}
