package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/**
 * Se publica (en la misma transacción) justo ANTES de borrar la fila de un ítem, cuando sus dependientes por cascada aún existen:
 * quien guarda referencias propias a recursos externos (p. ej. los {@code asset} de las entregas de una tarea) las lee y las libera
 * aquí; después de {@link ItemDeleted} la cascada ya se las habría llevado.
 */
public record ItemDeleting(UUID courseId, UUID itemId, ItemKind kind) { }
