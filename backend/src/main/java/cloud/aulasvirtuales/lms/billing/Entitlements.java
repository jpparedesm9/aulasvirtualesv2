package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/**
 * Interface: Entitlements
 *
 * Single gate for an institution's entitlement. 30 s cache per institution, invalidated by {@link SubscriptionChanged}.
 */
public interface Entitlements {
    /**
     * Function: current
     *
     * The current entitlement of an institution.
     *
     * Parameters:
     *
     *    tenantId - Institution queried.
     */
    Entitlement current(UUID tenantId);
    /**
     * Function: current
     *
     * The context's institution ({@code TenantContext.require()}).
     */
    Entitlement current();
    /**
     * Function: requireAi
     *
     * AI gate.
     *
     * Throws:
     *
     *    DomainException - 403 {@code AI_NOT_IN_PLAN} if the current plan does not include AI, or 409 {@code AI_QUOTA_EXCEEDED} if the
     *    month's allowance is exhausted and allowances are enforced.
     */
    void requireAi();
    /**
     * Function: requireMeetingMinutes
     *
     * Meetings gate.
     *
     * Throws:
     *
     *    DomainException - 409 {@code MEETING_QUOTA_EXCEEDED} if no meeting minutes remain and allowances are enforced.
     */
    void requireMeetingMinutes();
    /**
     * Function: requireTranscription
     *
     * Transcription gate.
     *
     * Parameters:
     *
     *    seconds - Duration to be transcribed.
     *
     * Throws:
     *
     *    DomainException - 409 {@code TRANSCRIPTION_QUOTA_EXCEEDED} if the duration does not fit in the allowance and allowances are
     *    enforced.
     */
    void requireTranscription(long seconds);
    /**
     * Function: recordingAllowed
     *
     * Are there recording minutes left? (a warning, not a block: RealtimeKit does not ask before recording). Always {@code true} if
     * allowances are not enforced.
     *
     * Parameters:
     *
     *    tenantId - Institution queried.
     */
    boolean recordingAllowed(UUID tenantId);
}
