package cloud.aulasvirtuales.lms.media;

import java.time.Instant;
import java.util.Map;

/**
 * PUT directo del navegador al bucket del servicio de vídeo (spec VIDEO_SERVICE §2.3): {@code url} prefirmada hasta {@code expiresAt} y las
 * cabeceras firmadas que hay que reenviar tal cual. La URL lleva la firma: nunca se persiste ni se registra, y {@code toString} no la muestra.
 */
public record UploadGrant(String url, Map<String, String> headers, Instant expiresAt) {

    @Override
    public String toString() {
        return "UploadGrant[url=****, headers=" + headers + ", expiresAt=" + expiresAt + "]";
    }
}
