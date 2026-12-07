package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/**
 * Class: NexoraWebhookVerifierTest
 * {@code Nexora-Signature} checks against the published test vector of Nexora/docs/api.md ("Firma"), with a fixed clock.
 */
class NexoraWebhookVerifierTest {

    static final String SECRET = "ejemplo-no-real-secreto-de-webhook-000000000";
    static final long T = 1796396400L;
    static final String V1 = "7366c072bbd06af73f036822380b67c0f4a43e589bff073e92e56be966dbcebc";
    static final String BODY = "{\"id\":\"evt_01JAF3Q7M8N9P0R1S2T3V4W5X6\",\"type\":\"participant.joined\",\"createdAt\":\"2026-12-04T15:00:00.000Z\","
            + "\"data\":{\"meetingId\":\"mtg_01JAF3Q7M8N9P0R1S2T3V4W5X7\",\"sessionId\":\"rms_01JAF3Q7M8N9P0R1S2T3V4W5X8\","
            + "\"participantId\":\"ptc_01JAF3Q7M8N9P0R1S2T3V4W5X9\",\"externalId\":\"user-42\",\"role\":\"participant\","
            + "\"joinedAt\":\"2026-12-04T15:00:00.000Z\",\"metadata\":\"course-42\"}}";
    static final String HEADER = "t=" + T + ",v1=" + V1;

    private static NexoraWebhookVerifier verifier(String secret, Instant now) {
        NexoraConfigProvider config = mock(NexoraConfigProvider.class);
        when(config.current()).thenReturn(new NexoraConfig("nx_key", "https://nexora.example", secret));
        return new NexoraWebhookVerifier(config, Clock.fixed(now, ZoneOffset.UTC));
    }

    private static byte[] body() { return BODY.getBytes(StandardCharsets.UTF_8); }

    @Test
    void validSignatureAccepted() {
        assertThat(verifier(SECRET, Instant.ofEpochSecond(T)).verify(body(), HEADER)).isTrue();
        // within the 5 minute tolerance, in both directions
        assertThat(verifier(SECRET, Instant.ofEpochSecond(T + 300)).verify(body(), HEADER)).isTrue();
        assertThat(verifier(SECRET, Instant.ofEpochSecond(T - 300)).verify(body(), HEADER)).isTrue();
    }

    @Test
    void tamperedBodyRejected() {
        byte[] tampered = BODY.replace("user-42", "user-43").getBytes(StandardCharsets.UTF_8);
        assertThat(verifier(SECRET, Instant.ofEpochSecond(T)).verify(tampered, HEADER)).isFalse();
        // a different t with the same v1 does not verify either: t is part of the signed text
        assertThat(verifier(SECRET, Instant.ofEpochSecond(T)).verify(body(), "t=" + (T + 1) + ",v1=" + V1)).isFalse();
    }

    @Test
    void wrongSecretRejected() {
        assertThat(verifier(SECRET + "x", Instant.ofEpochSecond(T)).verify(body(), HEADER)).isFalse();
    }

    @Test
    void oldTimestampRejected() {
        assertThat(verifier(SECRET, Instant.ofEpochSecond(T + 301)).verify(body(), HEADER)).isFalse();
    }

    @Test
    void futureTimestampRejected() {
        assertThat(verifier(SECRET, Instant.ofEpochSecond(T - 301)).verify(body(), HEADER)).isFalse();
    }

    @Test
    void malformedHeaderRejected() {
        NexoraWebhookVerifier v = verifier(SECRET, Instant.ofEpochSecond(T));
        assertThat(v.verify(body(), null)).isFalse();
        assertThat(v.verify(body(), "")).isFalse();
        assertThat(v.verify(body(), V1)).isFalse();
        assertThat(v.verify(body(), "v1=" + V1 + ",t=" + T)).isFalse();
        assertThat(v.verify(body(), "t=" + T + ",v1=" + V1.toUpperCase())).isFalse();
        assertThat(v.verify(body(), "t=" + T + ",v1=" + V1.substring(2))).isFalse();
        assertThat(v.verify(body(), "t=" + T + ",v1=" + V1 + "00")).isFalse();
        assertThat(v.verify(body(), " t=" + T + ",v1=" + V1)).isFalse();
        assertThat(v.verify(body(), "t=-" + T + ",v1=" + V1)).isFalse();
        assertThat(v.verify(body(), "t=99999999999999999999999,v1=" + V1)).isFalse();
        assertThat(v.verify(null, HEADER)).isFalse();
    }

    @Test
    void missingSecretRejects() {
        assertThat(verifier("", Instant.ofEpochSecond(T)).verify(body(), HEADER)).isFalse();
        assertThat(verifier(null, Instant.ofEpochSecond(T)).verify(body(), HEADER)).isFalse();
    }
}
