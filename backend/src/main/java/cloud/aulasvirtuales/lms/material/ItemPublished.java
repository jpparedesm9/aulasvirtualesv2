package cloud.aulasvirtuales.lms.material;

import java.util.UUID;

/** Un ítem pasó a publicado (a mano o por la tarea de programados). Lo consumirán notificaciones y progreso. */
public record ItemPublished(UUID courseId, UUID sectionId, UUID itemId) { }
