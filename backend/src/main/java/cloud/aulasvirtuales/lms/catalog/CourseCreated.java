package cloud.aulasvirtuales.lms.catalog;

import java.util.UUID;

/** Se publica (en la misma transacción) al crear un curso; la matrícula crea el método manual por defecto. */
public record CourseCreated(UUID courseId) { }
