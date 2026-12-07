package cloud.aulasvirtuales.lms.calendar.internal;

import java.time.Instant;
import java.util.UUID;

/**
 * Interface: MeetingBackend
 *
 * One video-meeting provider behind {@link MeetingService} (spec 2026-12-06 §4.3): create the event's meeting, issue a person's token
 * and end the meeting. {@code MeetingService} picks the implementation by the event's {@code meeting_provider} and keeps everything
 * else (checks, entry window, the row lock that makes a single meeting, the recorded entry). Implementations translate their client's
 * errors into {@code DomainException} codes and log only the short reason and status, never bodies or tokens.
 */
public interface MeetingBackend {

    /**
     * Function: provider
     *
     * Returns:
     *
     *    The {@code event.meeting_provider} value this backend serves ({@code REALTIMEKIT} or {@code NEXORA}).
     */
    String provider();

    /**
     * Function: createMeeting
     *
     * Creates the event's meeting at the provider. Called only by the entry that holds the event row lock.
     *
     * Parameters:
     *
     *    event    - The locked event row.
     *    tenantId - Institution of the event.
     *    now      - Current time (the remaining window is measured from it).
     *
     * Returns:
     *
     *    The meeting: {@code key} goes to {@code event.meeting_id} and {@code event_meeting_join.meeting_id}; {@code ref} (null if
     *    the provider has no separate id) goes to {@code event.meeting_ref}.
     *
     * Throws:
     *
     *    DomainException MEETINGS_NOT_CONFIGURED, a MEETING_SERVICE_* code or MEETING_PROVIDER_ERROR.
     */
    Created createMeeting(EventStore.Row event, UUID tenantId, Instant now);

    /**
     * Function: issueToken
     *
     * Registers a person in the meeting and returns the token that opens the room (a secret: never logged or stored).
     *
     * Parameters:
     *
     *    meeting     - The event's meeting.
     *    event       - The event (title, entry window).
     *    userId      - The person.
     *    displayName - Name shown in the room.
     *    host        - Whether the person can edit the event (host role).
     *
     * Returns:
     *
     *    The participant token; it expires when the entry window closes.
     *
     * Throws:
     *
     *    DomainException MEETINGS_NOT_CONFIGURED, a MEETING_SERVICE_* code or MEETING_PROVIDER_ERROR.
     */
    String issueToken(Handle meeting, EventStore.Row event, UUID userId, String displayName, boolean host);

    /**
     * Function: serverUrl
     *
     * Requires the provider to be configured; {@code MeetingService} calls it before the entry window check, as the configuration
     * check always was.
     *
     * Returns:
     *
     *    The base URL the browser loads the room from, or null when the provider's own SDK knows it.
     *
     * Throws:
     *
     *    DomainException MEETINGS_NOT_CONFIGURED if the provider is not configured.
     */
    String serverUrl();

    /**
     * Function: supportsRecording
     *
     * Returns:
     *
     *    Whether meetings of this provider can be recorded (the plan must allow it too).
     */
    boolean supportsRecording();

    /**
     * Function: end
     *
     * Ends the meeting at the provider (everybody inside leaves).
     *
     * Parameters:
     *
     *    meeting - The meeting to end.
     *
     * Throws:
     *
     *    RuntimeException if the provider fails; callers that must not fail catch it.
     */
    void end(Handle meeting);

    /**
     * Class: Created
     *
     * A meeting just created: our {@code key} and the provider's {@code ref} (null if none).
     */
    record Created(UUID key, String ref) { }

    /**
     * Class: Handle
     *
     * An existing meeting: our {@code key} ({@code event.meeting_id}) and the provider's {@code ref} ({@code event.meeting_ref}, null
     * if none).
     */
    record Handle(UUID key, String ref) { }
}
