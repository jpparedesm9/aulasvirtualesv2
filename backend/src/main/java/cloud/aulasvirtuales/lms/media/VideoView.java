package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/** Vista de un vídeo para otros módulos. {@code embedUrl} es nulo para Bunny: su URL se firma por reproducción (fase 2). */
public record VideoView(UUID id, MediaProvider provider, String externalId, String title, VideoStatus status, Integer durationSeconds,
                        Long sizeBytes, String thumbnailUrl, String embedUrl) { }
