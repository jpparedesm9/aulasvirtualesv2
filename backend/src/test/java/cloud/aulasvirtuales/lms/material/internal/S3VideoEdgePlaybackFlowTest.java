package cloud.aulasvirtuales.lms.material.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.storage.internal.EdgeUrlSigner;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/** Con la entrega por el borde configurada, la URL de un vídeo S3 es la del Worker con el token HMAC (spec 2026-10-14 §3.2). */
@Import(MaterialFlowSupport.MemoryStorage.class)
@TestPropertySource(properties = {"app.storage.edge.base-url=https://media.test", "app.storage.edge.signing-key=test-signing-key"})
class S3VideoEdgePlaybackFlowTest extends MaterialFlowSupport {

    String playback(String itemId) { return "/api/tenant/items/" + itemId + "/playback"; }

    @Test
    void playbackUrlPointsToTheEdgeWithAValidSignature() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[10]);
        publishSection(s);
        publishItem(item);

        var r = api.get(student, playback(item));
        assertThat(r).hasStatusOk().bodyJson().extractingPath("$.type").isEqualTo("file");
        String key = key((String) itemVideo(item, "externalId"));
        String url = TenantApi.json(r, "$.url");
        assertThat(url).startsWith("https://media.test/v/" + key + "?exp=");
        long exp = Long.parseLong(url.replaceAll(".*exp=(\\d+).*", "$1"));
        String sig = url.replaceAll(".*&sig=([0-9a-f]{64})$", "$1");
        assertThat(sig).isEqualTo(EdgeUrlSigner.sign("test-signing-key", key, exp));
        long now = Instant.now().getEpochSecond();
        assertThat(exp).isBetween(now + 3600 - 60, now + 3600 + 60);
        assertThat(Instant.parse(TenantApi.json(r, "$.expiresAt")).getEpochSecond()).isEqualTo(exp);
    }

    @Test
    void visibilityRulesAreUnchangedOnTheEdge() {
        String s = section("Vídeos");
        String item = s3VideoItem(s, "clase.mp4", new byte[4]);
        assertThat(api.get(student, playback(item))).hasStatus(404);
        assertThat(api.get(teacher, playback(item))).hasStatusOk();
        publishSection(s);
        publishItem(item);
        assertThat(api.get(outsider, playback(item))).hasStatus(403);
    }
}
