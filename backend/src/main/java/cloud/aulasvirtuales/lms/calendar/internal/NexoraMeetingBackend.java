package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraException;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: NexoraMeetingBackend
 *
 * Nexora (ComputeHub's meetings service) behind {@link MeetingBackend} (spec 2026-12-06 §4.3). Nexora's meeting id ({@code mtg_...})
 * is not a uuid: the key is the event's own id and the Nexora id is the {@code ref}. The meeting is created with the event's title and
 * {@code metadata = tenantId/eventId} (the webhook finds the event with it), without {@code maxParticipants} or {@code permissions}
 * (Nexora's defaults apply). No recording.
 *
 * Errors: 402 {@code TENANT_SUSPENDED} is MEETING_SERVICE_SUSPENDED, 402 {@code BUDGET_EXCEEDED} is MEETING_SERVICE_BUDGET_EXCEEDED,
 * 403 {@code SERVICE_DISABLED} or {@code KEY_SERVICE_MISMATCH} is MEETING_SERVICE_DISABLED; anything else (invalid key, 429, 5xx,
 * timeouts) is MEETING_PROVIDER_ERROR. Only the short reason and status are logged.
 */
@Component
class NexoraMeetingBackend implements MeetingBackend {
    private static final Logger log = LoggerFactory.getLogger(NexoraMeetingBackend.class);

    private final NexoraClient client; private final NexoraConfigProvider config;

    NexoraMeetingBackend(NexoraClient client, NexoraConfigProvider config) {
        this.client = client; this.config = config;
    }

    @Override
    public String provider() { return EventRules.NEXORA; }

    @Override
    public Created createMeeting(EventStore.Row event, UUID tenantId, Instant now) {
        var cfg = config.require();
        try {
            String ref = client.createMeeting(cfg, new CreateMeeting(event.title(), tenantId + "/" + event.id()));
            return new Created(event.id(), ref);
        } catch (NexoraException ex) {
            throw rejected(event.id(), ex);
        }
    }

    /** Function: issueToken — role {@code host} or {@code participant}, {@code externalId} = the user's id, expiring when the window closes. */
    @Override
    public String issueToken(Handle meeting, EventStore.Row event, UUID userId, String displayName, boolean host) {
        var cfg = config.require();
        try {
            return client.addParticipant(cfg, meeting.ref(), new AddParticipant(host ? "host" : "participant", displayName, userId.toString(),
                    event.meetingClosesAt()));
        } catch (NexoraException ex) {
            throw rejected(event.id(), ex);
        }
    }

    /** Function: serverUrl — Nexora's base URL: the browser loads the room component from it. */
    @Override
    public String serverUrl() { return config.require().baseUrl(); }

    @Override
    public boolean supportsRecording() { return false; }

    /** Function: end — ends the session in progress and removes everybody; the meeting itself stays (see <delete>). */
    @Override
    public void end(Handle meeting) { client.endMeeting(config.require(), meeting.ref()); }

    /**
     * Function: delete
     *
     * Closes the meeting for good in Nexora (every token stops working). Not part of {@link MeetingBackend}: only deleting a Nexora
     * event needs it.
     *
     * Parameters:
     *
     *    meeting - The meeting to delete.
     *
     * Throws:
     *
     *    RuntimeException if Nexora is not configured or fails.
     */
    void delete(Handle meeting) { client.deleteMeeting(config.require(), meeting.ref()); }

    /**
     * Function: translate
     *
     * Parameters:
     *
     *    ex - Nexora's error (status and code only).
     *
     * Returns:
     *
     *    The meeting service code for a tenant-level refusal, MEETING_PROVIDER_ERROR for anything else.
     */
    private static ErrorCode translate(NexoraException ex) {
        String code = ex.code();
        if (ex.status() == 402 && "TENANT_SUSPENDED".equals(code)) return ErrorCode.MEETING_SERVICE_SUSPENDED;
        if (ex.status() == 402 && "BUDGET_EXCEEDED".equals(code)) return ErrorCode.MEETING_SERVICE_BUDGET_EXCEEDED;
        if (ex.status() == 403 && ("SERVICE_DISABLED".equals(code) || "KEY_SERVICE_MISMATCH".equals(code))) return ErrorCode.MEETING_SERVICE_DISABLED;
        return ErrorCode.MEETING_PROVIDER_ERROR;
    }

    private static DomainException rejected(UUID eventId, NexoraException ex) {
        // only the short reason and the HTTP status: the exception carries no bodies or tokens
        log.warn("Nexora rechazó la entrada al evento {} ({})", eventId, ex.getMessage());
        return new DomainException(translate(ex));
    }
}
