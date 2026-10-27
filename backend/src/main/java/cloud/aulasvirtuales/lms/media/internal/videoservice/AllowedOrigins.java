package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.util.List;
import java.util.Objects;

/** Respuesta de {@code GET /v1/allowed-origins}: la lista vigente del proyecto y su tope. */
public record AllowedOrigins(List<String> origins, int max) {
    public static final int DEFAULT_MAX = 50;

    public AllowedOrigins {
        origins = List.copyOf(origins);
    }

    /** La del SDK, con el mismo criterio de siempre: sin lista → vacía; {@code max} ausente o no positivo → {@value #DEFAULT_MAX}. */
    static AllowedOrigins of(com.kiwikoders.video.model.AllowedOrigins r) {
        List<String> origins = r.origins() == null ? List.of() : r.origins().stream().map(o -> Objects.requireNonNullElse(o, "")).toList();
        return new AllowedOrigins(origins, r.max() > 0 ? r.max() : DEFAULT_MAX);
    }
}
