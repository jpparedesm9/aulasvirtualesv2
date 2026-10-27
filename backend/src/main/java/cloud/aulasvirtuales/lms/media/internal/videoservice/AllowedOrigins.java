package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.util.List;

/** Respuesta de {@code GET /v1/allowed-origins}: la lista vigente del proyecto y su tope. */
public record AllowedOrigins(List<String> origins, int max) {
    public static final int DEFAULT_MAX = 50;

    public AllowedOrigins {
        origins = List.copyOf(origins);
    }
}
