package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/**
 * Un ítem pasó a publicado (a mano o por la tarea de programados). Lo consumirán notificaciones y progreso.
 * <p>
 * Los consumidores deben ser idempotentes y comprobar la visibilidad de la sección: el evento se re-emite en cada ciclo
 * PUBLISHED, DRAFT, PUBLISHED del ítem y puede emitirse mientras su sección aún no es visible (borrador o programada).
 */
public record ItemPublished(UUID courseId, UUID sectionId, UUID itemId) { }
