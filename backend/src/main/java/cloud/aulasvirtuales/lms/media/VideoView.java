package cloud.aulasvirtuales.lms.media;

import java.util.UUID;

/** Vista de un vídeo para otros módulos. {@code embedUrl}: solo YouTube (Bunny se firma por reproducción). {@code assetId}: solo S3. */
public record VideoView(UUID id, MediaProvider provider, String externalId, String title, VideoStatus status, Integer durationSeconds,
                        Long sizeBytes, String thumbnailUrl, String embedUrl, UUID assetId) { }
