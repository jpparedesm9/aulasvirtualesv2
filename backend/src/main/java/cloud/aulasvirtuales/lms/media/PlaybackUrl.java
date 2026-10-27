package cloud.aulasvirtuales.lms.media;

import java.time.Instant;

/**
 * URL del reproductor. Para Bunny va firmada y caduca en {@code expiresAt}; para YouTube {@code expiresAt} es nulo.
 * {@code protocol} dice qué reproductor es ({@code bunny}, {@code youtube}, {@code video-service}); {@code base} y {@code playerOrigin}
 * solo existen con {@code video-service} (prefijo firmado de la entrega para HLS/miniaturas y origen del postMessage).
 */
public record PlaybackUrl(String embedUrl, String protocol, String base, String playerOrigin, Instant expiresAt) {

    public static final String BUNNY = "bunny";
    public static final String YOUTUBE = "youtube";
    public static final String VIDEO_SERVICE = "video-service";
}
