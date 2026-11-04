package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.calendar.internal.realtimekit.RecordingPayloadParser.Parsed;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** La forma del JSON del webhook aún no está verificada contra RealtimeKit: el analizador acepta camelCase y snake_case y se concentra en esta clase. */
class RecordingPayloadParserTest {

    private final RecordingPayloadParser parser = new RecordingPayloadParser(JsonMapper.builder().build());
    private final UUID meeting = UUID.randomUUID(), recording = UUID.randomUUID(), session = UUID.randomUUID();

    private Optional<Parsed> parse(String json) { return parser.parse(json.getBytes(StandardCharsets.UTF_8)); }

    @Test
    void payloadParserAcceptsCamelAndSnakeCase() {
        String camel = """
                {"event":"recording.statusUpdate","meeting":{"id":"%s"},
                 "recording":{"id":"%s","status":"UPLOADED","sessionId":"%s","outputFileName":"a_b.mp4","fileSize":12345,"duration":61,
                   "startedTime":"2026-11-03T15:00:00Z","stoppedTime":"2026-11-03T16:00:00Z"}}""".formatted(meeting, recording, session);
        String snake = """
                {"event":"recording.statusUpdate","meeting":{"id":"%s"},
                 "recording":{"id":"%s","status":"UPLOADED","session_id":"%s","output_file_name":"a_b.mp4","file_size":12345,"recording_duration":61,
                   "started_time":"2026-11-03T15:00:00Z","stopped_time":"2026-11-03T16:00:00Z"}}""".formatted(meeting, recording, session);
        for (String json : new String[] {camel, snake}) {
            Parsed p = parse(json).orElseThrow();
            assertThat(p.event()).isEqualTo("recording.statusUpdate");
            assertThat(p.meetingId()).isEqualTo(meeting);
            Parsed.Recording r = p.recording();
            assertThat(r.id()).isEqualTo(recording);
            assertThat(r.status()).isEqualTo("UPLOADED");
            assertThat(r.sessionId()).isEqualTo(session);
            assertThat(r.outputFileName()).isEqualTo("a_b.mp4");
            assertThat(r.fileSize()).isEqualTo(12345L);
            assertThat(r.durationSeconds()).isEqualTo(61);
            assertThat(r.startedTime()).isEqualTo(Instant.parse("2026-11-03T15:00:00Z"));
            assertThat(r.stoppedTime()).isEqualTo(Instant.parse("2026-11-03T16:00:00Z"));
        }
    }

    @Test
    void meetingIdFallsBackToTheRecordingObjectAndDurationHasAliases() {
        Parsed p = parse("""
                {"event":"recording.statusUpdate","recording":{"id":"%s","status":"uploading","meeting_id":"%s","recordingDuration":7.0}}"""
                .formatted(recording, meeting)).orElseThrow();
        assertThat(p.meetingId()).isEqualTo(meeting);
        assertThat(p.recording().status()).as("el estado se normaliza a mayúsculas").isEqualTo("UPLOADING");
        assertThat(p.recording().durationSeconds()).isEqualTo(7);
        assertThat(p.recording().outputFileName()).isNull();
    }

    @Test
    void meetingEventsNeedOnlyTheMeetingId() {
        Parsed p = parse("{\"event\":\"meeting.started\",\"meeting\":{\"id\":\"%s\"}}".formatted(meeting)).orElseThrow();
        assertThat(p.event()).isEqualTo("meeting.started");
        assertThat(p.meetingId()).isEqualTo(meeting);
        assertThat(p.recording()).isNull();
    }

    @Test
    void anythingMissingOrInvalidIsEmpty() {
        assertThat(parse("{\"event\":\"meeting.started\",\"meeting\":{\"id\":\"no-es-uuid\"}}")).isEmpty();
        assertThat(parse("{\"event\":\"meeting.started\"}")).isEmpty();
        assertThat(parse("{\"event\":\"meeting.participantJoined\",\"meeting\":{\"id\":\"%s\"}}".formatted(meeting))).isEmpty();
        assertThat(parse("{\"meeting\":{\"id\":\"%s\"}}".formatted(meeting))).isEmpty();
        assertThat(parse("{\"event\":\"recording.statusUpdate\",\"meeting\":{\"id\":\"%s\"}}".formatted(meeting))).isEmpty();
        assertThat(parse("{\"event\":\"recording.statusUpdate\",\"meeting\":{\"id\":\"%s\"},\"recording\":{\"id\":\"x\",\"status\":\"UPLOADED\"}}".formatted(meeting))).isEmpty();
        assertThat(parse("{\"event\":\"recording.statusUpdate\",\"meeting\":{\"id\":\"%s\"},\"recording\":{\"id\":\"%s\"}}".formatted(meeting, recording))).isEmpty();
    }

    @Test
    void invalidOptionalFieldsBecomeNullInsteadOfRejectingTheEvent() {
        Parsed p = parse("""
                {"event":"recording.statusUpdate","meeting":{"id":"%s"},
                 "recording":{"id":"%s","status":"UPLOADED","sessionId":"nope","fileSize":-5,"duration":"x","startedTime":"ayer","downloadUrlExpiry":42}}"""
                .formatted(meeting, recording)).orElseThrow();
        assertThat(p.recording().sessionId()).isNull();
        assertThat(p.recording().fileSize()).isNull();
        assertThat(p.recording().durationSeconds()).isNull();
        assertThat(p.recording().startedTime()).isNull();
    }

    @Test
    void theDownloadUrlOfThePayloadIsNeverRead() {
        Parsed p = parse("""
                {"event":"recording.statusUpdate","meeting":{"id":"%s"},
                 "recording":{"id":"%s","status":"UPLOADED","outputFileName":"a.mp4","downloadUrl":"https://evil.test/x","download_url":"https://evil.test/y"}}"""
                .formatted(meeting, recording)).orElseThrow();
        assertThat(p.recording().toString()).doesNotContain("evil.test");
        assertThat(Parsed.Recording.class.getRecordComponents()).extracting(java.lang.reflect.RecordComponent::getName)
                .noneMatch(n -> n.toLowerCase().contains("download"));
    }

    @Test
    void unreadableJsonThrows() {
        org.junit.jupiter.api.Assertions.assertThrows(tools.jackson.core.JacksonException.class, () -> parser.parse("no json".getBytes(StandardCharsets.UTF_8)));
    }
}
