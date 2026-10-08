package cloud.aulasvirtuales.lms.catalog;

import java.util.UUID;

/** Se publica (en la misma transacción) justo antes de borrar un curso: los módulos limpian lo que vive fuera de la BD. */
public record CourseDeleted(UUID courseId) { }
