package cloud.aulasvirtuales.lms.material;

import java.time.Instant;
import java.util.UUID;

/**
 * Ítem de actividad (FORUM) tal como lo ve otro módulo. {@code visibleToCurrentUser}: el usuario edita el material del curso, o el
 * ítem y su sección están vivos (misma regla que el material del estudiante).
 */
public record ActivityItemView(UUID itemId, UUID sectionId, String title, PublicationStatus status, Instant publishAt,
                               boolean visibleToCurrentUser) { }
