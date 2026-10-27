package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.time.Instant;
import java.util.Map;

/** Permiso de subida directa (bloque {@code upload}). La URL lleva la firma: nunca se persiste ni se registra, y {@code toString} no la muestra. */
public record UploadGrantView(String videoId, String url, Map<String, String> headers, Instant expiresAt, Long maxBytes) {

    @Override
    public String toString() {
        return "UploadGrantView[videoId=" + videoId + ", url=****, expiresAt=" + expiresAt + "]";
    }
}
