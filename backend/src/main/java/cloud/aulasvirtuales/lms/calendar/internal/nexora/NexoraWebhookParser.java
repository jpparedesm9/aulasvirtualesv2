package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Class: NexoraWebhookParser
 * Reads an already verified Nexora webhook body (Nexora/docs/api.md, "Entrega"): {@code {"id","type","createdAt","data"}}. Only
 * {@code meeting.started} and {@code meeting.ended} are used; any other type ({@code participant.*} included), a missing or malformed
 * meeting or session id, or a {@code data.metadata} that is not our {@code "<tenantId>/<eventId>"} gives {@link Optional#empty()}: the
 * notice is ignored. Times that are missing or unreadable stay null. A body that is not JSON throws
 * {@link tools.jackson.core.JacksonException}. It never logs anything.
 */
@Component
public class NexoraWebhookParser {

    public static final String MEETING_STARTED = "meeting.started";
    public static final String MEETING_ENDED = "meeting.ended";
    /** Nexora ids: {@code <prefix>_<26 Crockford base32 characters>}. */
    private static final String ID_BODY = "[0-9A-HJKMNP-TV-Z]{26}";
    private static final Pattern MEETING_ID = Pattern.compile("^mtg_" + ID_BODY + "$");
    private static final Pattern SESSION_ID = Pattern.compile("^rms_" + ID_BODY + "$");
    private static final String UUID_FORM = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    /** The metadata our meetings are created with (NexoraMeetingBackend): tenant id and event id. */
    private static final Pattern METADATA = Pattern.compile("^(" + UUID_FORM + ")/(" + UUID_FORM + ")$");

    /**
     * Class: Parsed
     * A usable notice.
     *
     * Parameters:
     * type - {@link #MEETING_STARTED} or {@link #MEETING_ENDED}.
     * tenantId - Institution, from {@code data.metadata}.
     * eventId - Event, from {@code data.metadata}.
     * meetingRef - Nexora's meeting id ({@code data.meetingId}).
     * sessionId - Room session id ({@code data.sessionId}).
     * startedAt - Start of the session, or null.
     * endedAt - End of the session ({@code meeting.ended} only), or null.
     * participantMinutes - Billed minutes of the whole room ({@code meeting.ended} only; 0 for {@code meeting.started}).
     */
    public record Parsed(String type, UUID tenantId, UUID eventId, String meetingRef, String sessionId, Instant startedAt, Instant endedAt,
                         double participantMinutes) { }

    private final ObjectMapper mapper;

    public NexoraWebhookParser(ObjectMapper mapper) { this.mapper = mapper; }

    /**
     * Function: parse
     *
     * Parameters:
     * body - Raw body, already verified.
     *
     * Returns:
     * The notice, or empty when it is not one we act on.
     *
     * Throws:
     * JacksonException - When the body is not JSON.
     */
    public Optional<Parsed> parse(byte[] body) {
        JsonNode n = mapper.readTree(body);
        String type = n.path("type").asString("");
        if (!MEETING_STARTED.equals(type) && !MEETING_ENDED.equals(type)) return Optional.empty();
        JsonNode d = n.path("data");
        String meetingRef = text(d.path("meetingId"));
        String sessionId = text(d.path("sessionId"));
        Matcher meta = METADATA.matcher(text(d.path("metadata")));
        if (!MEETING_ID.matcher(meetingRef).matches() || !SESSION_ID.matcher(sessionId).matches() || !meta.matches()) return Optional.empty();
        double minutes = 0;
        if (MEETING_ENDED.equals(type)) {
            JsonNode m = d.path("participantMinutes");
            if (!m.isNumber()) return Optional.empty();
            minutes = m.asDouble();
        }
        return Optional.of(new Parsed(type, UUID.fromString(meta.group(1)), UUID.fromString(meta.group(2)), meetingRef, sessionId,
                instant(d.path("startedAt")), instant(d.path("endedAt")), minutes));
    }

    private static String text(JsonNode n) { return n.isString() ? n.asString("") : ""; }

    private static Instant instant(JsonNode n) {
        String s = text(n);
        if (s.isEmpty()) return null;
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
