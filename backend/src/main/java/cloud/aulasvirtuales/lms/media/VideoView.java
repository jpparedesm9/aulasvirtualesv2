package cloud.aulasvirtuales.lms.media;

import java.util.List;
import java.util.UUID;

/**
 * Class: VideoView
 *
 * View of a video for other modules. {@code embedUrl}: YouTube only (the video service is signed per playback). {@code assetId}: S3 only. {@code analysisStatus}: VIDEO_SERVICE only ({@code none|queued|running|ready|failed}), {@code null} for the rest. {@code subtitleLanguages}/{@code storyboard}: VIDEO_SERVICE only (language codes, no URL), empty/false for the rest. */
public record VideoView(UUID id, MediaProvider provider, String externalId, String title, VideoStatus status, Integer durationSeconds,
                        Long sizeBytes, String thumbnailUrl, String embedUrl, UUID assetId, String analysisStatus,
                        List<String> subtitleLanguages, boolean storyboard) { }
