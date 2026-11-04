package cloud.aulasvirtuales.lms.calendar.internal.realtimekit;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.support.FakeRealtimeKit;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Verificación de {@code rtk-signature} (RSA-SHA256 en Base64 sobre los bytes crudos) contra la clave pública servida por {@link FakeRealtimeKit}. */
class RealtimeKitWebhookVerifierTest {

    private final FakeRealtimeKit fake = FakeRealtimeKit.get();
    private RealtimeKitWebhookVerifier verifier;

    @BeforeEach
    void setUp() {
        fake.reset();
        verifier = new RealtimeKitWebhookVerifier(
                new RealtimeKitProperties(fake.baseUrl(), fake.webhookKeysUrl(), Duration.ofSeconds(5), Duration.ofSeconds(15)), JsonMapper.builder().build());
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    @Test
    void validSignaturePasses() {
        byte[] body = bytes("{\"event\":\"meeting.started\"}");
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).as("la clave se cachea").isEqualTo(1);
    }

    @Test
    void tamperedBodyFails() {
        byte[] body = bytes("{\"event\":\"meeting.started\"}");
        String signature = fake.sign(body);
        assertThat(verifier.verify(bytes("{\"event\":\"meeting.ended\"}"), signature)).isFalse();
        assertThat(verifier.verify(body, signature)).as("el original sigue valiendo").isTrue();
    }

    @Test
    void rotatedKeyIsRefetchedOnce() {
        byte[] body = bytes("{\"event\":\"meeting.started\"}");
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(1);
        fake.rotateKeys();
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(2);
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).as("la nueva clave también se cachea").isEqualTo(2);
    }

    @Test
    void badSignatureDoesNotRefetchTwice() {
        byte[] body = bytes("{\"event\":\"meeting.started\"}");
        assertThat(verifier.verify(body, fake.sign(body))).isTrue();
        assertThat(fake.keyFetches()).isEqualTo(1);
        assertThat(verifier.verify(body, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).as("un único refresco por verificación fallida").isEqualTo(2);
    }

    @Test
    void malformedSignaturesAreRejectedWithoutFetching() {
        byte[] body = bytes("{}");
        assertThat(verifier.verify(body, null)).isFalse();
        assertThat(verifier.verify(body, "")).isFalse();
        assertThat(verifier.verify(body, "no es base64 !!")).isFalse();
        assertThat(verifier.verify(null, "AAAA")).isFalse();
        assertThat(fake.keyFetches()).isZero();
    }
}
