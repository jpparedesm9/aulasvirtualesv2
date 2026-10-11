package cloud.aulasvirtuales.lms.notification.internal;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

/**
 * Posición de la paginación por keyset de la lista de avisos: {@code (created_at, id)} del último aviso entregado.
 * Se serializa como base64url opaco de {@code <microsegundos desde la época>|<uuid>}: Postgres guarda microsegundos,
 * así que ni más ni menos precisión (con milisegundos el keyset saltaría o repetiría filas del mismo milisegundo).
 */
record Cursor(Instant createdAt, UUID id) {

    String encode() {
        long micros = ChronoUnit.MICROS.between(Instant.EPOCH, createdAt);
        return Base64.getUrlEncoder().withoutPadding().encodeToString((micros + "|" + id).getBytes(StandardCharsets.UTF_8));
    }

    /** @throws DomainException {@code VALIDATION} ante cualquier entrada que no sea un cursor emitido por {@link #encode()} */
    static Cursor decode(String raw) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length != 2) throw new IllegalArgumentException();
            return new Cursor(Instant.EPOCH.plus(Long.parseLong(parts[0]), ChronoUnit.MICROS), UUID.fromString(parts[1]));
        } catch (RuntimeException e) {  // null, base64 inválido, número o uuid mal formados, instante fuera de rango
            throw new DomainException(ErrorCode.VALIDATION);
        }
    }
}
