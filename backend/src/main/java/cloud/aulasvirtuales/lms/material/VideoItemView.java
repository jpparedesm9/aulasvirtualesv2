package cloud.aulasvirtuales.lms.material;

import cloud.aulasvirtuales.lms.media.MediaProvider;
import cloud.aulasvirtuales.lms.media.VideoStatus;
import java.util.UUID;

/**
 * Ítem de vídeo tal como lo ve otro módulo. {@code durationSeconds} puede ser nulo (p. ej. S3). {@code visibleToCurrentUser}: el usuario
 * edita el material del curso, o el ítem y su sección están vivos (misma regla que el material del estudiante).
 */
public record VideoItemView(UUID itemId, UUID sectionId, String title, MediaProvider provider, VideoStatus status, Integer durationSeconds,
                            boolean visibleToCurrentUser) { }
