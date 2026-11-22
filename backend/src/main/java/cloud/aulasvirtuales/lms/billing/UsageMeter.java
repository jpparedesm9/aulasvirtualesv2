package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/**
 * Interface: UsageMeter
 *
 * Medición del uso mensual por institución (ADR-0101). Lo llaman los módulos que gastan recursos con coste (IA, reuniones, grabación,
 * transcripción) después de consumirlos; cada llamada es atómica, desborda a los paquetes cuando el cupo del plan se agota y nunca
 * lanza: un fallo de medición se registra y no rompe la operación que mide. Las puertas (¿puedo consumir?) están en {@link Entitlements}.
 */
public interface UsageMeter {
    /**
     * Function: addAiCalls
     *
     * Suma consultas de IA al uso del mes de la institución.
     *
     * Parameters:
     *
     *    tenantId - Institución que consume.
     *    calls    - Consultas consumidas.
     */
    void addAiCalls(UUID tenantId, int calls);
    /**
     * Function: addMeetingMinutes
     *
     * Suma minutos de reunión (por participante) al uso del mes.
     *
     * Parameters:
     *
     *    tenantId          - Institución que consume.
     *    participantMinutes - Minutos por participante consumidos.
     */
    void addMeetingMinutes(UUID tenantId, int participantMinutes);
    /**
     * Function: addRecordingMinutes
     *
     * Suma minutos de grabación al uso del mes.
     *
     * Parameters:
     *
     *    tenantId - Institución que consume.
     *    minutes  - Minutos grabados.
     */
    void addRecordingMinutes(UUID tenantId, int minutes);
    /**
     * Function: addTranscriptionSeconds
     *
     * Suma segundos de transcripción al uso del mes.
     *
     * Parameters:
     *
     *    tenantId - Institución que consume.
     *    seconds  - Segundos transcritos.
     */
    void addTranscriptionSeconds(UUID tenantId, long seconds);
}
