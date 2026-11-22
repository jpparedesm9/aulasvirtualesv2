package cloud.aulasvirtuales.lms.media;

import java.util.List;
import java.util.UUID;

/**
 * Class: VideoView
 *
 * Vista de un vídeo para otros módulos. {@code embedUrl}: solo YouTube (Bunny se firma por reproducción). {@code assetId}: solo S3. {@code analysisStatus}: solo VIDEO_SERVICE ({@code none|queued|running|ready|failed}), {@code null} en los demás. {@code subtitleLanguages}/{@code storyboard}: solo VIDEO_SERVICE (códigos de idioma, sin URL), vacío/false en los demás. */
public record VideoView(UUID id, MediaProvider provider, String externalId, String title, VideoStatus status, Integer durationSeconds,
                        Long sizeBytes, String thumbnailUrl, String embedUrl, UUID assetId, String analysisStatus,
                        List<String> subtitleLanguages, boolean storyboard) { }
