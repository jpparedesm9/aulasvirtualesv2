package cloud.aulasvirtuales.lms.media;

import java.time.Instant;

/** URL del reproductor. Para Bunny va firmada y caduca en {@code expiresAt}; para YouTube {@code expiresAt} es nulo. */
public record PlaybackUrl(String embedUrl, Instant expiresAt) { }
