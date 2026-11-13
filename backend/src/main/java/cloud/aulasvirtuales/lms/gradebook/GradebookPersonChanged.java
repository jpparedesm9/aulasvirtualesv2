package cloud.aulasvirtuales.lms.gradebook;

import java.time.Instant;
import java.util.UUID;

/**
 * Cambió la nota de UNA persona en el libro del curso: una celda manual o cualitativa escrita, corregida o vaciada, o una exoneración
 * puesta, cambiada o quitada (spec frente E §10, ADR-0113). Se publica en la transacción del cambio y nunca para una escritura que no
 * cambia nada; las acciones sobre todo el curso (publicar, cerrar, cambiar la estructura) no lo emiten.
 */
public record GradebookPersonChanged(UUID courseId, UUID userId, Instant at) { }
