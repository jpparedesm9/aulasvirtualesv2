package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Instant;
import java.util.UUID;

/**
 * Evento de aplicación: la grabación {@code recordingId} pasó a {@code IMPORTING} y está lista para importarse a la biblioteca. Se publica
 * DESPUÉS del commit de la transacción que movió la fila. {@code downloadUrl} (puede ser nula) es un secreto de acceso que caduca en
 * {@code downloadUrlExpiry}: viaja solo en memoria, nunca se guarda ni se registra, y el evento no lo muestra en {@code toString}.
 */
public record RecordingImportRequested(UUID tenantId, UUID recordingId, String downloadUrl, Instant downloadUrlExpiry) {
    @Override
    public String toString() {
        return "RecordingImportRequested[tenantId=" + tenantId + ", recordingId=" + recordingId + ", downloadUrl=****, downloadUrlExpiry=" + downloadUrlExpiry + "]";
    }
}
