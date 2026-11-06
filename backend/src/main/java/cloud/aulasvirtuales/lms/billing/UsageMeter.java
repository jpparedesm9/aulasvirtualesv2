package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/**
 * Medición del uso mensual por institución (ADR-0101). Lo llaman los módulos que gastan recursos con coste (IA, reuniones, grabación,
 * transcripción) después de consumirlos; cada llamada es atómica, desborda a los paquetes cuando el cupo del plan se agota y nunca
 * lanza: un fallo de medición se registra y no rompe la operación que mide. Las puertas (¿puedo consumir?) están en {@link Entitlements}.
 */
public interface UsageMeter {
    void addAiCalls(UUID tenantId, int calls);
    void addMeetingMinutes(UUID tenantId, int participantMinutes);
    void addRecordingMinutes(UUID tenantId, int minutes);
    void addTranscriptionSeconds(UUID tenantId, long seconds);
}
