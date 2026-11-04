package cloud.aulasvirtuales.lms.calendar.internal;

import java.util.UUID;

/**
 * Evento de aplicación: la grabación {@code recordingId} pasó a {@code IMPORTING} y está lista para importarse a la biblioteca. Se publica
 * DESPUÉS del commit de la transacción que movió la fila. Lleva solo ids a propósito: de dónde bajar el archivo no se toma del webhook
 * (no es de fiar), quien importe obtiene la URL de la API autenticada ({@code RealtimeKitClient.recording}).
 */
public record RecordingImportRequested(UUID tenantId, UUID recordingId) { }
