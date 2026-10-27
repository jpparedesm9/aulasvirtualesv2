package cloud.aulasvirtuales.lms.media.internal.videoservice;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kiwikoders.video.PlaybackSigner;
import com.kiwikoders.video.Webhooks;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

/** Humo del SDK: los vectores compartidos con VideoProcessor deben dar el mismo resultado con el jar real. */
class VideoSdkVectorsTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode vector(String nombre) throws Exception {
        try (InputStream in = VideoSdkVectorsTest.class.getResourceAsStream("/video-service/" + nombre)) {
            return JSON.readTree(in);
        }
    }

    @Test
    void playbackFirstVector() throws Exception {
        JsonNode caso = vector("playback-vector.json").get("cases").get(0);
        String token = PlaybackSigner.sign(
                caso.get("secret").asText(), caso.get("videoId").asText(), caso.get("exp").asLong());
        assertThat(token).isEqualTo(caso.get("sig").asText());
    }

    @Test
    void webhookMainVector() throws Exception {
        JsonNode v = vector("webhook-vector.json");
        boolean ok = Webhooks.verify(
                v.get("secret").asText(),
                v.get("timestamp").asText(),
                v.get("body").asText(),
                v.get("signature").asText(),
                v.get("nowSec").asLong(),
                Webhooks.DEFAULT_TOLERANCE_SEC);
        assertThat(ok).isTrue();
    }
}
