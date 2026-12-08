package cloud.aulasvirtuales.lms.calendar.internal;

import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.AddParticipant;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraClient.CreateMeeting;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfig;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraConfigProvider;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraException;
import cloud.aulasvirtuales.lms.calendar.internal.nexora.NexoraProperties;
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
 * (Nexora's defaults apply), and with the media profile of {@link NexoraProperties#mediaProfile()} ("classroom" by default: it caps the
 * video each person receives, which is what the meeting costs). A Nexora that refuses the profile (400 {@code VALIDATION_ERROR}: its
 * "media_profiles" feature is off) gets the same meeting without it, so the class still opens, and a warning is logged. The profile is
 * fixed when the meeting is created: meetings that already exist keep theirs. No recording. Creating a meeting and the server URL (checked first on every join) require Nexora
 * CONNECTED ({@link NexoraConfigProvider#requireConnected}): without the webhook secret no notice would arrive. Nexora's limits are
 * respected: the title is cut to {@value #TITLE_MAX} and the participant's name to {@value #NAME_MAX} (UTF-16 units, as Nexora counts
 * them, never splitting a character), with "Participante" for a blank name.
 *
 * Errors: 402 {@code TENANT_SUSPENDED} is MEETING_SERVICE_SUSPENDED, 402 {@code BUDGET_EXCEEDED} is MEETING_SERVICE_BUDGET_EXCEEDED,
 * 403 {@code SERVICE_DISABLED} or {@code KEY_SERVICE_MISMATCH} is MEETING_SERVICE_DISABLED; anything else (invalid key, 429, 5xx,
 * timeouts) is MEETING_PROVIDER_ERROR. Only the short reason and status are logged.
 */
@Component
class NexoraMeetingBackend implements MeetingBackend {
    private static final Logger log = LoggerFactory.getLogger(NexoraMeetingBackend.class);
    /** Nexora's limits (Nexora/docs/api.md): meeting title up to 200, participant name from 1 to 100. */
    static final int TITLE_MAX = 200, NAME_MAX = 100;
    private static final String DEFAULT_NAME = "Participante";

    private final NexoraClient client; private final NexoraConfigProvider config;
    /** Null when no profile is configured: the field is then left out and Nexora applies its default. */
    private final String mediaProfile;

    NexoraMeetingBackend(NexoraClient client, NexoraConfigProvider config, NexoraProperties props) {
        this.client = client; this.config = config;
        this.mediaProfile = props.mediaProfile().isEmpty() ? null : props.mediaProfile();
    }

    @Override
    public String provider() { return EventRules.NEXORA; }

    @Override
    public Created createMeeting(EventStore.Row event, UUID tenantId, Instant now) {
        var cfg = config.requireConnected();
        String title = clamp(event.title(), TITLE_MAX), metadata = tenantId + "/" + event.id();
        try {
            return new Created(event.id(), createWithProfile(cfg, event.id(), title, metadata));
        } catch (NexoraException ex) {
            throw rejected(event.id(), ex);
        }
    }

    /**
     * Function: createWithProfile
     *
     * Creates the meeting with the configured media profile and, only when Nexora refuses it as invalid, once more without it.
     *
     * Parameters:
     *
     *    cfg      - Current settings.
     *    eventId  - The event, for the warning.
     *    title    - Title already cut to Nexora's limit.
     *    metadata - {@code tenantId/eventId}.
     *
     * Returns:
     *
     *    The Nexora meeting id.
     *
     * Throws:
     *
     *    NexoraException on any other failure, or when the try without the profile fails too.
     */
    private String createWithProfile(NexoraConfig cfg, UUID eventId, String title, String metadata) {
        try {
            return client.createMeeting(cfg, new CreateMeeting(title, metadata, mediaProfile));
        } catch (NexoraException ex) {
            if (mediaProfile == null || ex.status() != 400 || !"VALIDATION_ERROR".equals(ex.code())) throw ex;
            log.warn("Nexora no aceptó el perfil de medios «{}» para el evento {} ({}): la reunión se crea sin perfil", mediaProfile,
                    eventId, ex.getMessage());
            return client.createMeeting(cfg, new CreateMeeting(title, metadata, null));
        }
    }

    /** Function: issueToken — role {@code host} or {@code participant}, {@code externalId} = the user's id, expiring when the window closes. */
    @Override
    public String issueToken(Handle meeting, EventStore.Row event, UUID userId, String displayName, boolean host) {
        var cfg = config.require();
        try {
            String name = displayName == null || displayName.isBlank() ? DEFAULT_NAME : clamp(displayName.strip(), NAME_MAX);
            return client.addParticipant(cfg, meeting.ref(), new AddParticipant(host ? "host" : "participant", name, userId.toString(),
                    event.meetingClosesAt()));
        } catch (NexoraException ex) {
            throw rejected(event.id(), ex);
        }
    }

    /** Function: serverUrl — Nexora's base URL: the browser loads the room component from it. MEETINGS_NOT_CONFIGURED if not connected. */
    @Override
    public String serverUrl() { return config.requireConnected().baseUrl(); }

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
     * Function: clamp
     *
     * Parameters:
     *
     *    text - Text to send to Nexora; null is empty.
     *    max  - Maximum length in UTF-16 units (how Nexora's validation counts).
     *
     * Returns:
     *
     *    The text cut to {@code max} units, one unit shorter if the cut would split a surrogate pair.
     */
    static String clamp(String text, int max) {
        if (text == null) return "";
        if (text.length() <= max) return text;
        int end = Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max;
        return text.substring(0, end);
    }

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
