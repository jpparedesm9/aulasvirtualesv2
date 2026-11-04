package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Interpreta el cuerpo del webhook de RealtimeKit. La forma del JSON NO está verificada todavía contra RealtimeKit (se confirma en
 * staging): toda la suposición vive en esta clase, que acepta camelCase y snake_case en cada campo.
 *
 * <pre>
 * { "event": "recording.statusUpdate" | "meeting.started" | "meeting.ended",
 *   "meeting":   { "id": "&lt;uuid&gt;", ... },
 *   "recording": { "id": "&lt;uuid&gt;", "status": "RECORDING|UPLOADING|UPLOADED|ERRORED|INVOKED|PAUSED",
 *                  "sessionId"|"session_id", "meetingId"|"meeting_id" (solo si falta meeting.id),
 *                  "outputFileName"|"output_file_name", "fileSize"|"file_size" (bytes),
 *                  "duration"|"recordingDuration"|"recording_duration" (segundos),
 *                  "startedTime"|"started_time", "stoppedTime"|"stopped_time" (ISO-8601),
 *                  "downloadUrl"|"download_url", "downloadUrlExpiry"|"download_url_expiry" (ISO-8601) } }
 * </pre>
 *
 * Un evento de otro tipo, sin {@code meeting.id} válido o (en {@code recording.statusUpdate}) sin grabación con id y estado válidos
 * da {@link Optional#empty()}: se ignora. Los campos opcionales inválidos quedan en {@code null}. Un cuerpo que no es JSON lanza
 * {@link tools.jackson.core.JacksonException}. Nunca se registra el cuerpo ni la URL de descarga.
 */
@Component
public class RecordingPayloadParser {

    public static final String RECORDING_STATUS_UPDATE = "recording.statusUpdate";
    public static final String MEETING_STARTED = "meeting.started";
    public static final String MEETING_ENDED = "meeting.ended";
    private static final Set<String> EVENTS = Set.of(RECORDING_STATUS_UPDATE, MEETING_STARTED, MEETING_ENDED);
    private static final Pattern UUID_FORM = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern STATUS = Pattern.compile("^[A-Za-z_]{1,32}$");

    /** {@code recording} es nulo salvo en {@code recording.statusUpdate}. */
    public record Parsed(String event, UUID meetingId, Recording recording) {
        public record Recording(UUID id, String status, UUID sessionId, String outputFileName, Long fileSize, Integer durationSeconds,
                                Instant startedTime, Instant stoppedTime, String downloadUrl, Instant downloadUrlExpiry) { }
    }

    private final ObjectMapper mapper;

    public RecordingPayloadParser(ObjectMapper mapper) { this.mapper = mapper; }

    public Optional<Parsed> parse(byte[] body) {
        JsonNode n = mapper.readTree(body);
        String event = n.path("event").asString("");
        if (!EVENTS.contains(event)) return Optional.empty();
        UUID meetingId = uuid(n.path("meeting").path("id"));
        if (!RECORDING_STATUS_UPDATE.equals(event)) {
            return meetingId == null ? Optional.empty() : Optional.of(new Parsed(event, meetingId, null));
        }
        JsonNode r = n.path("recording");
        if (meetingId == null) meetingId = uuid(first(r, "meetingId", "meeting_id"));
        UUID id = uuid(r.path("id"));
        String status = r.path("status").asString("").trim().toUpperCase(java.util.Locale.ROOT);
        if (meetingId == null || id == null || !STATUS.matcher(status).matches()) return Optional.empty();
        return Optional.of(new Parsed(event, meetingId, new Parsed.Recording(id, status, uuid(first(r, "sessionId", "session_id")),
                text(first(r, "outputFileName", "output_file_name")), nonNegativeLong(first(r, "fileSize", "file_size")),
                seconds(first(r, "duration", "recordingDuration", "recording_duration")),
                instant(first(r, "startedTime", "started_time")), instant(first(r, "stoppedTime", "stopped_time")),
                text(first(r, "downloadUrl", "download_url")), instant(first(r, "downloadUrlExpiry", "download_url_expiry")))));
    }

    private static JsonNode first(JsonNode parent, String... names) {
        for (String name : names) {
            JsonNode v = parent.path(name);
            if (!v.isMissingNode() && !v.isNull()) return v;
        }
        return parent.path("");   // nodo ausente
    }

    private static UUID uuid(JsonNode n) {
        String s = n.isString() ? n.asString("") : "";
        return UUID_FORM.matcher(s).matches() ? UUID.fromString(s) : null;
    }

    private static String text(JsonNode n) {
        String s = n.isString() ? n.asString("") : "";
        return s.isBlank() ? null : s;
    }

    private static Long nonNegativeLong(JsonNode n) {
        if (!n.isNumber() || !n.canConvertToLong()) return null;
        long v = n.asLong();
        return v < 0 ? null : v;
    }

    /** Segundos enteros o decimales; negativos, no numéricos o fuera de rango dan {@code null}. */
    private static Integer seconds(JsonNode n) {
        if (!n.isNumber()) return null;
        double v = n.asDouble();
        return v < 0 || v > Integer.MAX_VALUE ? null : Integer.valueOf((int) Math.round(v));
    }

    private static Instant instant(JsonNode n) {
        String s = n.isString() ? n.asString("") : "";
        if (s.isBlank()) return null;
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(s).toInstant();
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }
}
