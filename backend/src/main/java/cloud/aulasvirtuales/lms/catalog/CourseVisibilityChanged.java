package cloud.aulasvirtuales.lms.catalog;

import java.util.UUID;

/** Se publica (en la misma transacción) cuando cambia el {@code visible} de un curso; la matrícula por membresía sincroniza tras el commit. */
public record CourseVisibilityChanged(UUID courseId, boolean visible) { }
