package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Vectores compartidos con el servicio de vídeo (docs/integration/video-service): si fallan, la interoperabilidad está rota. */
class VideoServiceSignaturesTest {

    static JsonNode load(String name) throws IOException {
        try (InputStream in = VideoServiceSignaturesTest.class.getResourceAsStream("/videoservice/" + name)) {
            return JsonMapper.builder().build().readTree(in);
        }
    }

    private static boolean verify(JsonNode c, String body) {
        return VideoServiceSignatures.verifyWebhook(c.path("secret").asString(), c.path("timestamp").asString(),
                body.getBytes(StandardCharsets.UTF_8), c.path("signature").asString(), c.path("nowSec").asLong(),
                VideoServiceSignatures.DEFAULT_TOLERANCE_SEC);
    }

    @Test
    void webhookVectorsMatch() throws IOException {
        JsonNode v = load("webhook-vector.json");
        assertThat(verify(v, v.path("body").asString())).as("vector base").isTrue();
        int n = 1;
        for (JsonNode c : v.path("positive")) {
            assertThat(verify(c, c.path("body").asString())).as(c.path("name").asString()).isEqualTo(c.path("expected").asBoolean());
            n++;
        }
        for (JsonNode c : v.path("negative")) {
            assertThat(verify(c, c.path("body").asString())).as(c.path("name").asString()).isEqualTo(c.path("expected").asBoolean());
            n++;
        }
        assertThat(n).isEqualTo(24);
    }

    @Test
    void webhookRejectsMissingInputsWithoutThrowing() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        assertThat(VideoServiceSignatures.verifyWebhook("", "1", body, "sha256=" + "0".repeat(64), 1, 300)).isFalse();
        assertThat(VideoServiceSignatures.verifyWebhook(null, "1", body, "sha256=" + "0".repeat(64), 1, 300)).isFalse();
        assertThat(VideoServiceSignatures.verifyWebhook("s", null, body, "sha256=" + "0".repeat(64), 1, 300)).isFalse();
        assertThat(VideoServiceSignatures.verifyWebhook("s", "1", null, "sha256=" + "0".repeat(64), 1, 300)).isFalse();
        assertThat(VideoServiceSignatures.verifyWebhook("s", "1", body, null, 1, 300)).isFalse();
    }

    @Test
    void playbackTokenVectorsMatch() throws IOException {
        JsonNode v = load("playback-vector.json");
        assertThat(v.path("cases").size()).isGreaterThanOrEqualTo(4);
        for (JsonNode c : v.path("cases")) {
            assertThat(VideoServiceSignatures.playbackToken(c.path("secret").asString(), c.path("videoId").asString(), c.path("exp").asLong()))
                    .isEqualTo(c.path("sig").asString());
        }
    }
}
