package cloud.aulasvirtuales.lms.billing;

import java.util.UUID;

/**
 * Interface: UsageMeter
 *
 * Metering of monthly usage per institution (ADR-0101). It is called by the modules that spend costly resources (AI, meetings, recording,
 * transcription) after consuming them; each call is atomic, overflows to the packs when the plan's allowance runs out and never throws: a
 * metering failure is logged and does not break the operation it measures (except <addMeetingMinutesInTransaction>, which takes part in
 * the caller's transaction and throws). The gates (can I consume?) are in {@link Entitlements}.
 */
public interface UsageMeter {
    /**
     * Function: addAiCalls
     *
     * Adds AI queries to the institution's usage for the month.
     *
     * Parameters:
     *
     *    tenantId - Institution that consumes.
     *    calls    - Queries consumed.
     */
    void addAiCalls(UUID tenantId, int calls);
    /**
     * Function: addMeetingMinutes
     *
     * Adds meeting minutes (per participant) to the month's usage.
     *
     * Parameters:
     *
     *    tenantId          - Institution that consumes.
     *    participantMinutes - Minutes per participant consumed.
     */
    void addMeetingMinutes(UUID tenantId, int participantMinutes);
    /**
     * Function: addMeetingMinutesInTransaction
     *
     * Like <addMeetingMinutes>, but INSIDE the caller's transaction (it must exist) and failing loudly: used when the metered fact is
     * recorded in that same transaction (a Nexora session), so a metering failure rolls the record back and a retry meters again. The
     * caller takes the usage row's lock last. The cached entitlement is invalidated after the commit.
     *
     * Parameters:
     *
     *    tenantId          - Institution that consumes.
     *    participantMinutes - Minutes per participant consumed; zero or negative does nothing.
     *
     * Throws:
     *
     *    IllegalTransactionStateException without a transaction; any metering failure (the caller's transaction then rolls back).
     */
    void addMeetingMinutesInTransaction(UUID tenantId, int participantMinutes);
    /**
     * Function: addRecordingMinutes
     *
     * Adds recording minutes to the month's usage.
     *
     * Parameters:
     *
     *    tenantId - Institution that consumes.
     *    minutes  - Minutes recorded.
     */
    void addRecordingMinutes(UUID tenantId, int minutes);
    /**
     * Function: addTranscriptionSeconds
     *
     * Adds transcription seconds to the month's usage.
     *
     * Parameters:
     *
     *    tenantId - Institution that consumes.
     *    seconds  - Seconds transcribed.
     */
    void addTranscriptionSeconds(UUID tenantId, long seconds);
}
