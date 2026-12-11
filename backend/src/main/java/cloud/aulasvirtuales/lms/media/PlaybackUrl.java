package cloud.aulasvirtuales.lms.media;

import java.time.Instant;

/**
 * Class: PlaybackUrl
 *
 * Player URL. The video service one is signed and expires at {@code expiresAt}; for YouTube {@code expiresAt} is null.
 * {@code protocol} says which player it is ({@code youtube}, {@code video-service}); {@code base} and {@code playerOrigin} only exist
 * with {@code video-service} (signed delivery prefix for HLS and thumbnails, and the postMessage origin).
 */
public record PlaybackUrl(String embedUrl, String protocol, String base, String playerOrigin, Instant expiresAt) {

    public static final String YOUTUBE = "youtube";
    public static final String VIDEO_SERVICE = "video-service";
}
