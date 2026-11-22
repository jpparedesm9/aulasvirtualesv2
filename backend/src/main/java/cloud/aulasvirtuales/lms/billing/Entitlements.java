package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/**
 * Interface: Entitlements
 *
 * Puerta única del derecho de una institución. Caché de 30 s por institución, invalidada por {@link SubscriptionChanged}.
 */
public interface Entitlements {
    /**
     * Function: current
     *
     * El derecho vigente de una institución.
     *
     * Parameters:
     *
     *    tenantId - Institución consultada.
     */
    Entitlement current(UUID tenantId);
    /**
     * Function: current
     *
     * La institución del contexto ({@code TenantContext.require()}).
     */
    Entitlement current();
    /**
     * Function: requireAi
     *
     * Puerta de la IA.
     *
     * Throws:
     *
     *    DomainException - 403 {@code AI_NOT_IN_PLAN} si el plan vigente no incluye IA, o 409 {@code AI_QUOTA_EXCEEDED} si el cupo del mes
     *    está agotado y los cupos se imponen.
     */
    void requireAi();
    /**
     * Function: requireMeetingMinutes
     *
     * Puerta de las reuniones.
     *
     * Throws:
     *
     *    DomainException - 409 {@code MEETING_QUOTA_EXCEEDED} si no quedan minutos de reunión y los cupos se imponen.
     */
    void requireMeetingMinutes();
    /**
     * Function: requireTranscription
     *
     * Puerta de la transcripción.
     *
     * Parameters:
     *
     *    seconds - Duración que se quiere transcribir.
     *
     * Throws:
     *
     *    DomainException - 409 {@code TRANSCRIPTION_QUOTA_EXCEEDED} si la duración no cabe en el cupo y los cupos se imponen.
     */
    void requireTranscription(long seconds);
    /**
     * Function: recordingAllowed
     *
     * ¿Quedan minutos de grabación? (aviso, no bloqueo: RealtimeKit no pregunta antes de grabar). Siempre {@code true} si no se imponen cupos.
     *
     * Parameters:
     *
     *    tenantId - Institución consultada.
     */
    boolean recordingAllowed(UUID tenantId);
}
