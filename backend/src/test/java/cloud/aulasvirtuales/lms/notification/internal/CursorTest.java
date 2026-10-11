package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CursorTest {

    @Test
    void roundTripKeepsMicrosecondsAndId() {
        Instant at = Instant.parse("2026-10-11T12:34:56.123456Z");
        UUID id = UUID.randomUUID();
        Cursor back = Cursor.decode(new Cursor(at, id).encode());
        assertThat(back.createdAt()).isEqualTo(at);
        assertThat(back.id()).isEqualTo(id);
    }

    @Test
    void roundTripKeepsInstantsBeforeTheEpoch() {
        Instant at = Instant.parse("1969-12-31T23:59:59.999999Z");
        assertThat(Cursor.decode(new Cursor(at, UUID.randomUUID()).encode()).createdAt()).isEqualTo(at);
    }

    @Test
    void theBoundsOfTheAcceptedWindowRoundTrip() {
        for (Instant at : new Instant[] {Instant.parse("0001-01-01T00:00:00Z"), Instant.parse("9999-12-31T23:59:59.999999Z")}) {
            assertThat(Cursor.decode(new Cursor(at, UUID.randomUUID()).encode()).createdAt()).isEqualTo(at);
        }
    }

    @Test
    void encodingIsOpaqueUrlSafeText() {
        String s = new Cursor(Instant.now().truncatedTo(ChronoUnit.MICROS), UUID.randomUUID()).encode();
        assertThat(s).matches("[A-Za-z0-9_-]+");
    }

    @Test
    void anyMalformedInputIsAValidationError() {
        for (String bad : new String[] {null, "", "  ", "basura", "%%%", b64("sin-barra"), b64("abc|" + UUID.randomUUID()),
                b64("123|no-es-uuid"), b64("|" + UUID.randomUUID()), b64("123|"), b64(Long.MIN_VALUE + "|" + UUID.randomUUID()), b64(Long.MAX_VALUE + "|" + UUID.randomUUID()),
                b64("-62135596800000001|" + UUID.randomUUID()), b64("253402300800000000|" + UUID.randomUUID()), b64("1|2|3"), b64("99999999999999999999|" + UUID.randomUUID())}) {
            assertThatThrownBy(() -> Cursor.decode(bad)).as("entrada %s", bad)
                    .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION));
        }
    }

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
}
