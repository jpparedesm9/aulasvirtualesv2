package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/** Puerta única del derecho de una institución. Caché de 30 s por institución, invalidada por {@link SubscriptionChanged}. */
public interface Entitlements {
    Entitlement current(UUID tenantId);
    /** La institución del contexto ({@code TenantContext.require()}). */
    Entitlement current();
    /** 403 {@code AI_NOT_IN_PLAN} si el plan vigente no incluye IA, o 409 {@code AI_QUOTA_EXCEEDED} si el cupo del mes está agotado y los cupos se imponen. */
    void requireAi();
    /** 409 {@code MEETING_QUOTA_EXCEEDED} si no quedan minutos de reunión y los cupos se imponen. */
    void requireMeetingMinutes();
    /** 409 {@code TRANSCRIPTION_QUOTA_EXCEEDED} si la duración no cabe en el cupo de transcripción y los cupos se imponen. */
    void requireTranscription(long seconds);
    /** ¿Quedan minutos de grabación? (aviso, no bloqueo: RealtimeKit no pregunta antes de grabar). Siempre {@code true} si no se imponen cupos. */
    boolean recordingAllowed(UUID tenantId);
}
