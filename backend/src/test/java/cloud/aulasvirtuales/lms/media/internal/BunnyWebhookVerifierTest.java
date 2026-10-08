package cloud.aulasvirtuales.lms.media.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Vectores de la Task 5 (openssl): el HMAC cubre los bytes exactos del cuerpo. */
class BunnyWebhookVerifierTest {

    static final String KEY = "test-readonly-key-0000";
    static final byte[] BODY = "{\"VideoLibraryId\":12345,\"VideoGuid\":\"8f1c2b9e-0000-4000-8000-000000000001\",\"Status\":3}".getBytes(StandardCharsets.UTF_8);
    // printf '%s' '<BODY>' | openssl dgst -sha256 -hmac test-readonly-key-0000
    static final String SIG = "4ea6d58f7a8967d0c862993f3b7e64dfec7e51bce298b0585a147a14481ddb58";

    @Test
    void acceptsTheExactBodyWithVersionV1AndHmacSha256() {
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG, "v1", "hmac-sha256")).isTrue();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG.toUpperCase(), "v1", "HMAC-SHA256")).isTrue();
    }

    @Test
    void aReserializedBodyNoLongerMatches() {
        byte[] spaced = "{\"VideoLibraryId\": 12345, \"VideoGuid\": \"8f1c2b9e-0000-4000-8000-000000000001\", \"Status\": 3}".getBytes(StandardCharsets.UTF_8);
        assertThat(BunnyWebhookVerifier.verify(KEY, spaced, SIG, "v1", "hmac-sha256")).isFalse();
    }

    @Test
    void rejectsOtherVersionsAlgorithmsKeysAndMissingValues() {
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG, "v2", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG, "v1", "hmac-sha1")).isFalse();
        assertThat(BunnyWebhookVerifier.verify("otra-clave-000000", BODY, SIG, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify("", BODY, SIG, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify("   ", BODY, SIG, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(null, BODY, SIG, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, null, SIG, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, null, "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, "", "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG, null, null)).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG.substring(1), "v1", "hmac-sha256")).isFalse();
        assertThat(BunnyWebhookVerifier.verify(KEY, BODY, SIG + "00", "v1", "hmac-sha256")).isFalse();
    }
}
